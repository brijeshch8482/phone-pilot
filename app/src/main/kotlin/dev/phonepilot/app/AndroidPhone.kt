package dev.phonepilot.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.graphics.scale
import dev.phonepilot.core.AppInfo
import dev.phonepilot.core.Element
import dev.phonepilot.core.Key
import dev.phonepilot.core.Phone
import dev.phonepilot.core.Picture
import dev.phonepilot.core.Rect
import dev.phonepilot.core.Screen
import dev.phonepilot.core.Step
import dev.phonepilot.core.Stroke
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Reads and controls the screen. Called from the server's worker threads, one call at a time. */
class AndroidPhone(private val service: PilotService, private val settings: Settings) : Phone {
    private class Snapshot(val screen: Screen, val nodes: List<AccessibilityNodeInfo>)

    /** Recent snapshots. Safety re-checks add new ones after the one the model saw. */
    private val snapshots = ArrayDeque<Snapshot>()

    override fun screen(): Screen? {
        if (service.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return null
        repeat(5) {
            activeRoot()?.let { return capture(it) }
            Thread.sleep(200)
        }
        return null
    }

    /** The window in use, ignoring this app's own overlays and the keyboard. */
    private fun activeRoot(): AccessibilityNodeInfo? {
        val windows = service.windows.filter {
            it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD
        }
        val window = windows.firstOrNull { it.isActive }
            ?: windows.firstOrNull { it.isFocused }
            ?: windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }
        return window?.root
    }

    private fun capture(root: AccessibilityNodeInfo): Screen {
        val size = service.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val elements = ArrayList<Element>()
        val nodes = ArrayList<AccessibilityNodeInfo>()

        fun visit(node: AccessibilityNodeInfo, depth: Int, covered: Boolean) {
            if (depth > 60 || elements.size >= 600 || !node.isVisibleToUser) return
            val interactive = node.isClickable || node.isEditable || node.isScrollable || node.isCheckable || node.isLongClickable
            val label = label(node)
            val bounds = bounds(node)
            // A clickable row already carries the text of its plain children.
            val keep = interactive || (label.isNotBlank() && !covered)
            if (keep && bounds.right > bounds.left && bounds.bottom > bounds.top) {
                nodes += node
                elements += Element(
                    ref = nodes.size,
                    role = node.className?.toString()?.substringAfterLast('.') ?: "View",
                    label = label,
                    bounds = bounds,
                    viewId = node.viewIdResourceName.orEmpty(),
                    clickable = node.isClickable || node.isCheckable,
                    editable = node.isEditable,
                    scrollable = node.isScrollable,
                    password = node.isPassword,
                    checked = if (node.isCheckable) checked(node) else null,
                    focused = node.isFocused,
                    enabled = node.isEnabled,
                    hint = if (node.isEditable) node.hintText?.toString().orEmpty() else "",
                )
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, depth + 1, covered || node.isClickable) }
        }
        visit(root, 0, false)

