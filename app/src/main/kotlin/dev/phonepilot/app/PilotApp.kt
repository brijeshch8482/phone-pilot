package dev.phonepilot.app

import android.app.Application
import android.content.Context
import dev.phonepilot.core.Session
import kotlinx.coroutines.flow.MutableStateFlow

enum class ControlState { OFF, ON, ERROR }

/** Holds what the screen and the accessibility service share. */
class PilotApp : Application() {
    lateinit var settings: Settings
        private set
    lateinit var session: Session
        private set
    val control = MutableStateFlow(ControlState.OFF)

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        session = Session(maxSteps = { settings.maxSteps })
    }
}

val Context.pilot get() = applicationContext as PilotApp
