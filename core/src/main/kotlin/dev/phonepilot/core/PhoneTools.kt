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
        "get_screen" to Tool("Read the current screen as a list of numbered elements.", schema()) {
            phone.show(Step.READ)
            observe("")
        },
        "tap" to Tool(
            "Tap an element by its ref from the latest screen. Use x and y only when no element fits.",
            schema(REF, X, Y, "long" to prop("boolean", "Long press instead of tap")),
        ) { tap(it) },
        "type_text" to Tool(
            "Replace the text in an editable element. Set submit to press enter after it, for a search.",
            schema(REF, "text" to prop("string", "Text to enter"), "submit" to prop("boolean", "Press enter afterwards"), required = listOf("ref", "text")),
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
        "search" to Tool(
            "Search in one step and get the results on screen. The quickest way to find a video, a web page or a place.",
            schema("where" to enumProp("youtube", "google", "maps"), "query" to prop("string", "What to search for"), required = listOf("where", "query")),
        ) { search(it) },
        "list_apps" to Tool("List installed apps that may be opened.", schema()) {
            ToolResult(allowedApps().joinToString("\n") { a -> "${a.name} (${a.packageName})" })
        },
        "wait" to Tool(
            "Wait for something to load, then read the screen.",
            schema("seconds" to prop("integer", "1 to 10"), required = listOf("seconds")),
        ) {
            phone.show(Step.WAIT)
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
        } finally {
            phone.show(Step.THINK)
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

    /**
     * Runs an approved action, then reports the resulting screen. If [before] gives the screen just before the action
     * and it still looks the same afterwards, the report says so.
     */
    private fun act(
        decision: Decision, summary: String, step: Step, label: String = "", report: Boolean = true, before: () -> Screen? = { null }, action: () -> Boolean,
    ): ToolResult {
        val task = session.state.value.task?.id
        when (decision) {
            is Decision.Deny -> throw ToolError(decision.reason)
            is Decision.Ask -> if (!prompter.approve(approval(decision))) {
                session.log(EntryKind.ERROR, "Declined: $summary")
                throw ToolError("The user declined: $summary. Do not try it another way.")
            }
            Decision.Allow -> Unit
        }
        // The user may have pressed Stop while a question was open.
        if (task == null || !session.isRunning(task)) throw ToolError("The user stopped the task. Do not continue.")
        phone.show(step, label)
        if (!action()) throw ToolError("Could not do it: $summary. The screen may have changed; call get_screen.")
        session.log(EntryKind.ACTION, summary)
        phone.settle()
        if (!report) return ToolResult("Done: $summary")
        return try {
            val result = observe("")
            val old = before()?.let(ScreenFormatter::format)
            ToolResult((if (old == result.text) "$summary: $NO_CHANGE" else "Done: $summary") + "\n" + result.text)
        } catch (e: ToolError) {
            ToolResult("Done: $summary\n${e.message}")
        }
    }

    /** Adds what the user should know before saying yes: what is written, and to whom. */
    private fun approval(ask: Decision.Ask): Approval {
        val screen = phone.screen()
        val sends = ask.kind == AskKind.SEND || ask.kind == AskKind.ENTER || ask.kind == AskKind.POST
        val message = if (!sends) "" else screen?.elements.orEmpty()
            .filter { it.editable && !it.password && it.hint != it.label && !it.label.startsWith("(empty") }
            .maxByOrNull { it.label.length }?.label.orEmpty()
        val to = screen?.elements.orEmpty().firstOrNull { it.viewId.endsWith(":id/conversation_contact_name") }?.label.orEmpty()
        return Approval(ask.kind, screen?.appName.orEmpty(), ask.label, Redactor.redact(message).take(300), to.take(60), ask.question)
    }

    private fun element(args: Args): Pair<Screen, Element> {
        val screen = last ?: throw ToolError("Call get_screen first.")
        val ref = args.int("ref")
        return screen to (screen.find(ref) ?: throw ToolError("No element [$ref] on the latest screen."))
    }

    /** The screen now, if it is still from the same app. */
    private fun sameApp(seen: Screen): Screen {
        val now = current()
        if (now.packageName != seen.packageName) throw ToolError("A different app is now open. Call get_screen.")
        return now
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
            var before: Screen? = null
            return act(decision, "$verb \"$name\"", Step.TAP, name, before = { before }) {
                before = sameApp(screen)
                phone.tap(screen, e, long)
            }
        }
        val x = args.int("x")
        val y = args.int("y")
        val screen = current()
        if (x !in 0 until screen.width || y !in 0 until screen.height) throw ToolError("Point is outside the screen.")
        val target = screen.clickableAt(x, y)
        val name = target?.label?.ifBlank { null }?.let { " (${Redactor.redact(it).take(60)})" } ?: ""
        var before: Screen? = null
        return act(policy.tap(screen, target), "$verb at $x,$y$name", Step.TAP, target?.label?.let { Redactor.redact(it).take(60) }.orEmpty(), before = { before }) {
            // Check the point again: approval can take a while.
            val now = current()
            before = now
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
        val submit = args.bool("submit")
        val typed = act(policy.type(screen, e, text), "Type \"${text.take(80)}\"", Step.TYPE, text.take(60), report = !submit) {
            sameApp(screen)
            phone.setText(screen, e, text)
        }
        return if (submit) enter() else typed
    }

    private fun press(args: Args): ToolResult {
        val name = args.string("key")
        val key = Key.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: throw ToolError("Unknown key: $name")
        // Back and home must work even from a blocked app, so the model can leave it.
        if (key != Key.ENTER) return act(Decision.Allow, "Press $name", Step.KEY, name) { phone.press(key) }
        return enter()
    }

    private fun enter(): ToolResult {
        val screen = current()
        return act(policy.enter(screen), "Press enter", Step.KEY, "enter") { sameApp(screen); phone.press(Key.ENTER) }
    }

    private fun search(args: Args): ToolResult {
        val where = args.string("where")
        val query = args.string("query").trim().take(200)
        if (where !in listOf("youtube", "google", "maps") || query.isEmpty()) throw ToolError("Give where and query.")
        return act(policy.search(where, query), "Search $where for \"${query.take(80)}\"", Step.SEARCH, query.take(60)) { phone.search(where, query) }
    }

    private fun scroll(args: Args): ToolResult {
        val s = current()
        val (cx, cy) = s.width / 2 to s.height / 2
        val (dx, dy) = s.width / 4 to s.height / 4
        val direction = args.string("direction")
        return act(Decision.Allow, "Scroll $direction", Step.SCROLL, direction) {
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
        return act(policy.app(match.packageName, match.name), "Open ${match.name}", Step.OPEN, match.name) { phone.openApp(match.packageName) }
    }

    private class Args(private val json: JsonObject) {
        private fun prim(name: String) = json[name] as? JsonPrimitive
        fun has(name: String) = prim(name)?.contentOrNull != null
        fun int(name: String) = prim(name)?.intOrNull ?: throw ToolError("Missing or invalid number: $name")
        fun string(name: String) = prim(name)?.contentOrNull ?: throw ToolError("Missing text: $name")
        fun bool(name: String) = prim(name)?.booleanOrNull ?: false
    }

    private companion object {
        const val NO_CHANGE = "no change on the screen yet. It may have had no effect, so do not report it as done unless something shows that it worked."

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
