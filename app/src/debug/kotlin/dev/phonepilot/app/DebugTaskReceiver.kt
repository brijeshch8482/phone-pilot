package dev.phonepilot.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.phonepilot.core.Agent
import org.json.JSONObject

/** Test commands; every call answers with the current state. */
class DebugTaskReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.pilot
        val value = intent.getStringExtra("value").orEmpty()
        val agent = if (value == "codex") Agent.CODEX else Agent.CLAUDE
        when (intent.getStringExtra("do")) {
            // Take the task here, so that the test plays the part of Claude.
            "hold" -> if (app.session.submit(value)) app.session.take(0)
            "submit" -> app.session.submit(value)
            "stop" -> app.session.stop()
            "enqueue" -> app.session.enqueue(value)
            // Ends the held task and takes the next one, as the runner would.
            "next" -> { app.session.state.value.task?.let { app.session.event(it.id, "result", "Done, OK") }; app.session.take(0) }
            "confirm" -> app.settings.confirmEverything = value == "on"
            "voice" -> if (value == "on") app.startVoice() else app.stopVoice(closeApp = true)
            "install" -> app.linux.install(app.scope, agent)
            // As if a ChatGPT account were signed in, to see how Codex reports that it is not.
            "fake-chatgpt" -> { app.settings.chatGpt = true; app.account.choose(Agent.CODEX) }
            "key" -> app.account.useKey(value)
            "login" -> app.openLogin(agent)
            "close-login" -> app.closeLogin()
        }
        resultData = JSONObject()
            .put("installed", app.linux.installed.value.joinToString())
            .put("install", app.linux.state.value.toString())
            .put("account", app.account.type.value.name)
            .put("login", app.login.value?.state?.value?.name)
            .put("link", app.login.value?.link?.value)
            .put("voice", app.voice.value)
            .put("task", app.session.state.value.task?.state?.name)
            .put("prompt", app.session.state.value.task?.prompt)
            .put("queue", app.session.state.value.queue.size)
            .put("last", app.session.state.value.log.lastOrNull()?.text)
            .toString()
    }
}
