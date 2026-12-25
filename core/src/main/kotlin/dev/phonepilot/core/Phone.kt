package dev.phonepilot.core

enum class Key { BACK, HOME, RECENTS, ENTER }

data class AppInfo(val name: String, val packageName: String)

/** The device operations. The app implements this with an accessibility service. */
interface Phone {
    fun screen(): Screen?
    /** Taps an element from [screen]; fails if it is no longer there. */
    fun tap(screen: Screen, element: Element, long: Boolean): Boolean
    fun tapAt(x: Int, y: Int, long: Boolean): Boolean
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean
    /** Moves a finger along the points. With [hold] it rests at the start first, which picks up an item. */
    fun drag(stroke: Stroke, durationMs: Long, hold: Boolean): Boolean

    /** Draws the strokes one after another for as long as [goOn] says so. */
    fun draw(strokes: List<Stroke>, goOn: () -> Boolean): Boolean
    fun setText(screen: Screen, element: Element, text: String): Boolean
    fun press(key: Key): Boolean
    fun apps(): List<AppInfo>
    fun openApp(packageName: String): Boolean
    /** Null if unsupported or switched off by the user. */
    fun screenshot(): Picture?
    /** Opens the results of a search in "youtube", "google" or "maps". False if that is not possible. */
    fun search(where: String, query: String): Boolean = false

    /** Shows the user what is going on. */
    fun show(step: Step, label: String = "") = Unit

    /** Waits for the UI to stop changing. */
    fun settle()
}

/** A JPEG. It can be smaller than the screen. */
class Picture(val bytes: ByteArray, val width: Int)

/** What an action that needs a yes would do. */
enum class AskKind { SEND, CALL, DELETE, BUY, POST, TYPE, ENTER, UNNAMED, SURFACE, MOVE, OTHER }

/**
 * A question to the user before a risky action. Everything in it is read from the screen by the app,
 * not written by the model, so it can't be used to mislead.
 */
data class Approval(
    val kind: AskKind,
    val app: String,
    /** The button, or the text to type. */
    val label: String,
    /** The text waiting in the input field. */
    val message: String = "",
    /** The person or group whose chat is open, if known. */
    val to: String = "",
    /** The full question in English, for the log and as a fallback. */
    val question: String = "",
)

interface Prompter {
    fun approve(approval: Approval): Boolean
    /** @return the answer, or null if the user did not reply. */
    fun ask(question: String): String?
}

/** What the phone is about to do, to show it to the user. */
enum class Step { TAP, TYPE, KEY, SCROLL, SWIPE, DRAW, OPEN, SEARCH, WAIT, READ, THINK }
