package dev.phonepilot.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.accessibility.AccessibilityEvent
import dev.phonepilot.core.AgentRunner
import dev.phonepilot.core.EntryKind
import dev.phonepilot.core.Orchestrator
import dev.phonepilot.core.PhoneTools
import dev.phonepilot.core.PilotServer
import dev.phonepilot.core.Policy
import dev.phonepilot.core.Step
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
    private var runner: AgentRunner? = null
    private var orchestrator: Orchestrator? = null
    private var overlay: Overlay? = null
    private var tts: TextToSpeech? = null
    private var voice: VoiceMode? = null

    override fun onServiceConnected() {
        shutdown()
        Beeps(this, Handler(mainLooper)) // Turns the sound on again if the app was killed while it was off.
        val app = pilot
        val overlay = Overlay(this) { app.session.stop() }.also { this.overlay = it }
        val policy = Policy(packageName, { app.settings.blocked }, { app.settings.confirmEverything && !app.voice.value })
        val tools = PhoneTools(AndroidPhone(this, app.settings), policy, overlay, app.session)
        val token = app.settings.newToken()
        val server = startServer(PORT, token, tools) ?: startServer(0, token, tools)
        if (server == null) {
            app.control.value = ControlState.ERROR
            return
        }
        runner = AgentRunner(app.session, app.launcher, { "http://127.0.0.1:${server.boundPort}/mcp" }, { token }, { app.voice.value }).apply { start() }
        orchestrator = Orchestrator(app.session, app.launcher, { text -> mainExecutor.execute { voice?.say(text) } }, { app.voice.value }).apply { start() }
        this.server = server
        app.control.value = ControlState.ON

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { this.scope = it }
        scope.launch {
            // By task, as the next one may follow at once.
            app.session.state.map { it.task?.takeIf { task -> task.active }?.id }.distinctUntilChanged().collect { id ->
                val active = id != null
                overlay.dismissPrompt()
                overlay.showStop(active && voice == null)
                if (active) show(Step.THINK)
                if (active) voice?.taskStarted()
            }
        }
        scope.launch { app.session.ended.collect { voice?.taskEnded(it.task.state, it.text) } }
        scope.launch {
            // Something the microphone heard may turn out not to be a task, so that shows only once work begins.
            app.session.state.map { it.task?.run { active && (!spoken || steps > 0) } == true }.distinctUntilChanged().collect { overlay.showPointer(it) }
        }
        scope.launch {
            app.voice.collect { on ->
                if (on) startVoice(app, overlay) else endVoice(overlay)
                overlay.showStop(!on && app.session.state.value.task?.active == true)
            }
        }
        scope.launch {
            val started = System.currentTimeMillis()
            app.session.state.map { it.log.lastOrNull() }.distinctUntilChanged().collect { entry ->
                if (entry?.kind == EntryKind.RESULT && entry.time > started && app.settings.speak && voice == null) say(entry.text)
            }
        }
    }

    private fun startVoice(app: PilotApp, overlay: Overlay) {
        if (voice != null) return
        overlay.showBubble({ voice?.tap() }) { app.stopVoice(closeApp = true) }
        val mode = VoiceMode(
            this, app.session, { app.settings.voiceLanguage }, { app.settings.nameOnly }, { app.settings.duringMusic }, { app.settings.interruptible },
            { text, since, addressed -> orchestrator?.hear(text, since, addressed) }, { state, text -> overlay.updateBubble(state, text) },
            ::say, { tts?.stop() }, { app.stopVoice(closeApp = true) },
        )
        voice = mode
        overlay.onQuestion = mode::asked
        mode.start()
    }

    private fun endVoice(overlay: Overlay) {
        overlay.onQuestion = null
        voice?.close()
        voice = null
        overlay.hideBubble()
    }

    /** Shows on the pointer and on the floating button what is being done. Called from any thread. */
    fun show(step: Step, label: String = "") {
        val text = stepText(this, step, label)
        mainExecutor.execute {
            overlay?.label(text)
            voice?.doing(text)
        }
    }

    /** Moves the pointer and waits until it is there. Not for the main thread. */
    fun point(x: Int, y: Int, click: Boolean) {
        mainExecutor.execute { overlay?.point(x, y, click) }
        Thread.sleep(Pointer.MOVE_MS)
    }

    /** Runs a gesture that must not hit the floating button. */
    fun belowBubble(gesture: () -> Boolean) = overlay?.belowBubble(gesture) ?: gesture()

    private fun startServer(port: Int, token: String, tools: PhoneTools) =
        try {
            PilotServer(port, { token }, tools).apply { start() }
        } catch (_: IOException) {
            null
        }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        lastUiChange = SystemClock.uptimeMillis()
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        pilot.session.stop()
        pilot.stopVoice(closeApp = false)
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
        voice?.close()
        voice = null
        runner?.close()
        orchestrator?.close()
        server?.close()
        overlay?.close()
        tts?.shutdown()
        scope = null
        runner = null
        orchestrator = null
        server = null
        overlay = null
        tts = null
    }

    /** Says [text], then calls [done] on some thread, also if it could not be said. */
    private fun say(text: String, done: () -> Unit = {}) {
        val speak = { engine: TextToSpeech ->
            val hindi = text.any { it in '\u0900'..'\u097F' }
            engine.language = if (hindi) Locale.forLanguageTag("hi-IN") else Locale.forLanguageTag("en-IN")
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) = done()
                @Deprecated("Still required by the base class")
                override fun onError(id: String?) = done()
            })
            if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "result") != TextToSpeech.SUCCESS) done()
        }
        tts?.let { speak(it); return }
        tts = TextToSpeech(this) { status ->
            val engine = tts
            if (status == TextToSpeech.SUCCESS && engine != null) speak(engine) else { tts = null; done() }
        }
    }

    companion object {
        /** Any free port is used if this one is taken. */
        const val PORT = 8765
    }
}
