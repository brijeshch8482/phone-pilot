package dev.phonepilot.app

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import java.security.SecureRandom

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Shared secret between this app and the Termux bridge. */
    val token: String
        @Synchronized get() = prefs.getString("token", null) ?: newToken()

    @Synchronized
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

    var maxSteps: Int
        get() = prefs.getInt("steps", 60)
        set(v) = prefs.edit { putInt("steps", v) }

    var blockedText: String
        get() = prefs.getString("blocked", "").orEmpty()
        set(v) = prefs.edit { putString("blocked", v) }

    val blocked get() = blockedText.lines().map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
}
