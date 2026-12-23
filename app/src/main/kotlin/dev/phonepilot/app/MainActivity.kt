package dev.phonepilot.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xFF0F4C5C), onPrimary = Color.White,
    primaryContainer = Color(0xFFD3E8EE), onPrimaryContainer = Color(0xFF06323D),
    background = Color(0xFFF7F9FA), surface = Color(0xFFF7F9FA), surfaceContainer = Color.White,
)
private val Dark = darkColorScheme(
    primary = Color(0xFF8FD0E0), onPrimary = Color(0xFF00363F),
    primaryContainer = Color(0xFF123F4B), onPrimaryContainer = Color(0xFFD3E8EE),
    background = Color(0xFF101416), surface = Color(0xFF101416), surfaceContainer = Color(0xFF1A2023),
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light) {
                var settings by rememberSaveable { mutableStateOf(false) }
                val login by pilot.login.collectAsState()
                var blocked by rememberSaveable { mutableStateOf(false) }
                BackHandler(settings) { settings = false }
                BackHandler(blocked) { blocked = false }
                BackHandler(login != null) { pilot.closeLogin() }
                val terminal = login
                if (terminal != null) LoginScreen(pilot, terminal)
                else if (blocked) BlockedAppsScreen(pilot) { blocked = false }
                else if (settings) SettingsScreen(pilot, { blocked = true }) { settings = false }
                else HomeScreen(pilot) { settings = true }
            }
        }
    }
}
