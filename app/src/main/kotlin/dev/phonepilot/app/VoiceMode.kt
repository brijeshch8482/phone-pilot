package dev.phonepilot.app

import android.content.Context
import android.content.Intent
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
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
    /** Whether to ask for one long session instead of a turn for each sentence. Switched off if the recognizer can't. */
    private var segments = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    /** Whether to ask the recognizer to tell Hindi from English. Switched off if it can't. */
    private var bilingual = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    /** When the recognizer last gave a sign of life. */
    private var alive = 0L
    /** Why the microphone is off: [paused] by the user, or [held] until listening is possible again. */
    private var paused: Int? = null
    private var held: Int? = null
    private val beeps = Beeps(context, main)
    /** A short notice, such as why nothing was done with what the user said. */
    private var notice: String? = null
    private var notices = 0
    /**
     * Whether Android reported music during this turn. It also does so for a silent web page or a paused game, so this
     * alone is no reason to leave out what was said. Only after some of it turned out to be no command, probably the
     * words of a song, the app's name is needed for a while.
     */
    private var overMusic = false
    private var overMusicTask = false
    /** How many things in a row were no command, and when the last one was. */
    private var lyrics = 0
    private var lyricsAt = 0L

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
        beeps.restore()
        silence()
        audio.abandonAudioFocusRequest(focus)
    }

    /** Shows [text] for a moment instead of "Listening". */
    private fun notice(text: Int) {
        val mine = ++notices
        notice = context.getString(text)
        refresh()
        main.postDelayed({ if (mine == notices) { notice = null; refresh() } }, NOTICE_MS)
    }

    private fun refresh() {
        if (closed) return
        val text = speaking?.text ?: when {
            partial.isNotEmpty() || unfinished != null -> listOfNotNull(unfinished?.said, partial.ifEmpty { null }).joinToString(" ")
            question != null -> context.getString(if (question is Question.YesNo) R.string.voice_yes_no else R.string.voice_listening)
            busy -> session.state.value.queue.size.let { if (it == 0) activity else context.getString(R.string.voice_todo, it, activity) }
            else -> notice?.takeIf { paused == null && held == null } ?: context.getString(paused ?: held ?: R.string.voice_listening)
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
        if (state == TaskState.IGNORED) {
            if (overMusicTask) {
                lyrics++
                lyricsAt = SystemClock.elapsedRealtime()
            }
            return notice(R.string.voice_ignored)
        }
        if (state == TaskState.DONE || state == TaskState.FAILED) lyrics = 0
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
        beeps.restore()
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
                if (music && !duringMusic()) {
                    // The beep of the last turn or our own voice may still be ending.
                    return if (checks < 4) later(250) { open(checks = checks + 1) } else hold(R.string.voice_music, 1000)
                }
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
                if (segments) {
                    if (speaking == null && question == null && audio.isMusicActive) overMusic = true
                    expectSegment(mine, partialAt)
                }
                joining++ // The user goes on, so wait for the end of this turn.
                if (speaking != null) hush()
                refresh()
            }

            /** A sentence is complete, and the session goes on. */
            override fun onSegmentResults(results: Bundle) {
                if (mine != ear) return
                alive = SystemClock.elapsedRealtime()
                val text = words(results)
                partial = ""
                if (text.isNotEmpty() && (speaking == null || interrupts(text))) {
                    quickFailures = 0
                    val over = said.toList()
                    if (speaking != null) hush()
                    collect(text, over)
                } else if (unfinished != null) finishIn(JOIN_MS)
                if (mine == ear) {
                    said.clear()
                    speaking?.let { said += it.text }
                    overMusic = false
                }
                refresh()
            }

            override fun onEndOfSegmentedSession() {
                if (mine != ear) return
                hearing = false
                val rest = partial
                partial = ""
                if (rest.isNotEmpty()) collect(rest, said.toList())
                if (!closed && !hearing) later(100) { open() }
                refresh()
            }

            override fun onResults(results: Bundle?) {
                if (mine != ear) return
                hushBeep()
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
                hushBeep()
                hearing = false
                // The recognizer can give up in the middle of a sentence. What it had understood still counts.
                val rest = partial
                partial = ""
                if (rest.isNotEmpty()) collect(rest, said.toList())
                if (closed || hearing) return
                quickFailures = if (SystemClock.elapsedRealtime() - begun < 1000) quickFailures + 1 else 0
                val refused = error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                if ((refused || quickFailures >= 2) && simplify()) quickFailures = 0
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

            override fun onReadyForSpeech(params: Bundle?) {
                alive = SystemClock.elapsedRealtime()
                if (mine == ear) hushBeep(400)
            }
            override fun onBeginningOfSpeech() {
                alive = SystemClock.elapsedRealtime()
                if (mine == ear && unfinished != null) finishIn(JOIN_MS * 2)
            }
            override fun onRmsChanged(rms: Float) { alive = SystemClock.elapsedRealtime() }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() { if (mine == ear) hushBeep() }
            override fun onEvent(type: Int, params: Bundle?) = Unit
        })
        alive = begun
        watch(mine)
        hushBeep()
        engine.startListening(request())
    }

    private fun hushBeep(ms: Long = 1500) {
        if (speaking == null) beeps.mute(ms)
    }

    private fun request(): Intent {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // Not every recognizer follows the rest.
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, if (segments) 60_000 else 1500)
        if (segments && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS)
        }
        if (bilingual && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val languages = arrayListOf("hi-IN", "en-IN")
            intent.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                .putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, languages)
                .putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_HIGH_PRECISION)
                .putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, languages)
        }
        return intent
    }

    /** Asks for less from now on, as the recognizer refuses. Returns false if there is nothing left to leave out. */
    private fun simplify(): Boolean {
        if (bilingual) bilingual = false else if (segments) segments = false else return false
        return true
    }

    /**
     * A recognizer that knows long sessions gives a result soon after the user stops. One that doesn't would wait for
     * a minute of silence, so its words are taken as they are, and later turns are asked for one by one.
     */
    private fun expectSegment(turn: Int, since: Long) {
        main.postDelayed({
            if (turn != ear || !hearing || closed || partial.isEmpty() || partialAt != since) return@postDelayed
            segments = false
            val rest = partial
            val over = said.toList()
            deafen()
            collect(rest, over)
            if (!hearing) later(100) { open() }
        }, SEGMENT_MS)
    }

    /** Starts again if the recognizer goes silent without ending its turn, which it sometimes does after a long time. */
    private fun watch(turn: Int) {
        main.postDelayed({
            if (turn != ear || !hearing || closed) return@postDelayed
            // A long session must not go on in a call or with the screen off, nor hear a song it should wait for.
            if (!power.isInteractive || audio.mode != AudioManager.MODE_NORMAL) return@postDelayed hold(R.string.voice_wait, 1000)
            if (segments && speaking == null && question == null && !duringMusic() && audio.isMusicActive) return@postDelayed hold(R.string.voice_music, 1000)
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
            command.isBlank() -> Unit // Only its name.
            // Never without telling why, or the app seems broken.
            named == null && nameOnly() -> notice(R.string.voice_say_name)
            named == null && music && lyrics >= MAX_LYRICS && SystemClock.elapsedRealtime() - lyricsAt < LYRICS_MS -> notice(R.string.voice_say_name)
            busy -> orchestrate(command, started, named != null)
            else -> {
                if (named != null || !music || lyrics >= MAX_LYRICS) lyrics = 0
                overMusicTask = music && named == null
                session.submitSpoken(command, started, addressed = named != null)
            }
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
        /** After this many things that were no command while music played, the name is needed for [LYRICS_MS]. */
        const val MAX_LYRICS = 3
        const val LYRICS_MS = 120_000L
        const val NOTICE_MS = 3000L
        /** How long to wait for the user to go on before the app speaks. */
        const val POLITE_MS = 2500L
        /** How long the user may pause within a sentence, on top of the recognizer's own limit. */
        const val JOIN_MS = 1000L
        /** How long a recognizer with long sessions may take to finish a sentence. */
        const val SEGMENT_MS = 4000L
        /** Without any sign of life for this long, the recognizer is stuck. */
        const val DEAD_MS = 20_000L
    }
}
