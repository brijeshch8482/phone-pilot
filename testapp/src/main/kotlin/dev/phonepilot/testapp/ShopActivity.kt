package dev.phonepilot.testapp

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Three buttons of equal height below a line of text, so that the middle one can be found by position. */
class ShopActivity : Activity() {
    private var plain = 0
    private var protected = 0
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
        status.text = "Details shown: $plain, reserved: $protected"
    }
}
