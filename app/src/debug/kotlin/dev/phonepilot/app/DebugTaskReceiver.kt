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
            "install" -> app.linux.install(app.scope)
            "key" -> app.account.useKey(value)
            "exec" -> Thread {
                val f = java.io.File(app.filesDir, "exec.txt").apply { delete() }
                val script = String(android.util.Base64.decode(value, 0))
                val pr = ProcessBuilder("/system/bin/sh", "-c", script).directory(app.filesDir).redirectErrorStream(true).start()
                val out = pr.inputStream.bufferedReader().readText()
                val code = pr.waitFor()
                java.io.File(app.filesDir, "exec.tmp").apply { writeText("code $code\n$out") }.renameTo(f)
            }.start()
            "login" -> app.openLogin()
            "close-login" -> app.closeLogin()
        }
        resultData = JSONObject()
            .put("install", app.linux.state.value.toString())
            .put("account", app.account.type.value.name)
            .put("login", app.login.value?.state?.value?.name)
            .put("link", app.login.value?.link?.value)
            .put("task", app.session.state.value.task?.state?.name)
            .put("last", app.session.state.value.log.lastOrNull()?.text)
            .toString()
    }
}
