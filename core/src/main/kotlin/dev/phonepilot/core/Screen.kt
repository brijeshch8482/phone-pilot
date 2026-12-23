package dev.phonepilot.core

data class Rect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    val area get() = (right - left).toLong() * (bottom - top)
    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
}

/** One visible element. [ref] is only meaningful within the [Screen] it came from. */
data class Element(
    val ref: Int,
    val role: String,
    val label: String,
    val bounds: Rect,
    val viewId: String = "",
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val password: Boolean = false,
    val checked: Boolean? = null,
    val focused: Boolean = false,
    val enabled: Boolean = true,
    val hint: String = "",
)

data class Screen(
    val packageName: String,
    val appName: String,
    val width: Int,
    val height: Int,
    val elements: List<Element>,
) {
    fun find(ref: Int) = elements.firstOrNull { it.ref == ref }

    /** The smallest clickable element under a point, which is what a tap there would hit. */
    fun clickableAt(x: Int, y: Int) =
        elements.filter { (it.clickable || it.editable) && it.bounds.contains(x, y) }.minByOrNull { it.bounds.area }

    fun focusedField() = elements.firstOrNull { it.focused && it.editable }
}

/** Turns a screen into the compact text the model reads. Private values are removed here. */
object ScreenFormatter {
    private const val MAX_LABEL = 200
    private const val MAX_ELEMENTS = 250

    fun format(screen: Screen): String = buildString {
        append("App: ${screen.appName} (${screen.packageName}), screen ${screen.width}x${screen.height}\n")
        val hideCodes = Redactor.mentionsCode(screen.elements.map { it.label })
        screen.elements.take(MAX_ELEMENTS).forEach { e ->
            append("[${e.ref}] ${e.role}")
            val label = when {
                e.password -> "(password field, hidden)"
                else -> Redactor.redact(e.label, hideCodes).replace(Regex("\\s+"), " ").take(MAX_LABEL)
            }
            if (label.isNotEmpty()) append(" \"$label\"")
            else if (e.viewId.isNotEmpty()) append(" id=${e.viewId.substringAfterLast('/')}")
            append(" @${e.bounds.centerX},${e.bounds.centerY}")
            if (e.clickable) append(" clickable")
            if (e.editable) append(" editable")
            if (e.scrollable) append(" scrollable")
            if (e.focused) append(" focused")
            e.checked?.let { append(if (it) " checked" else " unchecked") }
            if (!e.enabled) append(" disabled")
            append('\n')
        }
        val extra = screen.elements.size - MAX_ELEMENTS
        if (extra > 0) append("($extra more elements not shown; scroll to reach them)\n")
        if (screen.elements.isEmpty()) append("(no readable elements)\n")
    }
}

/** Removes one-time codes and card numbers from text before it leaves the phone. */
object Redactor {
    private val codeWords = Regex(
        "\\b(otp|one[- ]time|verification|verify|passcode|security code|login code|code is|cvv|pin)\\b|ओटीपी|कोड|पिन",
        RegexOption.IGNORE_CASE,
    )
    private val shortCode = Regex("(?<![\\d.,:/])\\d(?:[ -]?\\d){2,7}(?![\\d.,:/]*\\d)")
    private val card = Regex("(?<!\\d)\\d(?:[ -]?\\d){12,18}(?!\\d)")

    fun mentionsCode(labels: List<String>) = labels.any { codeWords.containsMatchIn(it) }

    fun redact(text: String, hideCodes: Boolean = mentionsCode(listOf(text))): String {
        val noCards = card.replace(text, "[hidden number]")
        return if (hideCodes) shortCode.replace(noCards, "[hidden code]") else noCards
    }
}
