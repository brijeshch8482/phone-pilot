package dev.phonepilot.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class AccountType { NONE, SUBSCRIPTION, API_KEY }

/** Which Claude account runs the tasks. Subscription sign-ins are kept by Claude Code itself. */
class Account(private val settings: Settings, private val linux: LinuxEnv) {
    val type = MutableStateFlow(settings.account)

    private fun use(value: AccountType) {
        settings.account = value
        type.value = value
    }

    fun useKey(key: String) {
        settings.sealedKey = seal(key.trim())
        use(AccountType.API_KEY)
    }

    /** Asks Claude Code whether a subscription is signed in, and switches to it if so. */
    suspend fun checkSubscription(): Boolean = withContext(Dispatchers.IO) {
        val signedIn = try {
            val output = linux.capture(listOf("/${LinuxEnv.CLAUDE}", "auth", "status", "--json")).second
            JSONObject(output.substring(output.indexOf('{').coerceAtLeast(0))).optBoolean("loggedIn")
        } catch (_: IOException) {
            false
        } catch (_: JSONException) {
            false
        }
        if (signedIn) {
            settings.sealedKey = null
            use(AccountType.SUBSCRIPTION)
        }
        signedIn
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        val was = type.value
        use(AccountType.NONE)
        settings.sealedKey = null
        if (was == AccountType.SUBSCRIPTION) {
            try {
                linux.capture(listOf("/${LinuxEnv.CLAUDE}", "auth", "logout"))
            } catch (_: IOException) {
                // Nothing is signed in as far as this app is concerned.
            }
        }
    }

    /** What Claude Code needs in its environment for the current account. */
    fun environment(): Map<String, String> {
        if (type.value != AccountType.API_KEY) return emptyMap()
        val key = settings.sealedKey?.let(::unseal) ?: throw IOException("The saved API key can't be read. Enter it again in Settings.")
        return mapOf("ANTHROPIC_API_KEY" to key)
    }

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    private fun seal(text: String): String {
        val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, secret()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    private fun unseal(text: String): String? = try {
        val data = Base64.decode(text, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, data, 0, 12)) }
        String(cipher.doFinal(data, 12, data.size - 12))
    } catch (_: GeneralSecurityException) {
        null
    }

    private companion object {
        const val ALIAS = "claude-api-key"
        const val CIPHER = "AES/GCM/NoPadding"
    }
}
