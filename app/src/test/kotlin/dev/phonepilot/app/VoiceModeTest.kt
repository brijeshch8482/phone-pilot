package dev.phonepilot.app

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioManager
import android.os.Bundle
import android.speech.RecognitionService
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.View
import android.view.WindowManager
import dev.phonepilot.core.Approval
import dev.phonepilot.core.AskKind
import dev.phonepilot.core.EntryKind
import dev.phonepilot.core.Session
import dev.phonepilot.core.TaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.io.File
import java.time.Duration
import java.util.concurrent.CompletableFuture

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h900dp-xxhdpi")
class VoiceModeTest {
    private val context = RuntimeEnvironment.getApplication()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val session = Session()
    private val spoken = mutableListOf<String>()
    private var ended = false
    private var nameOnly = false
    private var duringMusic = true
    private var caption = ""
    private var interruptible = true
    private val delegated = mutableListOf<String>()
    private var silenced = 0
    /** With slow speech the test decides when the app has finished talking. */
    private var slow = false
    private var finish = {}
    private val mode = VoiceMode(
        context, session, { "hi-IN" }, { nameOnly }, { duringMusic }, { interruptible }, { text, _, _ -> delegated += text }, { _, text -> caption = text },
        { text, done -> spoken += text; if (slow) finish = done else done() }, { silenced++ }, { ended = true },
    )

    @Before fun setUp() {
        val name = ComponentName("com.google.speech", "Speech")
        val pm = shadowOf(context.packageManager)
        pm.addServiceIfNotPresent(name)
        pm.addIntentFilterForService(name, IntentFilter(RecognitionService.SERVICE_INTERFACE))
        mode.start()
        settle()
    }

    private fun settle(ms: Long = 5000) = ShadowLooper.idleMainLooper(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
    private val ears get() = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
    private fun words(text: String) = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }
    private fun partly(text: String) { ears.triggerOnPartialResults(words(text)); settle(0) }
    /** One turn of the recognizer, which may be only a part of a sentence. */
    private fun turn(text: String) { ears.triggerOnResults(words(text)); settle(200) }
    private fun hear(text: String) { ears.triggerOnResults(words(text)); settle(1100) }

    @Test fun commandsRunOneAfterAnother() {
        assertEquals(VoiceState.LISTENING, mode.state)
        hear("YouTube खोलो")
        assertEquals("YouTube खोलो", session.state.value.task?.prompt)
        assertEquals(VoiceState.WORKING, mode.state)
        val task = session.take(0)!!
        mode.taskStarted()
        session.event(task.id, "result", "YouTube खुल गया")
        mode.taskEnded(TaskState.DONE, "YouTube खुल गया")
        settle()
        assertEquals(listOf("YouTube खुल गया"), spoken)
        assertEquals(VoiceState.LISTENING, mode.state)
        hear("अरिजीत के गाने सर्च करो")
        assertEquals("अरिजीत के गाने सर्च करो", session.state.value.task?.prompt)
        assertEquals(2, session.state.value.task!!.earlier.size)
    }

    @Test fun aPauseDoesNotSplitASentence() {
        turn("राहुल को मैसेज करो कि")
        assertEquals(null, session.state.value.task)
        assertEquals("राहुल को मैसेज करो कि", caption)
        settle(500)
        partly("मैं आज")
        assertEquals("राहुल को मैसेज करो कि मैं आज", caption)
        settle(3000) // A long sentence.
        assertEquals(null, session.state.value.task)
        hear("मैं आज लेट आऊँगा")
        assertEquals("राहुल को मैसेज करो कि मैं आज लेट आऊँगा", session.state.value.task?.prompt)
        assertEquals(0, session.state.value.queue.size)
    }

    @Test fun wordsAreKeptWhenTheRecognizerGivesUp() {
        partly("YouTube पे अरिजीत के")
        ears.triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
        settle(500)
        hear("गाने लगाओ")
        assertEquals("YouTube पे अरिजीत के गाने लगाओ", session.state.value.task?.prompt)
    }

