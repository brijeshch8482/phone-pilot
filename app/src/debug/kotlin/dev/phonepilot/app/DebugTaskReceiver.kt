package dev.phonepilot.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONObject

/** Test commands; every call answers with the current state. */
class DebugTaskReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.pilot
        val value = intent.getStringExtra("value").orEmpty()
        when (intent.getStringExtra("do")) {
            // Take the task here, so that the test plays the part of Claude.
            "hold" -> if (app.session.submit(value)) app.session.take(0)
            "submit" -> app.session.submit(value)
            "stop" -> app.session.stop()
            "confirm" -> app.settings.confirmEverything = value == "on"
            "voice" -> if (value == "on") app.startVoice() else app.stopVoice(closeApp = true)
            "install" -> app.linux.install(app.scope)
            "key" -> app.account.useKey(value)
            "login" -> app.openLogin()
            "close-login" -> app.closeLogin()
        }
        resultData = JSONObject()
            .put("install", app.linux.state.value.toString())
            .put("account", app.account.type.value.name)
            .put("login", app.login.value?.state?.value?.name)
            .put("link", app.login.value?.link?.value)
            .put("voice", app.voice.value)
            .put("task", app.session.state.value.task?.state?.name)
            .put("last", app.session.state.value.log.lastOrNull()?.text)
            .toString()
    }
}
