package dev.phonepilot.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.phonepilot.core.Agent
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

enum class AccountType { NONE, SUBSCRIPTION, API_KEY, CHATGPT }

/** Which agent runs the tasks, and with which account. The agents keep their subscription sign-ins themselves. */
class Account(private val settings: Settings, private val linux: LinuxEnv) {
    val agent = MutableStateFlow(settings.agent)

    /** How the chosen agent is signed in. */
    val type = MutableStateFlow(current())

    /** Counts sign-ins, so that an agent that still runs with the old account is replaced. */
    @Volatile
    var changes = 0
        private set

    private fun current() = when {
        settings.agent == Agent.CLAUDE -> settings.account
        settings.chatGpt -> AccountType.CHATGPT
        else -> AccountType.NONE
    }

    private fun update() {
        changes++
        agent.value = settings.agent
        type.value = current()
    }

    fun choose(value: Agent) {
        settings.agent = value
        update()
    }

    fun useKey(key: String) {
        settings.sealedKey = seal(key.trim())
        settings.account = AccountType.API_KEY
        choose(Agent.CLAUDE)
    }

    /** Asks the agent whether a subscription is signed in, and switches to it if so. */
    suspend fun checkSubscription(agent: Agent): Boolean = withContext(Dispatchers.IO) {
        val program = LinuxEnv.program(agent)
        val signedIn = try {
            if (agent == Agent.CODEX) {
                val (code, output) = linux.capture(listOf(program, "login", "status"))
                code == 0 && "ChatGPT" in output
            } else {
                val output = linux.capture(listOf(program, "auth", "status", "--json")).second
                JSONObject(output.substring(output.indexOf('{').coerceAtLeast(0))).optBoolean("loggedIn")
            }
        } catch (_: IOException) {
            false
        } catch (_: JSONException) {
            false
        }
        if (signedIn) {
            if (agent == Agent.CODEX) settings.chatGpt = true
            else {
                settings.sealedKey = null
                settings.account = AccountType.SUBSCRIPTION
            }
            choose(agent)
        }
        signedIn
    }

    /** Signs the chosen agent out. The other one keeps its account. */
    suspend fun signOut() = withContext(Dispatchers.IO) {
        val was = type.value
        val program = LinuxEnv.program(agent.value)
        if (was == AccountType.CHATGPT) settings.chatGpt = false
        else {
            settings.account = AccountType.NONE
            settings.sealedKey = null
        }
        update()
        val command = when (was) {
            AccountType.CHATGPT -> listOf(program, "logout")
            AccountType.SUBSCRIPTION -> listOf(program, "auth", "logout")
            else -> return@withContext
        }
        try {
            linux.capture(command)
        } catch (_: IOException) {
            // Nothing is signed in as far as this app is concerned.
        }
    }

    /** What the agent needs in its environment for the current account. */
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
