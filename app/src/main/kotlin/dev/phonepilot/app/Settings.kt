package dev.phonepilot.app

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import dev.phonepilot.core.Agent
import java.security.SecureRandom

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Secret that Claude must send to use the phone tools. */
    fun newToken(): String {
        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        val token = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        prefs.edit(commit = true) { putString("token", token) }
        return token
    }

    var confirmEverything: Boolean
        get() = prefs.getBoolean("confirm", false)
        set(v) = prefs.edit { putBoolean("confirm", v) }

    var screenshots: Boolean
        get() = prefs.getBoolean("screenshots", false)
        set(v) = prefs.edit { putBoolean("screenshots", v) }

    var speak: Boolean
        get() = prefs.getBoolean("speak", false)
        set(v) = prefs.edit { putBoolean("speak", v) }

    /** The language of spoken commands. Hindi also understands common English words. */
    var voiceLanguage: String
        get() = prefs.getString("voice_language", "hi-IN").orEmpty()
        set(v) = prefs.edit { putString("voice_language", v) }

    var nameOnly: Boolean
        get() = prefs.getBoolean("name_only", false)
        set(v) = prefs.edit { putBoolean("name_only", v) }

    var duringMusic: Boolean
        get() = prefs.getBoolean("during_music", true)
        set(v) = prefs.edit { putBoolean("during_music", v) }

    /** Whether the user can talk over the app. */
    var interruptible: Boolean
        get() = prefs.getBoolean("interruptible", true)
        set(v) = prefs.edit { putBoolean("interruptible", v) }

    var agent: Agent
        get() = if (prefs.getString("agent", null) == Agent.CODEX.name) Agent.CODEX else Agent.CLAUDE
        set(v) = prefs.edit { putString("agent", v.name) }

    /** Whether ChatGPT is signed in. */
    var chatGpt: Boolean
        get() = prefs.getBoolean("chatgpt", false)
        set(v) = prefs.edit { putBoolean("chatgpt", v) }

    /** The ChatGPT model, or empty for the one this app recommends. */
    var gptModel: String
        get() = prefs.getString("gpt_model", "").orEmpty()
        set(v) = prefs.edit { putString("gpt_model", v) }

    var maxSteps: Int
        get() = prefs.getInt("steps", 60)
        set(v) = prefs.edit { putInt("steps", v) }

    var blockedText: String
        get() = prefs.getString("blocked", "").orEmpty()
        set(v) = prefs.edit { putString("blocked", v) }

    /** A Claude model, [FAST], or empty for the account's default. */
    var model: String
        get() = prefs.getString("model", FAST).orEmpty()
        set(v) = prefs.edit { putString("model", v) }

    var account: AccountType
        get() = AccountType.entries.firstOrNull { it.name == prefs.getString("account", null) } ?: AccountType.NONE
        set(v) = prefs.edit { putString("account", v.name) }

    /** The API key, already encrypted by [Account]. */
    var sealedKey: String?
        get() = prefs.getString("key", null)
        set(v) = prefs.edit { putString("key", v) }

    fun setBlocked(packageName: String, on: Boolean) {
        val name = packageName.lowercase()
        blockedText = (if (on) blocked + name else blocked - name).sorted().joinToString("\n")
    }

    val blocked get() = blockedText.lines().map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

    companion object {
        /** A quick model that thinks little. */
        const val FAST = "fast"
    }
}
