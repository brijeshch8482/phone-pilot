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
import dev.phonepilot.core.Echo
import dev.phonepilot.core.Session
import dev.phonepilot.core.TaskState
import dev.phonepilot.core.VoiceWords

enum class VoiceState { LISTENING, WORKING, SPEAKING, PAUSED }

/**
 * Listens all the time: for commands, for answers to questions, and also while a task runs or the app speaks.
 * Main thread only.
 *
 * A command starts a task if none is running. During a task it goes to the orchestrator, which keeps the to-do list.
 * When the user speaks, the app stops talking. Its own voice is recognised by its words, see [Echo].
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
    /** Whether to listen while the app speaks. */
    private val interruptible: () -> Boolean,
    /** Takes what was said during a task: the words, when voice mode began, and whether the app was called by name. */
    private val orchestrate: (String, Long, Boolean) -> Unit,
    private val show: (VoiceState, String) -> Unit,
    /** Says a text, then calls back. */
    private val speak: (String, () -> Unit) -> Unit,
    private val silence: () -> Unit,
    private val end: () -> Unit,
) {
    /** What the user [said], what the app said meanwhile, and whether music was playing. */
    private class Heard(val said: String, val over: List<String>, val music: Boolean)

    private class Speech(val text: String, val question: Question?)

    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val started = System.currentTimeMillis()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE).build()
    private var closed = false

    // Listening. [ear] changes with every new turn, so that late callbacks of the previous one are ignored.
    private var recognizer: SpeechRecognizer? = null
    private var ear = 0
    private var hearing = false
    private var quickFailures = 0
    /** What the user has said so far in this turn. */
    private var partial = ""
    private var partialAt = 0L
    /** What the app itself said during this turn. */
    private val said = mutableListOf<String>()
    /**
     * What was said in the turns before, while the user may still go on. Android's recognizer ends a turn at
     * every short pause, so one sentence can take several turns.
     */
    private var unfinished: Heard? = null
    private var joining = 0
    /** When the recognizer last gave a sign of life. */
    private var alive = 0L
    /** Why the microphone is off: [paused] by the user, or [held] until listening is possible again. */
    private var paused: Int? = null
    private var held: Int? = null
    /** Whether this turn began while music played. Then only commands with the app's name count, not the words of a song. */
    private var overMusic = false

    // Speaking.
    private val waiting = ArrayDeque<Speech>()
    private var speaking: Speech? = null
    private var mouth = 0

    // The question of the running task. It takes answers once it has been read out.
    private var question: Question? = null
    private var answerable = false
    private var unclear = 0

    private var activity = context.getString(R.string.working)
    private val busy get() = session.state.value.run { task?.active == true || queue.isNotEmpty() }

    val state get() = when {
        speaking != null -> VoiceState.SPEAKING
        question != null -> VoiceState.LISTENING
        busy -> VoiceState.WORKING
        paused != null || held != null -> VoiceState.PAUSED
        else -> VoiceState.LISTENING
    }

    fun start() = open()

    fun close() {
        closed = true
        ear++
        mouth++
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        silence()
        audio.abandonAudioFocusRequest(focus)
    }

    private fun refresh() {
        if (closed) return
        val text = speaking?.text ?: when {
            partial.isNotEmpty() || unfinished != null -> listOfNotNull(unfinished?.said, partial.ifEmpty { null }).joinToString(" ")
            question != null -> context.getString(if (question is Question.YesNo) R.string.voice_yes_no else R.string.voice_listening)
            busy -> session.state.value.queue.size.let { if (it == 0) activity else context.getString(R.string.voice_todo, it, activity) }
            else -> context.getString(paused ?: held ?: R.string.voice_listening)
        }
        show(state, text)
    }

    /** The floating button was tapped. */
    fun tap() {
        quickFailures = 0
        when (state) {
            VoiceState.SPEAKING -> hush()
            VoiceState.PAUSED -> { paused = null; open(force = true) }
            else -> if (busy) session.stop() else pause(R.string.voice_paused)
        }
    }

    private fun pause(reason: Int) {
        deafen()
        unfinished = null
        paused = reason
        refresh()
    }

    // ---- Tasks

    fun taskStarted() {
        activity = context.getString(R.string.working)
        refresh()
    }

    /** Shows what the running task is doing. */
    fun doing(text: String) {
        activity = text
        refresh()
    }

    fun taskEnded(state: TaskState, result: String) {
        question?.let(::answered)
        if ((state == TaskState.DONE || state == TaskState.FAILED) && result.isNotBlank()) say(result) else refresh()
    }

    /** Reads out a question of the running task and listens for the answer. False if the microphone is off. */
    fun asked(asked: Question): Boolean {
        if (paused != null) return false
        finish() // Said before the question, so it is not the answer.
        question = asked
        answerable = false
        unclear = 0
        audio.requestAudioFocus(focus) // Pauses music, so that a song can't answer.
        asked.answer.whenComplete { _, _ -> main.post { answered(asked) } }
        val text = when (asked) {
            is Question.YesNo -> approvalText(asked.approval, hindi())
            is Question.Open -> asked.text
        }
        waiting.addFirst(Speech(text, asked))
        talk()
        return true
    }

    private fun answered(done: Question) {
        if (question !== done || closed) return
        question = null
        answerable = false
        waiting.removeAll { it.question === done }
        audio.abandonAudioFocusRequest(focus)
        if (speaking?.question === done) hush() else refresh()
    }

    /** Questions are asked in the language of the command. */
    private fun hindi() = session.state.value.task?.hindi ?: language().startsWith("hi")

    // ---- Speaking

    /** Says [text] once the app and the user have finished what they are saying. */
    fun say(text: String) {
        waiting.addLast(Speech(text, null))
        talk()
    }

    private fun talk() {
        if (closed || speaking != null || waiting.isEmpty()) return refresh()
        if (unfinished != null || partial.isNotEmpty() && SystemClock.elapsedRealtime() - partialAt < POLITE_MS) {
            main.postDelayed(::talk, 500)
            return
        }
        val speech = waiting.removeFirst()
        speaking = speech
        // What was said before a question is not an answer to it.
        if (speech.question != null || !interruptible()) deafen()
        if (speech.question != null) answerable = true
        said += speech.text
        refresh()
        val mine = ++mouth
        speak(speech.text) { main.postDelayed({ if (mine == mouth) quiet() }, 300) }
        main.postDelayed({ if (mine == mouth) quiet() }, 5_000L + speech.text.length * 120L) // In case the speech engine never reports back.
        if (!hearing && interruptible()) open()
    }

    /** The app has finished speaking. */
    private fun quiet() {
        val last = speaking
        speaking = null
        mouth++
        if (closed) return
        // A fresh turn holds only the user's words. One in which the user already speaks goes on.
        if (last?.question != null && partial.isEmpty()) deafen()
        if (!hearing) open()
        talk()
    }

    /** Stops speaking at once. */
    private fun hush() {
        if (speaking == null) return
        mouth++
        silence()
        quiet()
    }

    // ---- Listening

    private fun later(delay: Long, action: () -> Unit) {
        val mine = ++ear
        main.postDelayed({ if (mine == ear && !closed) action() }, delay)
    }

    /** Ends the current turn without using it. */
    private fun deafen() {
        ear++
        if (hearing) recognizer?.cancel()
        hearing = false
        partial = ""
        if (unfinished != null) finishIn(JOIN_MS)
    }

    /** Listens as soon as that is possible. Only the user can switch it off. */
    private fun open(force: Boolean = false, checks: Int = 0) {
        if (closed || paused != null) return refresh()
        if (!force) {
            // Nothing can be done with the screen off, and in a call the microphone is taken.
            if (!power.isInteractive || audio.mode != AudioManager.MODE_NORMAL) return hold(R.string.voice_wait, 1000)
            if (speaking != null) {
                if (!interruptible()) return
            } else if (question == null) {
                val music = audio.isMusicActive
                // The beep of the last turn or our own voice may still be ending.
                if (music && checks < 4) return later(250) { open(checks = checks + 1) }
                if (music && !duringMusic()) return hold(R.string.voice_music, 1000)
                overMusic = music
            }
        } else overMusic = false
        recognize()
    }

    /** Waits with the microphone off, then tries again by itself. */
    private fun hold(reason: Int, delay: Long) {
        deafen()
        held = reason
        refresh()
        later(delay) { open() }
    }

    private fun recognize() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return pause(R.string.no_speech)
        val mine = ++ear
        hearing = true
        held = null
        partial = ""
        said.clear()
        speaking?.let { said += it.text }
        refresh()
        val begun = SystemClock.elapsedRealtime()
        val engine = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also { recognizer = it }
        engine.setRecognitionListener(object : RecognitionListener {
            /** The user's words, without the app's own. */
            private fun words(results: Bundle?) =
                Echo.strip(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty(), said)

            override fun onPartialResults(results: Bundle?) {
                if (mine != ear) return
                alive = SystemClock.elapsedRealtime()
                val text = words(results)
                if (text.isEmpty() || (speaking != null && !interrupts(text))) return
                partial = text
                partialAt = SystemClock.elapsedRealtime()
                joining++ // The user goes on, so wait for the end of this turn.
                if (speaking != null) hush()
                refresh()
            }

            override fun onResults(results: Bundle?) {
                if (mine != ear) return
                val text = words(results)
                hearing = false
                partial = ""
                if (text.isNotEmpty() && (speaking == null || interrupts(text))) {
                    quickFailures = 0
                    val over = said.toList()
                    if (speaking != null) {
                        hearing = true // The next turn begins below.
                        hush()
                        hearing = false
                    }
                    collect(text, over)
                } else if (unfinished != null) finishIn(JOIN_MS)
                if (!closed && !hearing) later(100) { open() }
                refresh()
            }

            override fun onError(error: Int) {
                if (mine != ear) return
                hearing = false
                // The recognizer can give up in the middle of a sentence. What it had understood still counts.
                val rest = partial
                partial = ""
                if (rest.isNotEmpty()) collect(rest, said.toList())
                if (closed || hearing) return
                quickFailures = if (SystemClock.elapsedRealtime() - begun < 1000) quickFailures + 1 else 0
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
                if (quickFailures >= 5) hold(R.string.voice_wait, minOf(10_000L, 3000L * (quickFailures - 4))) else later(delay) { open() }
                refresh()
            }

            override fun onReadyForSpeech(params: Bundle?) { alive = SystemClock.elapsedRealtime() }
            override fun onBeginningOfSpeech() {
                alive = SystemClock.elapsedRealtime()
                if (mine == ear && unfinished != null) finishIn(JOIN_MS * 2)
            }
            override fun onRmsChanged(rms: Float) { alive = SystemClock.elapsedRealtime() }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(type: Int, params: Bundle?) = Unit
        })
        alive = begun
        watch(mine)
        engine.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language())
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                // Not every recognizer follows these.
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName),
        )
    }

    /** Starts again if the recognizer goes silent without ending its turn, which it sometimes does after a long time. */
    private fun watch(turn: Int) {
        main.postDelayed({
            if (turn != ear || !hearing || closed) return@postDelayed
            if (SystemClock.elapsedRealtime() - alive < DEAD_MS) return@postDelayed watch(turn)
            val rest = partial
            recognizer?.destroy()
            recognizer = null
            hearing = false
            partial = ""
            if (rest.isNotEmpty()) collect(rest, said.toList())
            if (!hearing) open()
        }, 5000)
    }

    /** Puts the turns of one sentence together, then acts on it. */
    private fun collect(text: String, over: List<String>) {
        val before = unfinished
        val all = Heard(listOfNotNull(before?.said, text).joinToString(" "), before?.over.orEmpty() + over, before?.music ?: overMusic)
        unfinished = all
        val command = VoiceWords.afterName(all.said) ?: all.said
        val clear = VoiceWords.stops(command) || VoiceWords.endsVoiceMode(command) ||
            (question is Question.YesNo && answerable && VoiceWords.yesOrNo(all.said) != null)
        if (clear) finish() else finishIn(JOIN_MS)
    }

    private fun finishIn(delay: Long) {
        val mine = ++joining
        main.postDelayed({ if (mine == joining) finish() }, delay)
    }

    private fun finish() {
        joining++
        val all = unfinished ?: return
        unfinished = null
        if (closed) return
        heard(all.said, all.over, all.music)
        refresh()
    }

    /** Whether [text], heard while the app speaks, is the user and not a misheard word of the app. */
    private fun interrupts(text: String) = when {
        VoiceWords.stops(text) || VoiceWords.afterName(text) != null || VoiceWords.endsVoiceMode(text) -> Echo.newWords(text, said) > 0
        question != null && VoiceWords.yesOrNo(text) != null -> Echo.newWords(text, said) > 0
        question == null && (nameOnly() || overMusic) -> false
        else -> Echo.newWords(text, said) >= 2
    }

    /** Acts on what the user said. [over] is what the app said meanwhile. */
    private fun heard(text: String, over: List<String>, music: Boolean) {
        val asked = question?.takeIf { answerable }
        val named = VoiceWords.afterName(text)
        val command = named ?: text
        when {
            VoiceWords.endsVoiceMode(command) -> end()
            busy && VoiceWords.stops(command) -> session.stop()
            asked != null -> answer(asked, text, over)
            // It was talking and is quiet now; there is nothing else to stop.
            over.isNotEmpty() && VoiceWords.stops(command) -> Unit
            // Not for the app, or only its name.
            (named == null && (nameOnly() || music)) || command.isBlank() -> Unit
            busy -> orchestrate(command, started, named != null)
            else -> session.submitSpoken(command, started, addressed = named != null)
        }
    }

    /** Uses [heard] as the answer to the open question. */
    private fun answer(asked: Question, heard: String, over: List<String>) {
        if (asked is Question.Open) {
            asked.answer.complete(heard)
            answered(asked)
            return
        }
        val yes = VoiceWords.yesOrNo(heard)
        when {
            yes == false -> { asked.answer.complete(null); answered(asked) }
            // Spoken over the question, "send it" may be the app's own voice.
            yes == true && (over.isEmpty() || VoiceWords.saysYes(heard, over)) -> { asked.answer.complete("yes"); answered(asked) }
            else -> {
                // It may be about something else, or a wish to change the task first.
                if (heard.trim().split(' ').size >= 4) orchestrate(heard, started, VoiceWords.afterName(heard) != null)
                if (++unclear < MAX_UNCLEAR) {
                    waiting.addFirst(Speech(if (hindi()) "हाँ या नहीं?" else "Yes or no?", asked))
                    talk()
                }
            }
        }
    }

    private companion object {
        const val MAX_UNCLEAR = 3
        /** How long to wait for the user to go on before the app speaks. */
        const val POLITE_MS = 2500L
        /** How long the user may pause within a sentence, on top of the recognizer's own limit. */
        const val JOIN_MS = 1000L
        /** Without any sign of life for this long, the recognizer is stuck. */
        const val DEAD_MS = 20_000L
    }
}
