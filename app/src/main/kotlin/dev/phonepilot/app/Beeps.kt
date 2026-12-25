package dev.phonepilot.app

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import androidx.core.content.edit

/**
 * Keeps the speech service's start and stop sounds quiet, by muting media sound for a moment around them.
 * Without this, listening all the time would beep every few seconds. Main thread only.
 */
class Beeps(context: Context, private val main: Handler) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val prefs = context.getSharedPreferences("beeps", Context.MODE_PRIVATE)
    private var round = 0

    /** Whether the sound is off because of this class. Kept on disk, in case the app is killed meanwhile. */
    private var muted
        get() = prefs.getBoolean("muted", false)
        set(v) = prefs.edit(commit = true) { putBoolean("muted", v) }

    init {
        restore()
    }

    /** Mutes for at most [ms]. A later call counts instead of an earlier one. */
    fun mute(ms: Long) {
        val mine = ++round
        if (!muted) {
            if (audio.isStreamMute(AudioManager.STREAM_MUSIC)) return // By the user.
            muted = true
            adjust(AudioManager.ADJUST_MUTE)
        }
        main.postDelayed({ if (mine == round) restore() }, ms)
    }

    fun restore() {
        round++
        if (!muted) return
        adjust(AudioManager.ADJUST_UNMUTE)
        muted = false
    }

    private fun adjust(how: Int) {
        try {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, how, 0)
        } catch (_: SecurityException) {
            // Not allowed in some Do Not Disturb modes. Then it beeps.
        }
    }
}
