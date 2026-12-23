package dev.phonepilot.app

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import dev.phonepilot.core.Agent
import dev.phonepilot.core.AgentLauncher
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

    fun openLogin(agent: Agent = account.agent.value) {
        login.value?.close()
        login.value = LoginTerminal(this, agent)
    }

    fun closeLogin() {
        login.value?.close()
        login.value = null
    }

    /** Makes [agent] do the tasks, and starts what is still missing: the download or the sign-in. */
    fun choose(agent: Agent) {
        account.choose(agent)
        if (agent !in linux.installed.value) linux.install(scope, agent)
        else if (account.type.value == AccountType.NONE) openLogin(agent)
    }

    val launcher = object : AgentLauncher {
        override val agent get() = account.agent.value
        override val ready get() = agent in linux.installed.value && account.type.value != AccountType.NONE
        // Codex keeps its sign-in and settings in one folder.
        override val workDir get() = File(linux.home, if (agent == Agent.CODEX) LinuxEnv.CODEX_HOME else "phone-pilot")
        override val workDirForAgent get() = "/root/" + workDir.name
        override val model get() = if (agent == Agent.CODEX) settings.gptModel else settings.model.let { if (it == Settings.FAST) "sonnet" else it }
        override val effort get() = if (agent == Agent.CODEX || settings.model == Settings.FAST) "low" else ""
        override val identity get() = "$agent ${settings.model} ${settings.gptModel} ${account.type.value} ${account.changes}"
        override fun launch(agent: Agent, args: List<String>, environment: Map<String, String>) =
            linux.start(listOf(LinuxEnv.program(agent)) + args, account.environment() + environment)
        override fun kill(process: Process) = linux.kill(process)
    }
}

val Context.pilot get() = applicationContext as PilotApp