        val pkg = root.packageName?.toString().orEmpty()
        val screen = Screen(pkg, appName(pkg), size.width(), size.height(), elements)
        snapshots.addLast(Snapshot(screen, nodes))
        while (snapshots.size > 8) snapshots.removeFirst()
        return screen
    }

    @Suppress("DEPRECATION")
    private fun checked(node: AccessibilityNodeInfo) = node.isChecked

    private fun ownLabel(node: AccessibilityNodeInfo): String {
        if (node.isPassword) return ""
        val text = node.text?.toString().orEmpty()
        val description = node.contentDescription?.toString().orEmpty()
        return when {
            node.isEditable && node.isShowingHintText -> "(empty, hint: $text)"
            text.isNotBlank() && description.isNotBlank() && text != description -> "$text, $description"
            text.isNotBlank() -> text
            description.isNotBlank() -> description
            else -> node.hintText?.toString().orEmpty()
        }
    }

    private fun label(node: AccessibilityNodeInfo): String {
        val own = ownLabel(node)
        if (own.isNotBlank() || !node.isClickable || node.isEditable) return own
        val parts = ArrayList<String>()
        fun collect(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 8 || parts.size >= 8) return
            for (i in 0 until n.childCount) {
                val child = n.getChild(i) ?: continue
                if (child.isClickable || !child.isVisibleToUser) continue
                ownLabel(child).takeIf { it.isNotBlank() }?.let { parts += it }
                collect(child, depth + 1)
            }
        }
        collect(node, 0)
        return parts.joinToString(" | ")
    }

    private fun bounds(node: AccessibilityNodeInfo): Rect {
        val r = android.graphics.Rect().also(node::getBoundsInScreen)
        return Rect(r.left, r.top, r.right, r.bottom)
    }

    private fun appName(pkg: String) = try {
        val pm = service.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
        pkg
    }

    /** The live node for an element, or null if it is gone or now shows something else. */
    private fun live(screen: Screen, element: Element): AccessibilityNodeInfo? {
        val node = snapshots.firstOrNull { it.screen === screen }?.nodes?.getOrNull(element.ref - 1) ?: return null
        return node.takeIf { it.refresh() && it.isVisibleToUser && label(it) == element.label }
    }

    override fun tap(screen: Screen, element: Element, long: Boolean): Boolean {
        service.point(element.bounds.centerX, element.bounds.centerY, click = true)
        val node = live(screen, element) ?: return false
        val direct = if (long) node.isLongClickable else node.isClickable
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        if (direct && node.performAction(action)) return true
        val now = bounds(node)
        // A gesture lands on whatever is there, so only use it where the element was approved.
        return now == element.bounds && press(now.centerX, now.centerY, long)
    }

    override fun tapAt(x: Int, y: Int, long: Boolean): Boolean {
        service.point(x, y, click = true)
        return press(x, y, long)
    }

    private fun press(x: Int, y: Int, long: Boolean) =
        gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, if (long) 700 else 60)

    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
        service.point(x2, y2, click = false)
        return gesture(
            Path().apply {
                moveTo(x1.toFloat(), y1.toFloat())
                lineTo(x2.toFloat(), y2.toFloat())
            },
            durationMs,
        )
    }

    private fun path(stroke: Stroke) = Path().apply {
        stroke.points.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }
    }

    override fun drag(stroke: Stroke, durationMs: Long, hold: Boolean): Boolean {
        val start = stroke.points.first()
        val end = stroke.points.last()
        service.point(end.x.toInt(), end.y.toInt(), click = false)
        val path = path(stroke)
        if (!hold) return gesture(path, durationMs)
        val rest = GestureDescription.StrokeDescription(Path().apply { moveTo(start.x, start.y) }, 0, 700, true)
        // A gesture must reach the app, not the floating button above it.
        return service.belowBubble { dispatch(rest, 700) && dispatch(rest.continueStroke(path, 0, durationMs, false), durationMs) }
    }

    override fun draw(strokes: List<Stroke>, goOn: () -> Boolean): Boolean {
        return service.belowBubble {
            strokes.all { stroke ->
                // Slow enough for smooth curves: Android moves the finger about every 16 ms.
                val duration = (stroke.length / 1.2f).toLong().coerceIn(80, 8000)
                goOn() && dispatch(GestureDescription.StrokeDescription(path(stroke), 0, duration), duration).also { Thread.sleep(40) }
            }
        }
    }

    private fun gesture(path: Path, durationMs: Long) = service.belowBubble { dispatch(GestureDescription.StrokeDescription(path, 0, durationMs), durationMs) }

    private fun dispatch(stroke: GestureDescription.StrokeDescription, durationMs: Long): Boolean {
        val done = CountDownLatch(1)
        var completed = false
        val description = GestureDescription.Builder().addStroke(stroke).build()
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { completed = true; done.countDown() }
            override fun onCancelled(g: GestureDescription?) = done.countDown()
        }
        return service.dispatchGesture(description, callback, null) && done.await(durationMs + 3000, TimeUnit.MILLISECONDS) && completed
    }

    override fun setText(screen: Screen, element: Element, text: String): Boolean {
        service.point(element.bounds.centerX, element.bounds.centerY, click = true)
        val node = live(screen, element) ?: return false
        if (!node.isEditable || node.isPassword) return false
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    override fun press(key: Key): Boolean = when (key) {
        Key.BACK -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        Key.HOME -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        Key.RECENTS -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
        Key.ENTER -> activeRoot()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?.performAction(AccessibilityAction.ACTION_IME_ENTER.id) == true
    }

    override fun apps(): List<AppInfo> {
        val pm = service.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { AppInfo(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.packageName }
    }

    override fun openApp(packageName: String): Boolean {
        val intent = service.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        waitFor(packageName)
        return true
    }

    /** Slow phones need a moment before the new window appears. */
    private fun waitFor(packageName: String) {
        val deadline = SystemClock.uptimeMillis() + 8000
        while (SystemClock.uptimeMillis() < deadline && activeRoot()?.packageName != packageName) Thread.sleep(100)
    }

    override fun search(where: String, query: String): Boolean {
        val words = Uri.encode(query)
        val intents = when (where) {
            "youtube" -> listOf(
                Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube").putExtra("query", query),
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$words")),
            )
            "maps" -> listOf(
                Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$words")),
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/?api=1&query=$words")),
            )
            else -> listOf(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$words")))
        }
        for (intent in intents) {
            val target = intent.resolveActivity(service.packageManager)?.packageName ?: continue
            try {
                service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                continue
            } catch (_: SecurityException) {
                continue
            }
            // "android" is the list of apps to choose from.
            if (target != "android") waitFor(target)
            Thread.sleep(700) // Results come from the internet.
            return true
        }
        return false
    }

    override fun show(step: Step, label: String) = service.show(step, label)

    override fun screenshot(): Picture? {
        if (!settings.screenshots) return null
        val done = CountDownLatch(1)
        var picture: Picture? = null
        service.takeScreenshot(Display.DEFAULT_DISPLAY, { it.run() }, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                try {
                    result.hardwareBuffer.use { buffer ->
                        val full = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                        if (full != null) {
                            val factor = minOf(1f, 1400f / maxOf(full.width, full.height))
                            val small = full.scale((full.width * factor).toInt(), (full.height * factor).toInt())
                            picture = Picture(ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 75, it) }.toByteArray(), small.width)
                        }
                    }
                } finally {
                    done.countDown()
                }
            }

            override fun onFailure(errorCode: Int) = done.countDown()
        })
        done.await(5, TimeUnit.SECONDS)
        return picture
    }

    override fun settle() {
        val start = SystemClock.uptimeMillis()
        Thread.sleep(250)
        while (SystemClock.uptimeMillis() - start < 3000 && SystemClock.uptimeMillis() - service.lastUiChange < 250) Thread.sleep(40)
    }
}
