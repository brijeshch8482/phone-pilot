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
    private var caption = ""
    private val mode = VoiceMode(
        context, session, { "hi-IN" }, { _, text -> caption = text },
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

    @Test fun silenceKeepsListeningForAWhile() {
        ears.triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        settle(1000)
        assertEquals(VoiceState.LISTENING, mode.state)
        ShadowLooper.idleMainLooper(3, java.util.concurrent.TimeUnit.MINUTES)
        ears.triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        settle(1000)
        assertEquals(VoiceState.PAUSED, mode.state)
        mode.tap()
        assertEquals(VoiceState.LISTENING, mode.state)
    }

    @Test fun songsAreNotCommands() {
        hear("गाना चलाओ")
        val task = session.take(0)!!
        mode.taskStarted()
        shadowOf(audio).setIsMusicActive(true)
        session.event(task.id, "result", "चल गया")
        mode.taskEnded(TaskState.DONE)
        settle()
        assertEquals(VoiceState.PAUSED, mode.state)
        mode.tap() // The user can still speak over the music.
        assertEquals(VoiceState.LISTENING, mode.state)
    }

    @Test fun questionsAreAnsweredByVoice() {
        hear("राहुल को मैसेज लिखो")
        session.take(0)
        mode.taskStarted()
        val answer = CompletableFuture<String?>()
        mode.asked("कौन सा राहुल?", true, answer)
        settle(1000)
        hear("राहुल शर्मा")
        assertEquals("राहुल शर्मा", answer.get())
        assertEquals(VoiceState.WORKING, mode.state)
        assertTrue(session.isRunning())
    }

    @Test fun approvalsNeedATap() {
        hear("मैसेज भेजो")
        session.take(0)
        mode.taskStarted()
        val answer = CompletableFuture<String?>()
        mode.asked("WhatsApp: tap \"Send\"?", false, answer)
        settle(10_000)
        assertFalse(answer.isDone)
        assertEquals(VoiceState.WORKING, mode.state)
        mode.tap()
        assertEquals(TaskState.STOPPED, session.state.value.task?.state)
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
