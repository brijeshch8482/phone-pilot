package dev.phonepilot.app

import android.content.Context
import android.content.Intent
import android.media.AudioFocusRequest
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

enum class VoiceState { LISTENING, WORKING, SPEAKING, PAUSED }

/**
 * Listens for a command, waits while it is done, says the result and listens again. Main thread only.
 *
 * Questions of a task are asked aloud, and a spoken yes or no is enough.
 * It never stops listening by itself. When it can't listen, such as during a call, it goes on afterwards.
 */
class VoiceMode(
    private val context: Context,
    private val session: Session,
    private val language: () -> String,
    /** Whether only commands that start with the app's name count. */
    private val nameOnly: () -> Boolean,
    /** Whether to listen while music plays. */
    private val duringMusic: () -> Boolean,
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
    private var question: Question? = null
    private var unclear = 0
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE).build()
    private var quickFailures = 0

    /** Why it is waiting, if it will go on by itself. */
    private var held: Int? = null
    /** Whether this turn began while music played. Then only commands with the app's name count, not the words of a song. */
    private var overMusic = false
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
        audio.abandonAudioFocusRequest(focus)
    }

    /** The floating button was tapped. */
    fun tap() {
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

    /** Shows what the running task is doing. */
    fun doing(text: String) {
        if (state == VoiceState.WORKING && question == null) show(state, text)
    }

    fun taskEnded(state: TaskState) {
        question = null
        val result = this.session.state.value.log.lastOrNull { it.kind == EntryKind.RESULT || it.kind == EntryKind.ERROR }?.text
        if (state == TaskState.STOPPED || state == TaskState.IGNORED || result == null) listen() else say(result) { listen() }
    }

    /** Reads out a question of the running task and listens for the answer. The card on the screen works too. */
    fun asked(asked: Question) {
        question = asked
        unclear = 0
        audio.requestAudioFocus(focus) // Pauses music, so that a song can't answer.
        asked.answer.whenComplete { _, _ ->
            main.post {
                if (question === asked) {
                    question = null
                    silence()
                    audio.abandonAudioFocusRequest(focus)
                    enter(VoiceState.WORKING, context.getString(R.string.working))
                }
            }
        }
        val text = when (asked) {
            is Question.YesNo -> approvalText(asked.approval, hindi())
            is Question.Open -> asked.text
        }
        say(text) { recognize() }
    }

    /** Questions are asked in the language of the command. */
    private fun hindi() = session.state.value.task?.hindi ?: language().startsWith("hi")

    /** Uses [heard] as the answer to the open question. */
    private fun answer(asked: Question, heard: String) {
        if (asked is Question.Open) {
            asked.answer.complete(heard)
            return
        }
        when (VoiceWords.yesOrNo(heard)) {
            true -> asked.answer.complete("yes")
            false -> asked.answer.complete(null)
            null -> if (++unclear < MAX_UNCLEAR) say(if (hindi()) "हाँ या नहीं?" else "Yes or no?") { recognize() }
            else enter(VoiceState.WORKING, context.getString(R.string.voice_answer))
        }
    }

    private fun enter(next: VoiceState, caption: String): Int {
        turn++
        held = null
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

    /** Listens for the next command, or as soon as that is possible. Only the user can switch it off. */
    private fun listen(force: Boolean = false, checks: Int = 0) {
        if (closed) return
        overMusic = false
        if (!force) {
            // Nothing can be done with the screen off, and in a call the microphone is taken.
            if (!power.isInteractive || audio.mode != AudioManager.MODE_NORMAL) return hold(R.string.voice_wait, 1000)
            if (audio.isMusicActive) {
                // The beep of the last turn or our own voice may still be ending.
                if (checks < 3) return after(500) { listen(checks = checks + 1) }
                if (!duringMusic()) return hold(R.string.voice_music, 1000)
                overMusic = true
            }
        }
        recognize()
    }

    /** Waits with the microphone off, then tries again by itself. */
    private fun hold(reason: Int, delay: Long) {
        if (held != reason) {
            enter(VoiceState.PAUSED, context.getString(reason))
            held = reason
        }
        after(delay) { if (question == null) listen() else recognize() }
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
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> hold(R.string.voice_offline, 4000)
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> retry(300)
                    else -> {
                        recognizer?.destroy()
                        recognizer = null
                        retry(800)
                    }
                }
            }

            private fun retry(delay: Long) {
                if (quickFailures >= 5) hold(R.string.voice_wait, 10_000)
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
        quickFailures = 0
        val asked = question
        if (asked != null) return if (VoiceWords.endsVoiceMode(text)) end() else answer(asked, text)
        val named = VoiceWords.afterName(text)
        val command = named ?: text
        when {
            VoiceWords.endsVoiceMode(command) -> end()
            // Not for the app, or only its name.
            (named == null && (nameOnly() || overMusic)) || command.isBlank() -> listen()
            else -> {
                if (session.submitSpoken(command, started, addressed = named != null)) enter(VoiceState.WORKING, command) else listen()
            }
        }
    }

    private companion object {
        const val MAX_UNCLEAR = 3
    }
}
