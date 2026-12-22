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
    fun setText(screen: Screen, element: Element, text: String): Boolean
    fun press(key: Key): Boolean
    fun apps(): List<AppInfo>
    fun openApp(packageName: String): Boolean
    /** JPEG bytes, or null if unsupported or switched off by the user. */
    fun screenshot(): ByteArray?
    /** Waits for the UI to stop changing. */
    fun settle()
}

/** Questions shown on top of whatever app is open. Both calls block until answered. */
interface Prompter {
    fun approve(question: String): Boolean
    /** @return the answer, or null if the user did not reply. */
    fun ask(question: String): String?
}
