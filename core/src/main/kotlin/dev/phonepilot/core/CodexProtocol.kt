package dev.phonepilot.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** How to run Codex so that it has the phone tools and nothing else. Checked with the version in [VERSION]. */
object CodexProtocol {
    const val VERSION = "0.180.0"
    /** The environment variable that carries the secret of the phone tools. */
    const val TOKEN = "PHONE_PILOT_TOKEN"
    const val DEFAULT_MODEL = "gpt-6.1-terra"

    /** Everything that would give the model a shell, files, a browser or other agents. */
    private val off = listOf(
        "shell_tool", "unified_exec", "code_mode", "code_mode_host", "multi_agent", "multi_agent_v2", "view_image", "image_generation",
        "browser_use", "in_app_browser", "computer_use", "apps", "plugins", "hooks", "goals", "memories", "sleep_tool", "tool_suggest",
        "skill_mcp_dependency_install", "workspace_dependencies", "statsig_gates",
    )

    /** For an agent without the phone tools, with its instructions in [prompt]. */
    fun plainArguments(folder: String, prompt: String) = arguments(folder, listOf("-c", "mcp_servers.phone.enabled=false", "-c", "model_instructions_file=\"$folder/$prompt\""))

    fun arguments(folder: String, extra: List<String> = emptyList()) = buildList {
        addAll(listOf("exec", "--json", "--ephemeral", "--skip-git-repo-check", "--strict-config", "--ignore-rules"))
        off.forEach { addAll(listOf("--disable", it)) }
        addAll(extra)
        addAll(listOf("-C", folder, "-"))
    }

    /** The settings file. It lies in [folder], which must be Codex's home. */
    fun config(folder: String, model: String, effort: String, url: String) = """
        model = "${model.ifEmpty { DEFAULT_MODEL }}"
        model_reasoning_effort = "${effort.ifEmpty { "low" }}"
        model_catalog_json = "$folder/models.json"
        model_instructions_file = "$folder/prompt.txt"
        cli_auth_credentials_store = "file"
        approval_policy = "never"
        sandbox_mode = "read-only"
        web_search = "disabled"
        check_for_update_on_startup = false
        [skills]
        include_instructions = false
        [skills.bundled]
        enabled = false
        [analytics]
        enabled = false
        [mcp_servers.phone]
        url = "$url"
        bearer_token_env_var = "$TOKEN"
        default_tools_approval_mode = "approve"
        tool_timeout_sec = 300
    """.trimIndent() + "\n"

    /**
     * Newer models are set up to use tools by writing programs. This rewrites the output of
     * `codex debug models` so that they call the phone tools directly and get no others.
     */
    fun catalog(models: String): String {
        val all = parseObject(models)?.list("models").orEmpty()
        require(all.isNotEmpty()) { "Codex returned no models" }
        val changes = mapOf(
            "tool_mode" to JsonPrimitive("direct"),
            "shell_type" to JsonPrimitive("disabled"),
            "supports_search_tool" to JsonPrimitive(false),
            "apply_patch_tool_type" to JsonNull,
            "multi_agent_version" to JsonNull,
            "experimental_supported_tools" to JsonArray(emptyList()),
            "include_skills_usage_instructions" to JsonPrimitive(false),
        )
        return JsonObject(mapOf("models" to JsonArray(all.map { JsonObject(it + changes) }))).toString()
    }

    fun read(line: String): AgentEvent? {
        val event = parseObject(line) ?: return null
        return when (event.text("type")) {
            "item.completed" -> event.child("item")?.takeIf { it.text("type") == "agent_message" }?.text("text")?.trim()?.ifEmpty { null }
                ?.let { AgentEvent.Text(it) }
            "turn.completed" -> AgentEvent.End("", failed = false)
            "turn.failed" -> {
                val reason = event.child("error")?.text("message").orEmpty().ifEmpty { "ChatGPT could not do it." }
                AgentEvent.End(explain(reason), failed = true)
            }
            // "error" events are also used for reconnecting, so only turn.failed counts.
            else -> null
        }
    }

    /** Makes an error readable. Without a sign-in Codex ends at once and only prints one. */
    fun explain(reason: String): String {
        val signedOut = listOf("401", "Unauthorized", "Not logged in", "log in", "sign in", "refresh token").any { it in reason }
        return if (signedOut) "ChatGPT is signed out. Sign in again from Settings." else readable(reason)
    }

    /** Errors from the service often come as JSON inside the message. */
    private fun readable(reason: String): String {
        val inner = parseObject(reason) ?: return reason.take(500)
        return (inner.child("error")?.text("message") ?: inner.text("detail")).ifEmpty { reason }.take(500)
    }
}
