package dev.phonepilot.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.animation.DecelerateInterpolator

/** A mouse pointer above all apps: it moves to where the next tap goes, shows the tap as a ring, and says what is being done. */
@SuppressLint("ViewConstructor")
class Pointer(context: Context, private val windows: WindowManager) : View(context) {
    private val density = context.resources.displayMetrics.density
    private var px = context.resources.displayMetrics.widthPixels / 2f
    private var py = context.resources.displayMetrics.heightPixels / 2f
    private var ring = 1f
    private var label = ""
    private var move: ValueAnimator? = null
    private var pulse: ValueAnimator? = null
    private val corner = IntArray(2)

    private val arrow = Path().apply {
        moveTo(0f, 0f); lineTo(0f, 22f); lineTo(5.5f, 17f); lineTo(9.5f, 25.5f); lineTo(13f, 24f); lineTo(9f, 15.5f); lineTo(16f, 15.5f); close()
        transform(android.graphics.Matrix().apply { setScale(density * 1.2f, density * 1.2f) })
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; setShadowLayer(4 * density, 0f, 2 * density, Color.argb(120, 0, 0, 0)) }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(15, 76, 92); style = Paint.Style.STROKE; strokeWidth = 1.6f * density; strokeJoin = Paint.Join.ROUND }
    private val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * density }
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(235, 26, 32, 35) }
    private val words = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 13 * context.resources.displayMetrics.scaledDensity }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        windows.addView(this, LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "Phone Pilot pointer"
        })
    }

    fun say(text: String) {
        label = text
        invalidate()
    }

    /** Glides to a point on the screen, and shows a click there if [click] is set. */
    fun moveTo(x: Int, y: Int, click: Boolean) {
        move?.cancel()
        val (fromX, fromY) = px to py
        move = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MOVE_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val f = it.animatedValue as Float
                px = fromX + (x - fromX) * f
                py = fromY + (y - fromY) * f
                invalidate()
            }
            start()
        }
        if (!click) return
        pulse?.cancel()
        pulse = ValueAnimator.ofFloat(0f, 1f).apply {
            startDelay = MOVE_MS
            duration = 450
            addUpdateListener { ring = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    fun remove() {
        move?.cancel()
        pulse?.cancel()
        windows.removeView(this)
    }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(corner)
        canvas.translate(-corner[0].toFloat(), -corner[1].toFloat())
        if (ring < 1f) {
            circle.color = Color.argb(((1 - ring) * 255).toInt(), 24, 160, 190)
            canvas.drawCircle(px, py, (8 + 26 * ring) * density, circle)
        }
        canvas.save()
        canvas.translate(px, py)
        canvas.drawPath(arrow, fill)
        canvas.drawPath(arrow, edge)
        canvas.restore()
        if (label.isEmpty()) return
        val screenWidth = width + corner[0]
        val pad = 10 * density
        val text = TextUtils.ellipsize(label, words, 210 * density, TextUtils.TruncateAt.END).toString()
        val chipWidth = words.measureText(text) + 2 * pad
        val chipHeight = 30 * density
        // Below and right of the arrow, or on the other side near an edge.
        val left = (px + 20 * density).coerceAtMost(screenWidth - chipWidth - 8 * density).coerceAtLeast(8 * density)
        val top = if (py + 70 * density + chipHeight < height + corner[1]) py + 34 * density else py - 12 * density - chipHeight
        canvas.drawRoundRect(left, top, left + chipWidth, top + chipHeight, chipHeight / 2, chipHeight / 2, chip)
        canvas.drawText(text, left + pad, top + chipHeight / 2 - (words.ascent() + words.descent()) / 2, words)
    }

    companion object {
        const val MOVE_MS = 160L
    }
}