    @Test fun startsAgainWhenTheRecognizerGetsStuck() {
        val stuck = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
        partly("घड़ी खोलो")
        settle(30_000)
        assertTrue(stuck !== ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        assertEquals("घड़ी खोलो", session.state.value.task?.prompt)
        assertEquals(VoiceState.WORKING, mode.state)
    }

    /** A recognizer with one long session, as on newer phones. */
    private fun segment(text: String) {
        // Robolectric has no trigger for this, so take the listener from its state.
        val state = ShadowSpeechRecognizer::class.java.getDeclaredField("state").apply { isAccessible = true }.get(ears)
        val field = state.javaClass.declaredFields.first { it.type == RecognitionListener::class.java }.apply { isAccessible = true }
        (field.get(state) as RecognitionListener).onSegmentResults(words(text))
        settle(1100)
    }

    @Test fun oneLongSessionHearsEverything() {
        val engine = ShadowSpeechRecognizer.getLatestSpeechRecognizer()
        val request = ears.lastRecognizerIntent
        begin("घड़ी खोलो", ::segment)
        partly("फिर YouTube")
        segment("फिर YouTube खोलो")
        settle(60_000 / 4)
        segment("और राहुल को मैसेज करो")
        assertEquals(listOf("फिर YouTube खोलो", "और राहुल को मैसेज करो"), delegated)
        assertTrue(engine === ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        assertTrue(request === ears.lastRecognizerIntent) // Never restarted.
        shadowOf(audio).setIsMusicActive(true) // A song started meanwhile.
        partly("आवाज़ कम")
        segment("आवाज़ कम करो")
        assertEquals(3, delegated.size)
    }

    @Test fun aLongSessionPausesForACall() {
        audio.mode = AudioManager.MODE_IN_CALL
        settle(6000)
        assertEquals(VoiceState.PAUSED, mode.state)
        audio.mode = AudioManager.MODE_NORMAL
        settle(2000)
        assertEquals(VoiceState.LISTENING, mode.state)
    }

    @Test fun copesWithARecognizerWithoutLongSessions() {
        val long = RecognizerIntent.EXTRA_SEGMENTED_SESSION
        assertTrue(ears.lastRecognizerIntent.hasExtra(long))
        partly("YouTube खोलो") // It would now wait for a minute of silence.
        settle(6000)
        assertEquals("YouTube खोलो", session.state.value.task?.prompt)
        assertFalse(ears.lastRecognizerIntent.hasExtra(long))
    }

    @Test fun copesWithARecognizerWithOneLanguage() {
        val switch = RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH
        assertTrue(ears.lastRecognizerIntent.hasExtra(switch))
        ears.triggerOnError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        settle(1500)
        assertEquals(VoiceState.LISTENING, mode.state)
        assertFalse(ears.lastRecognizerIntent.hasExtra(switch))
        hear("YouTube खोलो")
        assertEquals("YouTube खोलो", session.state.value.task?.prompt)
    }

    @Test fun stopActsAtOnce() {
        begin("YouTube खोलो")
        ears.triggerOnResults(words("रुको"))
        settle(0)
        assertFalse(session.isRunning())
    }

    @Test fun silenceNeverEndsListening() {
        repeat(5) {
            settle(10 * 60_000)
            ears.triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            settle(1000)
            assertEquals(VoiceState.LISTENING, mode.state)
        }
        mode.tap() // Only the user pauses it.
        settle(10 * 60_000)
        assertEquals(VoiceState.PAUSED, mode.state)
    }

    @Test fun goesOnByItselfAfterACallAScreenOffAndNoInternet() {
        val power = shadowOf(context.getSystemService(android.os.PowerManager::class.java))
        listOf<(Boolean) -> Unit>(
            { on -> audio.mode = if (on) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL },
            { on -> power.setIsInteractive(!on) },
        ).forEach { trouble ->
            trouble(true)
            ears.triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            settle(30 * 60_000)
            assertEquals(VoiceState.PAUSED, mode.state)
            trouble(false)
            settle(2000)
            assertEquals(VoiceState.LISTENING, mode.state)
        }
        repeat(8) {
            ears.triggerOnError(SpeechRecognizer.ERROR_NETWORK)
            assertEquals(VoiceState.PAUSED, mode.state)
            settle(12_000)
            assertEquals(VoiceState.LISTENING, mode.state)
        }
        repeat(8) { ears.triggerOnError(SpeechRecognizer.ERROR_CLIENT); settle(12_000) }
        assertEquals(VoiceState.LISTENING, mode.state)
    }

    /** From a user's recording: every command appeared on the button, then nothing happened. */
    @Test fun silentMusicDoesNotSwallowCommands() {
        shadowOf(audio).setIsMusicActive(true) // Android says so for a silent web page, too.
        ears.triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        settle()
        partly("मेरे ब्रेव ब्राउज़र में जो खुला है व्हाइट बोर्ड उस पर एक ड्राइंग")
        hear("मेरे ब्रेव ब्राउज़र में जो खुला है व्हाइट बोर्ड उस पर एक ड्राइंग बनाओ")
        assertEquals("मेरे ब्रेव ब्राउज़र में जो खुला है व्हाइट बोर्ड उस पर एक ड्राइंग बनाओ", session.state.value.task?.prompt)
        assertEquals(VoiceState.WORKING, mode.state)
    }

    @Test fun silentMusicDoesNotSwallowCommandsInALongSession() {
        shadowOf(audio).setIsMusicActive(true)
        partly("ड्राइंग")
        segment("ड्राइंग बनाओ")
        assertEquals("ड्राइंग बनाओ", session.state.value.task?.prompt)
    }

    @Test fun afterSomeLyricsItsNameIsNeededForAWhile() {
        shadowOf(audio).setIsMusicActive(true)
        ears.triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        settle()
        repeat(3) {
            hear("तेरे बिना जिया जाए ना $it")
            session.event(session.take(0)!!.id, "ignored", "")
            mode.taskEnded(TaskState.IGNORED, "")
            assertEquals(context.getString(R.string.voice_ignored), caption)
            settle()
        }
        val last = session.state.value.task!!.id
        hear("तेरे बिना जिया जाए ना")
        assertEquals(last, session.state.value.task!!.id)
        assertEquals(context.getString(R.string.voice_say_name), caption)
        settle()
        assertEquals(context.getString(R.string.voice_listening), caption)
        settle(120_000)
        hear("घड़ी खोलो")
        assertEquals("घड़ी खोलो", session.state.value.task?.prompt)
    }

    @Test fun itsNameCountsOverMusic() {
        shadowOf(audio).setIsMusicActive(true)
        ears.triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        settle()
        hear("पायलट गाना बंद करो")
        assertEquals("गाना बंद करो", session.state.value.task?.prompt)
    }

    @Test fun canWaitForTheMusicToEnd() {
        duringMusic = false
        shadowOf(audio).setIsMusicActive(true)
        ears.triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        settle()
        assertEquals(VoiceState.PAUSED, mode.state)
        shadowOf(audio).setIsMusicActive(false)
        settle(3000)
        assertEquals(VoiceState.LISTENING, mode.state)
    }

    private fun ask(question: Question, command: String = "राहुल को मैसेज लिखो") {
        hear(command)
        session.take(0)
        mode.taskStarted()
        mode.asked(question)
        settle(1000)
    }

    private fun send() = Question.YesNo(Approval(AskKind.SEND, "WhatsApp", "Send", "मैं लेट आऊँगा", "राहुल"), CompletableFuture())

    @Test fun questionsAreAnsweredByVoice() {
        val question = Question.Open("कौन सा राहुल?", CompletableFuture())
        ask(question)
        hear("राहुल शर्मा")
        assertEquals("राहुल शर्मा", question.answer.get())
        assertEquals(VoiceState.WORKING, mode.state)
        assertTrue(session.isRunning())
    }

    @Test fun aSpokenYesSends() {
        val question = send()
        ask(question)
        assertEquals("WhatsApp: राहुल को “मैं लेट आऊँगा” भेजूँ?", spoken.last())
        assertEquals(VoiceState.LISTENING, mode.state)
        hear("हाँ भेज दो")
        assertEquals("yes", question.answer.get())
        assertEquals(VoiceState.WORKING, mode.state)
    }

    @Test fun asksInEnglishAfterAnEnglishCommand() {
        val question = Question.YesNo(Approval(AskKind.SEND, "WhatsApp", "Send", "I will be late", "Rahul"), CompletableFuture())
        ask(question, "send Rahul a message that I will be late")
        assertEquals("WhatsApp: shall I send “I will be late” to Rahul?", spoken.last())
        hear("the weather is nice")
        settle(1000)
        assertEquals("Yes or no?", spoken.last())
        hear("yes send it")
        assertEquals("yes", question.answer.get())
    }

    @Test fun aSpokenNoDoesNotSend() {
        val question = send()
        ask(question)
        hear("नहीं रुको")
        assertTrue(question.answer.isDone)
        assertEquals(null, question.answer.get())
    }

    @Test fun unclearWordsAreNotAYes() {
        val question = send()
        ask(question)
        hear("आज मौसम अच्छा है")
        settle(1000)
        assertEquals("हाँ या नहीं?", spoken.last())
        hear("क्या")
        settle(1000)
        hear("पता नहीं चला यार") // Contains a no.
        assertEquals(null, question.answer.get())
        val other = send()
        mode.asked(other)
        settle(1000)
        repeat(3) { hear("कुछ और"); settle(1000) }
        assertFalse(other.answer.isDone)
        assertEquals(VoiceState.LISTENING, mode.state) // Not asked again, but it still takes an answer.
        val said = spoken.size
        hear("भाई सेंड कर दो")
        assertEquals("yes", other.answer.get())
        assertEquals(said, spoken.size)
    }

    @Test fun ignoredTalkIsNotAnswered() {
        hear("मम्मी खाना बन गया")
        val task = session.take(0)!!
        mode.taskStarted()
        session.event(task.id, "ignored", "")
        mode.taskEnded(TaskState.IGNORED, "")
        settle()
        assertEquals(emptyList<String>(), spoken)
        assertEquals(VoiceState.LISTENING, mode.state)
    }

    @Test fun canListenOnlyToItsName() {
        nameOnly = true
        hear("YouTube खोलो")
        assertEquals(context.getString(R.string.voice_say_name), caption)
        settle(1000)
        assertEquals(null, session.state.value.task)
        assertEquals(VoiceState.LISTENING, mode.state)
        hear("पायलट YouTube खोलो")
        assertEquals("YouTube खोलो", session.state.value.task?.prompt)
        assertTrue(session.state.value.task!!.addressed)
    }

    private fun begin(command: String, hear: (String) -> Unit = ::hear) {
        hear(command)
        session.take(0)
        mode.taskStarted()
        settle(1000)
    }

    @Test fun listensDuringATask() {
        begin("YouTube खोलो")
        assertEquals(VoiceState.WORKING, mode.state)
        hear("फिर घड़ी में अलार्म लगा दो")
        settle(1000)
        hear("और राहुल को मैसेज करो")
        assertEquals(listOf("फिर घड़ी में अलार्म लगा दो", "और राहुल को मैसेज करो"), delegated)
        assertTrue(session.isRunning())
        settle(1000)
        session.enqueue("अलार्म लगाओ")
        hear("रुको")
        assertFalse(session.isRunning())
        assertEquals(emptyList<Any>(), session.state.value.queue)
        assertEquals(2, delegated.size)
    }

    @Test fun goesQuietWhenTheUserSpeaks() {
        slow = true
        mode.say("सुबह साढ़े छह बजे का अलार्म चालू है और रविवार वाला बंद है")
        settle(500)
        assertEquals(VoiceState.SPEAKING, mode.state)
        partly("सुबह साढे छः बजे का अलार्म") // Its own voice, slightly misheard.
        assertEquals(VoiceState.SPEAKING, mode.state)
        assertEquals(0, silenced)
        partly("सुबह साढे छः बजे का अलार्म अच्छा YouTube खोलो")
        assertEquals(1, silenced)
        assertEquals("अच्छा YouTube खोलो", caption)
        hear("सुबह साढे छः बजे का अलार्म अच्छा YouTube खोलो")
        assertEquals("अच्छा YouTube खोलो", session.state.value.task?.prompt)
    }

    @Test fun itsOwnVoiceIsNoCommand() {
        slow = true
        mode.say("Arijit के गाने खुल गए")
        settle(500)
        hear("Arijit के गाने खुल गए")
        settle(1000)
        finish()
        settle(1000)
        assertEquals(null, session.state.value.task)
        assertEquals(0, silenced)
        assertEquals(VoiceState.LISTENING, mode.state)
    }

    @Test fun itsOwnQuestionIsNoYes() {
        slow = true
        val question = Question.YesNo(Approval(AskKind.SEND, "WhatsApp", "Send", "yes I will come", "Rahul"), CompletableFuture())
        ask(question, "send Rahul a message that yes I will come")
        hear("WhatsApp shall I send yes I will come to Rahul")
        settle(1000)
        assertFalse(question.answer.isDone)
        hear("shall I send okay send it") // Could be a misheard question.
        settle(1000)
        assertFalse(question.answer.isDone)
        finish()
        settle(1000)
        hear("okay send it")
        assertEquals("yes", question.answer.get())
    }

    @Test fun aYesOverTheQuestionCounts() {
        slow = true
        val question = send()
        ask(question)
        hear("WhatsApp राहुल को हाँ भेज दो")
        assertEquals("yes", question.answer.get())
        assertEquals(1, silenced)
        val other = send()
        mode.asked(other)
        settle(1000)
        hear("नहीं नहीं")
        assertEquals(null, other.answer.get())
    }

    @Test fun anOrderOverTheQuestionCounts() {
        slow = true
        val question = send()
        ask(question)
        hear("WhatsApp राहुल को भाई भेज दो")
        assertEquals("yes", question.answer.get())
        val quoting = Question.YesNo(Approval(AskKind.SEND, "WhatsApp", "Send", "फोटो भेज दो", "राहुल"), CompletableFuture())
        mode.asked(quoting)
        settle(1000)
        hear("अच्छा वो फोटो भेज दो") // May be the message being read out.
        assertFalse(quoting.answer.isDone)
    }

    @Test fun asksOnTheScreenOnlyWithTheMicrophoneOff() {
        val question = send()
        assertTrue(mode.asked(question))
        question.answer.complete(null)
        settle(1000)
        mode.tap()
        assertEquals(VoiceState.PAUSED, mode.state)
        assertFalse(mode.asked(send()))
    }

    @Test fun wordsBeforeAQuestionAreNoAnswer() {
        begin("राहुल को मैसेज लिखो")
        partly("हाँ")
        val question = send()
        mode.asked(question)
        hear("हाँ हाँ")
        assertFalse(question.answer.isDone)
        settle(4000)
        hear("हाँ")
        assertEquals("yes", question.answer.get())
    }

    @Test fun canBeSetNotToBeInterrupted() {
        slow = true
        interruptible = false
        mode.say("एक लंबी बात")
        settle(1000)
        val before = spoken.size
        hear("YouTube खोलो जल्दी") // The microphone is off.
        assertEquals(null, session.state.value.task)
        assertEquals(before, spoken.size)
        finish()
        settle(1000)
        assertEquals(VoiceState.LISTENING, mode.state)
        hear("YouTube खोलो")
        assertEquals("YouTube खोलो", session.state.value.task?.prompt)
    }

    @Test fun showsWhatIsBeingDone() {
        hear("YouTube खोलो")
        mode.taskStarted()
        mode.doing("YouTube खोल रहा हूँ")
        assertEquals("YouTube खोल रहा हूँ", caption)
    }

    @Test fun pointerPicture() {
        val pointer = Pointer(context, context.getSystemService(WindowManager::class.java))
        val bitmap = Bitmap.createBitmap(1233, 1000, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap).apply { drawColor(android.graphics.Color.rgb(225, 230, 235)) }
        pointer.layout(0, 0, 1233, 1000)
        listOf(Triple(300, 200, "“Search” दबा रहा हूँ"), Triple(1180, 600, "“मैं लेट आऊँगा” लिख रहा हूँ"), Triple(500, 960, "सोच रहा हूँ")).forEach { (x, y, text) ->
            pointer.say(text)
            pointer.moveTo(x, y, click = true)
            settle(Pointer.MOVE_MS + 200)
            pointer.draw(canvas)
            settle(1000)
        }
        File("build/screens").mkdirs()
        File("build/screens/pointer.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        pointer.remove()
    }

    @Test fun listensAfterATaskThatFailedAtOnce() {
        hear("कुछ करो")
        session.event(session.take(0)!!.id, "error", "Claude Code could not start")
        assertEquals(VoiceState.LISTENING, mode.state)
    }

    @Test fun aSpokenPhraseEndsVoiceMode() {
        hear("वॉइस मोड बंद करो")
        assertTrue(ended)
        assertEquals(null, session.state.value.task)
        assertTrue(session.state.value.log.none { it.kind == EntryKind.COMMAND })
    }

    @Test fun beepsAreMutedOnlyForAMoment() {
        fun muted() = audio.isStreamMute(AudioManager.STREAM_MUSIC)
        settle()
        assertFalse(muted())
        ears.triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertTrue(muted()) // The sound of the end, then that of the new start.
        settle(1000)
        assertTrue(muted())
        settle(3000)
        assertFalse(muted())
        slow = true
        ears.triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        mode.say("हो गया")
        assertFalse(muted()) // Its own voice must be heard.
        finish()
        settle()
        ears.triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        mode.close()
        assertFalse(muted())
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0) // By the user.
        Beeps(context, android.os.Handler(android.os.Looper.getMainLooper())).mute(100)
        settle()
        assertTrue(muted())
    }

    @Test fun soundComesBackAfterACrash() {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Beeps(context, main).mute(60_000)
        assertTrue(audio.isStreamMute(AudioManager.STREAM_MUSIC))
        Beeps(context, main)
        assertFalse(audio.isStreamMute(AudioManager.STREAM_MUSIC))
    }

    @Test fun lateResultsAfterClosingAreIgnored() {
        val old = ears
        mode.close()
        old.triggerOnResults(words("कुछ करो"))
        settle()
        assertEquals(null, session.state.value.task)
    }

    @Test fun bubblePictures() {
        var closed = false
        val bubble = Bubble(context, context.getSystemService(WindowManager::class.java), {}, { closed = true })
        VoiceState.entries.forEach { state ->
            bubble.update(state, if (state == VoiceState.WORKING) "YouTube खोलो और अरिजीत के गाने सर्च करो" else "बोलिए…")
            val size = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            bubble.view.measure(size, size)
            bubble.view.layout(0, 0, bubble.view.measuredWidth, bubble.view.measuredHeight)
            val bitmap = Bitmap.createBitmap(bubble.view.width, bubble.view.height, Bitmap.Config.ARGB_8888)
            bubble.view.draw(Canvas(bitmap))
            File("build/screens").mkdirs()
            File("build/screens/bubble-$state.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        bubble.view.getChildAt(2).performClick()
        assertTrue(closed)
    }
}
