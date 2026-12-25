package dev.phonepilot.app

import android.content.Context
import dev.phonepilot.core.Step

/** A few words on what is being done. */
fun stepText(context: Context, step: Step, label: String): String = when (step) {
    Step.TAP -> if (label.isBlank()) context.getString(R.string.do_tap_unnamed) else context.getString(R.string.do_tap, label)
    Step.TYPE -> context.getString(R.string.do_type, label)
    Step.OPEN -> context.getString(R.string.do_open, label)
    Step.SEARCH -> context.getString(R.string.do_search, label)
    Step.SCROLL -> context.getString(R.string.do_scroll)
    Step.SWIPE -> context.getString(R.string.do_swipe)
    Step.DRAW -> context.getString(R.string.do_draw)
    Step.KEY -> context.getString(
        when (label) {
            "back" -> R.string.do_back
            "home" -> R.string.do_home
            "enter" -> R.string.do_enter
            else -> R.string.working
        },
    )
    Step.WAIT -> context.getString(R.string.do_wait)
    Step.READ -> context.getString(R.string.do_read)
    Step.THINK -> context.getString(R.string.do_think)
}
