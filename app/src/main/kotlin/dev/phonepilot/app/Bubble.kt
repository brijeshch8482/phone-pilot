package dev.phonepilot.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/** The floating voice button: a round button that shows what is happening, a short text, and a cross to switch it all off. */
class Bubble(context: Context, private val windows: WindowManager, onTap: () -> Unit, onClose: () -> Unit) {
    private val density = context.resources.displayMetrics.density
    private val circle = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val button = ImageView(context).apply {
        background = circle
        setPadding(dp(14), dp(14), dp(14), dp(14))
    }
    private val caption = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 13f
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = dp(150)
        setPadding(dp(10), 0, 0, 0)
    }
    private val close = ImageView(context).apply {
        setImageResource(R.drawable.ic_close)
        setPadding(dp(14), dp(14), dp(14), dp(14))
        contentDescription = context.getString(R.string.voice_stop)
        setOnClickListener { onClose() }
    }
    val view = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(4), 0, dp(4))
        background = GradientDrawable().apply { setColor(Color.rgb(26, 32, 35)); cornerRadius = dp(30).toFloat(); setStroke(dp(1), Color.rgb(70, 80, 84)) }
        elevation = dp(8).toFloat()
        addView(button, dp(52), dp(52))
        addView(caption)
        addView(close, dp(48), dp(48))
    }
    private val params = LayoutParams(
        LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.END
        x = dp(8)
        y = (context.resources.displayMetrics.heightPixels * 0.6f).toInt()
        title = "Phone Pilot voice"
    }

    init {
        button.setOnClickListener { onTap() }
        moveWith(button)
        moveWith(caption)
        windows.addView(view, params)
    }

    fun update(state: VoiceState, text: String) {
        val stop = state == VoiceState.WORKING
        button.setImageResource(if (stop) R.drawable.ic_stop else R.drawable.ic_mic)
        button.contentDescription = view.context.getString(
            when (state) {
                VoiceState.WORKING -> R.string.stop
                VoiceState.LISTENING -> R.string.voice_pause
                else -> R.string.speak
            },
        )
        circle.setColor(
            when (state) {
                VoiceState.LISTENING -> Color.rgb(24, 128, 88)
                VoiceState.WORKING -> Color.rgb(179, 38, 30)
                VoiceState.SPEAKING -> Color.rgb(15, 96, 116)
                VoiceState.PAUSED -> Color.rgb(90, 98, 102)
            },
        )
        caption.text = text
    }

    fun touchable(on: Boolean) {
        params.flags = if (on) params.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv() else params.flags or LayoutParams.FLAG_NOT_TOUCHABLE
        if (view.isAttachedToWindow) windows.updateViewLayout(view, params)
    }

    fun remove() = windows.removeView(view)

    /** Lets the whole bubble be dragged by [handle]. A touch that does not move stays a click. */
    @SuppressLint("ClickableViewAccessibility") // performClick is called for clicks.
    private fun moveWith(handle: View) {
        val slop = ViewConfiguration.get(handle.context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        handle.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    moved = moved || abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop
                    if (moved) {
                        val screen = v.resources.displayMetrics
                        params.x = (startX - (e.rawX - downX).toInt()).coerceIn(0, maxOf(0, screen.widthPixels - view.width))
                        params.y = (startY + (e.rawY - downY).toInt()).coerceIn(0, maxOf(0, screen.heightPixels - view.height))
                        windows.updateViewLayout(view, params)
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) v.performClick()
            }
            true
        }
    }

    private fun dp(value: Int) = (value * density).toInt()
}
