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
    private val mode = VoiceMode(
        context, session, { "hi-IN" }, { nameOnly }, { duringMusic }, { _, text -> caption = text },
        { text, done -> spoken += text; done() }, {}, { ended = true },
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
    private fun hear(text: String) { ears.triggerOnResults(words(text)); settle(0) }

    @Test fun commandsRunOneAfterAnother() {
        assertEquals(VoiceState.LISTENING, mode.state)
        hear("YouTube खोलो")
        assertEquals("YouTube खोलो", session.state.value.task?.prompt)
        assertEquals(VoiceState.WORKING, mode.state)
        val task = session.take(0)!!
        mode.taskStarted()
        session.event(task.id, "result", "YouTube खुल गया")
        mode.taskEnded(TaskState.DONE)
        settle()
        assertEquals(listOf("YouTube खुल गया"), spoken)
        assertEquals(VoiceState.LISTENING, mode.state)
        hear("अरिजीत के गाने सर्च करो")
        assertEquals("अरिजीत के गाने सर्च करो", session.state.value.task?.prompt)
        assertEquals(2, session.state.value.task!!.earlier.size)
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

    @Test fun overMusicOnlyItsNameCounts() {
        shadowOf(audio).setIsMusicActive(true)
        ears.triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        settle()
        assertEquals(VoiceState.LISTENING, mode.state)
        hear("तेरे बिना जिया जाए ना")
        assertEquals(null, session.state.value.task)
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
        assertFalse(other.answer.isDone) // Left for a tap.
        assertEquals(VoiceState.WORKING, mode.state)
    }

    @Test fun ignoredTalkIsNotAnswered() {
        hear("मम्मी खाना बन गया")
        val task = session.take(0)!!
        mode.taskStarted()
        session.event(task.id, "ignored", "")
        mode.taskEnded(TaskState.IGNORED)
        settle()
        assertEquals(emptyList<String>(), spoken)
        assertEquals(VoiceState.LISTENING, mode.state)
    }

    @Test fun canListenOnlyToItsName() {
        nameOnly = true
        hear("YouTube खोलो")
        settle(1000)
        assertEquals(null, session.state.value.task)
        assertEquals(VoiceState.LISTENING, mode.state)
        hear("पायलट YouTube खोलो")
        assertEquals("YouTube खोलो", session.state.value.task?.prompt)
        assertTrue(session.state.value.task!!.addressed)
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

    @Test fun theButtonWorksAfterATaskThatFailedAtOnce() {
        hear("कुछ करो")
        session.event(session.take(0)!!.id, "error", "Claude Code could not start")
        mode.tap()
        assertEquals(VoiceState.LISTENING, mode.state)
    }

    @Test fun aSpokenPhraseEndsVoiceMode() {
        hear("वॉइस मोड बंद करो")
        assertTrue(ended)
        assertEquals(null, session.state.value.task)
        assertTrue(session.state.value.log.none { it.kind == EntryKind.COMMAND })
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
