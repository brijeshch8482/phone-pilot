package dev.phonepilot.testapp

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot

/** Rows of equal height, so that one that can't be seen can be found by position: a line of text, three buttons and a canvas. */
class ShopActivity : Activity() {
    private var plain = 0
    private var protected = 0
    private var lines = 0
    private var drawn = 0f
    private lateinit var status: TextView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        status = TextView(this)
        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(status, row())
            addView(button("Show details") { plain++; update() }, row())
            // Only services that declare themselves an accessibility tool can see this one.
            addView(button("Reserve") { protected++; update() }.apply { setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES) }, row())
            addView(button("Does nothing") {}, row())
            addView(Canvas(this@ShopActivity), row())
        }
        setContentView(rows)
        update()
    }

    private fun row() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { action() }
    }

    private fun update() {
        status.text = "Details shown: $plain, reserved: $protected, lines: $lines, drawn: ${drawn.toInt()}"
    }

    /** Counts lines and their length. Accessibility sees nothing here, as in most games and drawing apps. */
    private inner class Canvas(context: Context) : View(context) {
        private var x0 = 0f
        private var y0 = 0f

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_MOVE || event.action == MotionEvent.ACTION_UP) drawn += hypot(event.x - x0, event.y - y0)
            x0 = event.x
            y0 = event.y
            if (event.action == MotionEvent.ACTION_UP) lines++
            update()
            return true
        }
    }
}
