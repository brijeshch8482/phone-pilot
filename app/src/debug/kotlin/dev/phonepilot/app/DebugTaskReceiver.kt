package dev.phonepilot.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class DebugTaskReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prompt = intent.getStringExtra("prompt")
        if (prompt == null) context.pilot.session.stop() else context.pilot.session.submit(prompt)
    }
}
