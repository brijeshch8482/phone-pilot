package dev.phonepilot.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.contentOrNull
import java.util.Base64

class ToolResult(val text: String, val isError: Boolean = false, val imageBase64: String? = null)

/** The tools the model can call. Every action goes through [Policy] and one lock. */
class PhoneTools(
    private val phone: Phone,
    private val policy: Policy,
    private val prompter: Prompter,
    private val session: Session,
) {
    private class ToolError(message: String) : Exception(message)
    private class Tool(val description: String, val schema: JsonObject, val run: (Args) -> ToolResult)

    private var last: Screen? = null

    private val tools: Map<String, Tool> = linkedMapOf(
        "get_screen" to Tool("Read the current screen as a list of numbered elements.", schema()) { observe("") },
        "tap" to Tool(
            "Tap an element by its ref from the latest screen. Use x and y only when no element fits.",
            schema(REF, X, Y, "long" to prop("boolean", "Long press instead of tap")),
        ) { tap(it) },
        "type_text" to Tool(
            "Replace the text in an editable element. Does not submit.",
            schema(REF, "text" to prop("string", "Text to enter"), required = listOf("ref", "text")),
        ) { type(it) },
        "press_key" to Tool(
            "Press a key. 'enter' submits the focused field.",
            schema("key" to enumProp("back", "home", "recents", "enter"), required = listOf("key")),
        ) { press(it) },
        "scroll" to Tool(
            "Scroll the screen to reveal content in a direction.",
            schema("direction" to enumProp("up", "down", "left", "right"), required = listOf("direction")),
        ) { scroll(it) },
        "open_app" to Tool(
            "Open an installed app by name or package.",
            schema("app" to prop("string", "App name, such as YouTube, or package name"), required = listOf("app")),
        ) { open(it) },
        "list_apps" to Tool("List installed apps that may be opened.", schema()) {
            ToolResult(allowedApps().joinToString("\n") { a -> "${a.name} (${a.packageName})" })
        },
        "wait" to Tool(
            "Wait for something to load, then read the screen.",
            schema("seconds" to prop("integer", "1 to 10"), required = listOf("seconds")),
        ) {
            Thread.sleep(it.int("seconds").coerceIn(1, 10) * 1000L)
            observe("Waited.")
        },
        "ask_user" to Tool(
            "Ask the user a question when something needed is unclear, and wait for the reply.",
            schema("question" to prop("string", "Short question"), required = listOf("question")),
        ) {
            val question = it.string("question")
            session.log(EntryKind.MESSAGE, question)
            val answer = prompter.ask(question) ?: throw ToolError("The user did not answer. Stop and summarise.")
            session.log(EntryKind.COMMAND, answer)
            ToolResult("User's answer: $answer")
        },
        "take_screenshot" to Tool(
            "Take a picture of the screen. Use only if get_screen lacks what is needed.", schema(),
        ) {
            current()
            val bytes = phone.screenshot() ?: throw ToolError("Screenshots are switched off or unsupported. Use get_screen.")
            // The app in front may have changed while the picture was taken.
            current()
            ToolResult("Screenshot. It may be scaled down, so take coordinates from get_screen.", imageBase64 = Base64.getEncoder().encodeToString(bytes))
        },
    )

    fun describe(): JsonArray = JsonArray(
        tools.map { (name, tool) ->
            buildJsonObject {
                put("name", JsonPrimitive(name))
                put("description", JsonPrimitive(tool.description))
                put("inputSchema", tool.schema)
            }
        },
    )

    @Synchronized
    fun call(name: String, args: JsonObject): ToolResult {
        val tool = tools[name] ?: return ToolResult("Unknown tool: $name", isError = true)
        session.beginStep()?.let { return ToolResult(it, isError = true) }
        return try {
            tool.run(Args(args))
        } catch (e: ToolError) {
            ToolResult(e.message!!, isError = true)
        } catch (e: Exception) {
            ToolResult("Failed: ${e.message ?: e.javaClass.simpleName}", isError = true)
        }
    }

    private fun current(): Screen {
        val screen = phone.screen() ?: throw ToolError("The screen can't be read right now. It may be locked. Try wait.")
        (policy.screen(screen) as? Decision.Deny)?.let {
            last = null
            throw ToolError("${it.reason} Press home to leave it, or tell the user to do this part.")
        }
        return screen
    }

    private fun observe(prefix: String): ToolResult {
        val screen = current()
        last = screen
        return ToolResult((if (prefix.isEmpty()) "" else "$prefix\n") + ScreenFormatter.format(screen))
    }

    /** Runs an approved action, then reports the resulting screen. */
    private fun act(decision: Decision, summary: String, action: () -> Boolean): ToolResult {
        when (decision) {
            is Decision.Deny -> throw ToolError(decision.reason)
            is Decision.Ask -> if (!prompter.approve(decision.question)) {
                session.log(EntryKind.ERROR, "Declined: $summary")
                throw ToolError("The user declined: $summary. Do not try it another way.")
            }
            Decision.Allow -> Unit
        }
        // The user may have pressed Stop while a question was open.
        if (!session.isRunning()) throw ToolError("The user stopped the task. Do not continue.")
        if (!action()) throw ToolError("Could not do it: $summary. The screen may have changed; call get_screen.")
        session.log(EntryKind.ACTION, summary)
        phone.settle()
        return try {
            observe("Done: $summary")
        } catch (e: ToolError) {
            ToolResult("Done: $summary\n${e.message}")
        }
    }

    private fun element(args: Args): Pair<Screen, Element> {
        val screen = last ?: throw ToolError("Call get_screen first.")
        val ref = args.int("ref")
        return screen to (screen.find(ref) ?: throw ToolError("No element [$ref] on the latest screen."))
    }

    private fun sameApp(seen: Screen) {
        if (current().packageName != seen.packageName) throw ToolError("A different app is now open. Call get_screen.")
    }

    private fun tap(args: Args): ToolResult {
        val long = args.bool("long")
        val verb = if (long) "Long press" else "Tap"
        if (args.has("ref")) {
            val (screen, e) = element(args)
            sameApp(screen)
            val name = Redactor.redact(e.label).take(60).ifBlank { e.viewId.substringAfterLast('/').ifBlank { e.role } }
            // A label row is often not clickable itself; judge the element that receives the tap too.
            val receiver = if (e.clickable) e else screen.clickableAt(e.bounds.centerX, e.bounds.centerY) ?: e
            val decision = strictest(policy.tap(screen, e.takeIf { it.label.isNotBlank() } ?: receiver), policy.tap(screen, receiver))
            return act(decision, "$verb \"$name\"") { sameApp(screen); phone.tap(screen, e, long) }
        }
        val x = args.int("x")
        val y = args.int("y")
        val screen = current()
        if (x !in 0 until screen.width || y !in 0 until screen.height) throw ToolError("Point is outside the screen.")
        val target = screen.clickableAt(x, y)
        val name = target?.label?.ifBlank { null }?.let { " (${Redactor.redact(it).take(60)})" } ?: ""
        return act(policy.tap(screen, target), "$verb at $x,$y$name") {
            // Check the point again: approval can take a while.
            val now = current()
            if (now.packageName != screen.packageName || now.clickableAt(x, y)?.label != target?.label) false
            else phone.tapAt(x, y, long)
        }
    }

    private fun strictest(a: Decision, b: Decision) = when {
        a is Decision.Deny -> a
        b is Decision.Deny -> b
        a is Decision.Ask -> a
        else -> b
    }

    private fun type(args: Args): ToolResult {
        val (screen, e) = element(args)
        sameApp(screen)
        if (!e.editable) throw ToolError("Element [${e.ref}] is not editable.")
        val text = args.string("text")
        return act(policy.type(screen, e, text), "Type \"${text.take(80)}\"") {
            sameApp(screen)
            phone.setText(screen, e, text)
        }
    }

    private fun press(args: Args): ToolResult {
        val name = args.string("key")
        val key = Key.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: throw ToolError("Unknown key: $name")
        // Back and home must work even from a blocked app, so the model can leave it.
        if (key != Key.ENTER) return act(Decision.Allow, "Press $name") { phone.press(key) }
        val screen = current()
        return act(policy.enter(screen), "Press enter") { sameApp(screen); phone.press(key) }
    }

    private fun scroll(args: Args): ToolResult {
        val s = current()
        val (cx, cy) = s.width / 2 to s.height / 2
        val (dx, dy) = s.width / 4 to s.height / 4
        val direction = args.string("direction")
        return act(Decision.Allow, "Scroll $direction") {
            when (direction) {
                "down" -> phone.swipe(cx, cy + dy, cx, cy - dy, 400)
                "up" -> phone.swipe(cx, cy - dy, cx, cy + dy, 400)
                "right" -> phone.swipe(cx + dx, cy, cx - dx, cy, 400)
                "left" -> phone.swipe(cx - dx, cy, cx + dx, cy, 400)
                else -> throw ToolError("Unknown direction: $direction")
            }
        }
    }

    private fun allowedApps() = phone.apps().filterNot { policy.isBlocked(it.packageName, it.name) }.sortedBy { it.name.lowercase() }

    private fun open(args: Args): ToolResult {
        val wanted = args.string("app").trim()
        val all = phone.apps()
        val match = all.firstOrNull { it.packageName == wanted }
            ?: all.firstOrNull { it.name.equals(wanted, ignoreCase = true) }
            ?: all.filter { it.name.contains(wanted, ignoreCase = true) }.let { hits ->
                if (hits.size > 1) throw ToolError("Several apps match: ${hits.joinToString { it.name }}. Give the exact name.")
                hits.firstOrNull()
            }
            ?: throw ToolError("No installed app matches \"$wanted\". Use list_apps.")
        return act(policy.app(match.packageName, match.name), "Open ${match.name}") { phone.openApp(match.packageName) }
    }

    private class Args(private val json: JsonObject) {
        private fun prim(name: String) = json[name] as? JsonPrimitive
        fun has(name: String) = prim(name)?.contentOrNull != null
        fun int(name: String) = prim(name)?.intOrNull ?: throw ToolError("Missing or invalid number: $name")
        fun string(name: String) = prim(name)?.contentOrNull ?: throw ToolError("Missing text: $name")
        fun bool(name: String) = prim(name)?.booleanOrNull ?: false
    }

    private companion object {
        fun prop(type: String, description: String) = buildJsonObject {
            put("type", JsonPrimitive(type))
            put("description", JsonPrimitive(description))
        }

        fun enumProp(vararg values: String) = buildJsonObject {
            put("type", JsonPrimitive("string"))
            put("enum", JsonArray(values.map(::JsonPrimitive)))
        }

        fun schema(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()) = buildJsonObject {
            put("type", JsonPrimitive("object"))
            put("properties", JsonObject(props.toMap()))
            if (required.isNotEmpty()) put("required", JsonArray(required.map(::JsonPrimitive)))
        }

        val REF = "ref" to prop("integer", "Element number from the latest screen")
        val X = "x" to prop("integer", "Horizontal pixel")
        val Y = "y" to prop("integer", "Vertical pixel")
    }
}
