package dev.phonepilot.app

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import dev.phonepilot.core.Approval
import dev.phonepilot.core.Prompter
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** A question to the user. The [answer] is null for no, and any text for yes. */
sealed class Question(val answer: CompletableFuture<String?>) {
    class YesNo(val approval: Approval, answer: CompletableFuture<String?>) : Question(answer)
    class Open(val text: String, answer: CompletableFuture<String?>) : Question(answer)
}

/** The Stop button, the pointer and the questions, drawn above other apps. */
class Overlay(private val service: PilotService, private val onStop: () -> Unit) : Prompter {
    private val main = Handler(Looper.getMainLooper())
    private val windows = service.getSystemService(WindowManager::class.java)
    private var stopView: View? = null
    private var promptView: View? = null
    private var pending: CompletableFuture<String?>? = null

    private var bubble: Bubble? = null

    private var pointer: Pointer? = null

    /** Asks a question by voice. False if it can't; only then is it shown on the screen. */
    var onQuestion: ((Question) -> Boolean)? = null

    override fun approve(approval: Approval): Boolean {
        val hindi = service.pilot.session.state.value.task?.hindi == true
        return prompt(service.getString(R.string.approve_title), approvalText(approval, hindi), 90) { Question.YesNo(approval, it) } != null
    }

    override fun ask(question: String) =
        prompt(service.getString(R.string.ask_title), question, 180) { Question.Open(question, it) }?.trim()?.ifEmpty { null }

    /** Blocks the calling worker thread. Null means no, no answer, or stopped. */
    private fun prompt(title: String, text: String, seconds: Long, question: (CompletableFuture<String?>) -> Question): String? {
        val answer = CompletableFuture<String?>()
        main.post { show(title, text, question(answer)) }
        val result = try {
            answer.get(seconds, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            null
        }
        main.post { dismissPrompt(answer) }
        Thread.sleep(300) // Let focus return to the app underneath.
        return result
    }

    private fun show(title: String, text: String, question: Question) {
        dismissPrompt()
        val answer = question.answer
        pending = answer
        if (onQuestion?.invoke(question) == true) return
        val input = question is Question.Open
        val field = if (input) EditText(service).apply {
            hint = service.getString(R.string.answer)
            setTextColor(INK)
            setHintTextColor(MUTED)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        } else null
        val buttons = LinearLayout(service).apply {
            gravity = Gravity.END
            addView(button(if (input) R.string.skip else R.string.deny, false) { answer.complete(null) })
            addView(button(if (input) R.string.send else R.string.allow, true) { answer.complete(field?.text?.toString() ?: "yes") })
        }
        val card = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(12))
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(20).toFloat(); setStroke(dp(1), LINE) }
            elevation = dp(8).toFloat()
            addView(text(title, 13f, MUTED))
            addView(text(text, 17f, INK).apply { setPadding(0, dp(6), 0, dp(12)) })
            field?.let(::addView)
            addView(buttons)
        }
        val params = LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            if (input) LayoutParams.FLAG_NOT_TOUCH_MODAL else LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP
            y = dp(56)
            horizontalMargin = 0.03f
            this.title = "Phone Pilot question"
        }
        windows.addView(card, params)
        promptView = card
        field?.requestFocus()
    }

    /** Closes the open question, or only the one for [answer] if given. Main thread only. */
    fun dismissPrompt(answer: CompletableFuture<String?>? = null) {
        if (answer != null && pending !== answer) return
        pending?.complete(null)
        pending = null
        promptView?.let(windows::removeView)
        promptView = null
    }

    fun showStop(visible: Boolean) {
        if (!visible) {
            stopView?.let(windows::removeView)
            stopView = null
        } else if (stopView == null) {
            val view = button(R.string.stop, true, STOP) { onStop() }
            val params = LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                title = "Phone Pilot stop"
            }
            windows.addView(view, params)
            stopView = view
        }
    }

    fun showBubble(onTap: () -> Unit, onClose: () -> Unit) {
        if (bubble == null) bubble = Bubble(service, windows, onTap, onClose)
    }

    fun updateBubble(state: VoiceState, caption: String) = bubble?.update(state, caption)

    fun showPointer(visible: Boolean) {
        if (visible && pointer == null) pointer = Pointer(service, windows)
        if (!visible) {
            pointer?.remove()
            pointer = null
        }
    }

    fun point(x: Int, y: Int, click: Boolean) = pointer?.moveTo(x, y, click)

    fun label(text: String) = pointer?.say(text)

    fun hideBubble() {
        bubble?.remove()
        bubble = null
    }

    /** Runs [action] while touches pass through the floating button. Not for the main thread. */
    fun <T> belowBubble(action: () -> T): T {
        val current = bubble ?: return action()
        val ready = CountDownLatch(1)
        main.post { current.touchable(false); ready.countDown() }
        ready.await(500, TimeUnit.MILLISECONDS)
        Thread.sleep(60) // Until the window manager has applied it.
        try {
            return action()
        } finally {
            main.post { current.touchable(true) }
        }
    }

    fun close() {
        dismissPrompt()
        hideBubble()
        showPointer(false)
        showStop(false)
    }

    private fun text(value: String, size: Float, color: Int) = TextView(service).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
    }

    private fun button(label: Int, filled: Boolean, color: Int = ACCENT, onClick: () -> Unit) = Button(service).apply {
        setText(label)
        isAllCaps = false
        setTextColor(if (filled) Color.WHITE else ACCENT)
        backgroundTintList = ColorStateList.valueOf(if (filled) color else Color.WHITE)
        setOnClickListener { onClick() }
    }

    private fun dp(value: Int) = (value * service.resources.displayMetrics.density).toInt()

    private companion object {
        val INK = Color.rgb(24, 28, 30)
        val MUTED = Color.rgb(90, 98, 102)
        val LINE = Color.rgb(210, 216, 219)
        val ACCENT = Color.rgb(15, 76, 92)
        val STOP = Color.rgb(179, 38, 30)
    }
}
