package dev.phonepilot.app

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dev.phonepilot.core.EntryKind
import dev.phonepilot.core.Session
import dev.phonepilot.core.TaskState
import dev.phonepilot.core.VoiceWords
import java.util.concurrent.CompletableFuture

enum class VoiceState { LISTENING, WORKING, SPEAKING, PAUSED }

/**
 * Listens for a command, waits while it is done, says the result and listens again. Main thread only.
 *
 * It does not listen while music plays, or the words of a song would become commands.
 */
class VoiceMode(
    private val context: Context,
    private val session: Session,
    private val language: () -> String,
    private val show: (VoiceState, String) -> Unit,
    /** Says a text, then calls back. */
    private val speak: (String, () -> Unit) -> Unit,
    private val silence: () -> Unit,
    private val end: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val started = System.currentTimeMillis()
    private var recognizer: SpeechRecognizer? = null
    private var question: CompletableFuture<String?>? = null
    private var lastHeard = SystemClock.elapsedRealtime()
    private var quickFailures = 0
    private var closed = false

    /** Changes with every new activity, so that late callbacks of the previous one are ignored. */
    private var turn = 0

    var state = VoiceState.PAUSED
        private set

    fun start() = listen()

    fun close() {
        closed = true
        turn++
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        silence()
    }

    /** The floating button was tapped. */
    fun tap() {
        lastHeard = SystemClock.elapsedRealtime()
        quickFailures = 0
        when (state) {
            VoiceState.LISTENING -> if (question == null) pause(R.string.voice_paused) else session.stop()
            // A task that failed at once may have ended unnoticed.
            VoiceState.WORKING -> if (session.state.value.task?.active == true) session.stop() else listen(force = true)
            VoiceState.SPEAKING -> if (question == null) { silence(); listen(force = true) } else session.stop()
            VoiceState.PAUSED -> listen(force = true)
        }
    }

    fun taskStarted() {
        question = null
        enter(VoiceState.WORKING, context.getString(R.string.working))
    }

    fun taskEnded(state: TaskState) {
        question = null
        lastHeard = SystemClock.elapsedRealtime()
        val result = this.session.state.value.log.lastOrNull { it.kind == EntryKind.RESULT || it.kind == EntryKind.ERROR }?.text
        if (state == TaskState.STOPPED || result == null) listen() else say(result) { listen() }
    }

    /** Reads out a question of the running task. If [answer] wants words, listens for them; the card on screen works too. */
    fun asked(text: String, wantsWords: Boolean, answer: CompletableFuture<String?>) {
        question = answer
        answer.whenComplete { _, _ ->
            main.post {
                if (question === answer) {
                    silence()
                    question = null
                    enter(VoiceState.WORKING, context.getString(R.string.working))
                }
            }
        }
        say(text) { if (wantsWords) recognize() else enter(VoiceState.WORKING, context.getString(R.string.voice_answer)) }
    }

    private fun enter(next: VoiceState, caption: String): Int {
        turn++
        recognizer?.cancel()
        state = next
        show(next, caption)
        return turn
    }

    private fun pause(reason: Int) {
        enter(VoiceState.PAUSED, context.getString(reason))
    }

    private fun say(text: String, then: () -> Unit) {
        val mine = enter(VoiceState.SPEAKING, text)
        var done = false
        val next = Runnable { if (mine == turn && !closed && !done) { done = true; then() } }
        speak(text) { main.postDelayed(next, 300) }
        main.postDelayed(next, 5_000L + text.length * 120L) // In case the speech engine never reports back.
    }

    private fun after(delay: Long, action: () -> Unit) {
        val mine = turn
        main.postDelayed({ if (mine == turn && !closed) action() }, delay)
    }

    private fun listen(force: Boolean = false, checks: Int = 0) {
        if (closed) return
        if (!force) {
            if (!power.isInteractive || SystemClock.elapsedRealtime() - lastHeard > IDLE_MS) return pause(R.string.voice_paused)
            if (audio.mode != AudioManager.MODE_NORMAL) return pause(R.string.voice_paused)
            if (audio.isMusicActive) {
                // The beep of the last turn or our own voice may still be ending.
                if (checks >= 3) return pause(R.string.voice_music)
                return after(500) { listen(checks = checks + 1) }
            }
        }
        recognize()
    }

    private fun recognize() {
        val mine = enter(VoiceState.LISTENING, context.getString(R.string.voice_listening))
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return pause(R.string.no_speech)
        val begun = SystemClock.elapsedRealtime()
        val engine = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also { recognizer = it }
        engine.setRecognitionListener(object : RecognitionListener {
            private fun words(results: Bundle?) =
                results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

            override fun onPartialResults(partial: Bundle?) {
                val text = words(partial)
                if (mine == turn && text.isNotEmpty()) show(VoiceState.LISTENING, text)
            }

            override fun onResults(results: Bundle?) {
                if (mine == turn) words(results).let { if (it.isEmpty()) retry(0) else heard(it) }
            }

            override fun onError(error: Int) {
                if (mine != turn) return
                val quick = SystemClock.elapsedRealtime() - begun < 1000
                quickFailures = if (quick) quickFailures + 1 else 0
                when (error) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> pause(R.string.voice_no_mic)
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> pause(R.string.voice_offline)
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> retry(300)
                    else -> {
                        recognizer?.destroy()
                        recognizer = null
                        retry(800)
                    }
                }
            }

            private fun retry(delay: Long) {
                if (quickFailures >= 5) pause(R.string.no_speech)
                else after(delay) { if (question == null) listen() else recognize() }
            }

            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rms: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(type: Int, params: Bundle?) = Unit
        })
        engine.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language())
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName),
        )
    }

    private fun heard(text: String) {
        lastHeard = SystemClock.elapsedRealtime()
        quickFailures = 0
        val waiting = question
        when {
            VoiceWords.endsVoiceMode(text) -> end()
            waiting != null -> waiting.complete(text)
            session.submitSpoken(text, started) -> enter(VoiceState.WORKING, text)
            else -> listen()
        }
    }

    private companion object {
        /** After this long without a word the microphone is switched off until the button is tapped. */
        const val IDLE_MS = 120_000L
    }
}
