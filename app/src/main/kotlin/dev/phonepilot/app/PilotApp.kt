package dev.phonepilot.app

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import dev.phonepilot.core.ClaudeLauncher
import dev.phonepilot.core.Session
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

enum class ControlState { OFF, ON, ERROR }

/** Holds what the screens and the accessibility service share. */
class PilotApp : Application() {
    lateinit var settings: Settings
        private set
    lateinit var session: Session
        private set
    lateinit var linux: LinuxEnv
        private set
    lateinit var account: Account
        private set
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val control = MutableStateFlow(ControlState.OFF)

    /** True while voice mode is on. Set by [VoiceService] once it may use the microphone. */
    val voice = MutableStateFlow(false)

    /** Call while the app is on the screen, or Android refuses the microphone. */
    fun startVoice() {
        startForegroundService(Intent(this, VoiceService::class.java))
    }

    /** Ends voice mode and the running task. The floating button also closes the app. */
    fun stopVoice(closeApp: Boolean) {
        if (voice.value) session.stop()
        voice.value = false
        stopService(Intent(this, VoiceService::class.java))
        if (closeApp) getSystemService(ActivityManager::class.java).appTasks.forEach { it.finishAndRemoveTask() }
    }

    /** The open sign-in terminal, or null. Kept here so that visiting the browser can't lose it. */
    val login = MutableStateFlow<LoginTerminal?>(null)

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        session = Session(maxSteps = { settings.maxSteps })
        linux = LinuxEnv(this)
        account = Account(settings, linux)
    }

    fun openLogin() {
        login.value?.close()
        login.value = LoginTerminal(this)
    }

    fun closeLogin() {
        login.value?.close()
        login.value = null
    }

    val launcher = object : ClaudeLauncher {
        override val ready get() = linux.installed.value && account.type.value != AccountType.NONE
        override val workDir get() = File(linux.home, "phone-pilot")
        override val workDirForClaude = "/root/phone-pilot"
        override val model get() = settings.model
        override fun launch(args: List<String>) = linux.claude(args, account.environment())
        override fun kill(process: Process) = linux.kill(process)
    }
}

val Context.pilot get() = applicationContext as PilotApp
