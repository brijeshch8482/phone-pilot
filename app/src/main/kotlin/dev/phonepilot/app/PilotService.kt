package dev.phonepilot.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.view.accessibility.AccessibilityEvent
import dev.phonepilot.core.EntryKind
import dev.phonepilot.core.PhoneTools
import dev.phonepilot.core.PilotServer
import dev.phonepilot.core.Policy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.Locale

/** Android keeps this service alive while it is switched on, so the local server lives here. */
class PilotService : AccessibilityService() {
    @Volatile
    var lastUiChange = 0L
        private set

    private var scope: CoroutineScope? = null
    private var server: PilotServer? = null
    private var overlay: Overlay? = null
    private var tts: TextToSpeech? = null

    override fun onServiceConnected() {
        shutdown()
        val app = pilot
        val overlay = Overlay(this) { app.session.stop() }.also { this.overlay = it }
        val policy = Policy(packageName, { app.settings.blocked }, { app.settings.confirmEverything })
        val tools = PhoneTools(AndroidPhone(this, app.settings), policy, overlay, app.session)
        val server = PilotServer(PORT, { app.settings.token }, app.session, tools)
        try {
            server.start()
        } catch (_: IOException) {
            app.control.value = ControlState.ERROR
            return
        }
        this.server = server
        app.control.value = ControlState.ON

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { this.scope = it }
        scope.launch {
            app.session.state.map { it.task?.active == true }.distinctUntilChanged().collect { active ->
                overlay.showStop(active)
                if (!active) overlay.dismissPrompt()
            }
        }
        scope.launch {
            val started = System.currentTimeMillis()
            app.session.state.map { it.log.lastOrNull() }.distinctUntilChanged().collect { entry ->
                if (entry?.kind == EntryKind.RESULT && entry.time > started && app.settings.speak) say(entry.text)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        lastUiChange = SystemClock.uptimeMillis()
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        pilot.session.stop()
        shutdown()
        pilot.control.value = ControlState.OFF
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }

    private fun shutdown() {
        scope?.cancel()
        server?.close()
        overlay?.close()
        tts?.shutdown()
        scope = null
        server = null
        overlay = null
        tts = null
    }

    private fun say(text: String) {
        val speak = { engine: TextToSpeech ->
            val hindi = text.any { it in '\u0900'..'\u097F' }
            engine.language = if (hindi) Locale.forLanguageTag("hi-IN") else Locale.forLanguageTag("en-IN")
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "result")
        }
        tts?.let { speak(it); return }
        tts = TextToSpeech(this) { status -> if (status == TextToSpeech.SUCCESS) tts?.let(speak) }
    }

    companion object {
        const val PORT = 8765
    }
}
