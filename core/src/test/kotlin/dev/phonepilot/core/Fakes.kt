package dev.phonepilot.core

/** A simulated phone with a YouTube-like search app and a chat app. */
class FakePhone : Phone {
    var pkg = "launcher"
    var typed = ""
    val done = mutableListOf<String>()
    var picture: Picture? = null
    var onTap: () -> Unit = {}

    override fun screen(): Screen {
        val e = when (pkg) {
            "com.google.android.youtube" -> listOf(
                Element(1, "EditText", typed, Rect(0, 0, 800, 100), viewId = "x:id/search_edit_text", clickable = true, editable = true, focused = true),
                Element(2, "Button", "Settings menu", Rect(800, 0, 1000, 100), clickable = true),
                Element(3, "Text", if ("ENTER" in done) "Results for $typed" else "Home", Rect(0, 200, 1000, 300)),
            )
            "com.whatsapp" -> listOf(
                Element(1, "EditText", typed, Rect(0, 1800, 800, 1900), viewId = "x:id/entry", clickable = true, editable = true, focused = true),
                Element(2, "ImageButton", "Send", Rect(800, 1800, 1000, 1900), clickable = true),
                Element(3, "Text", "Your OTP is 482913", Rect(0, 200, 1000, 300)),
                Element(4, "EditText", "hunter2", Rect(0, 400, 1000, 500), editable = true, password = true),
                Element(5, "ImageView", "", Rect(0, 600, 100, 700), clickable = true),
            )
            "com.example.shop" -> listOf(Element(1, "View", "Slide to pay", Rect(100, 1700, 900, 1850)))
            else -> emptyList()
        }
        return Screen(pkg, pkg.substringAfterLast('.'), 1000, 2000, e)
    }
    private fun did(s: String): Boolean { done += s; return true }
    override fun tap(screen: Screen, element: Element, long: Boolean) = did("tap ${element.label}").also { onTap() }
    override fun tapAt(x: Int, y: Int, long: Boolean) = did("tapAt $x,$y").also { onTap() }
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = did("swipe")
    override fun drag(stroke: Stroke, durationMs: Long, hold: Boolean) = did("drag ${stroke.points} $durationMs $hold")
    override fun draw(strokes: List<Stroke>, goOn: () -> Boolean) = did("draw ${strokes.size}")
    override fun setText(screen: Screen, element: Element, text: String): Boolean { typed = text; return did("type $text") }
    override fun press(key: Key): Boolean { if (key == Key.HOME) pkg = "launcher"; return did(key.name) }
    override fun apps() = listOf(AppInfo("YouTube", "com.google.android.youtube"), AppInfo("WhatsApp", "com.whatsapp"), AppInfo("PhonePe", "com.phonepe.app"))
    override fun openApp(packageName: String): Boolean { pkg = packageName; return did("open $packageName") }
    override fun screenshot(): Picture? = picture
    override fun search(where: String, query: String): Boolean { pkg = "com.google.android.youtube"; typed = query; done += "ENTER"; return true }
    override fun settle() = Unit
}

class FakePrompter(var approve: Boolean = false, var answer: String? = null) : Prompter {
    val asked = mutableListOf<String>()
    var onAsk: () -> Unit = {}
    val approvals = mutableListOf<Approval>()
    override fun approve(approval: Approval): Boolean { asked += approval.question; approvals += approval; onAsk(); return approve }
    override fun ask(question: String): String? { asked += question; return answer }
}
