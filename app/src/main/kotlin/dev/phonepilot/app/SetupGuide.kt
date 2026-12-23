package dev.phonepilot.app

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as SystemSettings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Shows what is left to set up. Finished steps shrink to one line. Steps 2 and 3 open after step 1. */
@Composable
fun SetupGuide(app: PilotApp) {
    val context = LocalContext.current
    val control by app.control.collectAsState()
    val installed by app.linux.installed.collectAsState()
    val install by app.linux.state.collectAsState()
    val account by app.account.type.collectAsState()
    var battery by remember { mutableStateOf(runsInBackground(context)) }
    LaunchedEffect(Unit) {
        // Android does not announce this change.
        while (true) {
            battery = runsInBackground(context)
            delay(1000)
        }
    }
    val controlOn = control == ControlState.ON
    val agent by app.account.agent.collectAsState()
    val ready = agent in installed && account != AccountType.NONE

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.guide_title), style = MaterialTheme.typography.titleLarge)
        Step(1, R.string.guide_control, controlOn, open = true) {
            if (control == ControlState.ERROR) Text(stringResource(R.string.control_error), color = MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.guide_control_do))
            Small(R.string.guide_privacy)
            Button({ openAccessibility(context) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.guide_control_button)) }
            HorizontalDivider()
            Text(stringResource(R.string.guide_restricted))
            OutlinedButton({ openAppInfo(context) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.guide_restricted_button)) }
        }
        Step(2, R.string.guide_battery, battery, open = controlOn) {
            Text(stringResource(R.string.guide_battery_do))
            Button({ askBackground(context) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.guide_battery_button)) }
        }
        // Does not wait for step 2, which some phones refuse, and never hides a running download.
        Step(3, R.string.guide_claude, ready, open = controlOn || install !is InstallState.Missing) { AgentSetup(app) }
    }
}

@Composable
private fun Step(number: Int, title: Int, done: Boolean, open: Boolean, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(16.dp), colors.surfaceContainer) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(28.dp).background(if (open) colors.primary else colors.primaryContainer, CircleShape), Alignment.Center) {
                    Text("$number", color = if (open) colors.onPrimary else colors.onPrimaryContainer, style = MaterialTheme.typography.labelLarge)
                }
                Text(stringResource(title), Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.titleMedium)
                if (done) Text(stringResource(R.string.guide_done), color = colors.primary, style = MaterialTheme.typography.labelLarge)
            }
            if (open && !done) content()
        }
    }
}

@Composable
private fun Small(text: Int) =
    Text(stringResource(text), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)

private fun runsInBackground(context: Context) =
    context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

private fun openAccessibility(context: Context) {
    // The extras make many phones scroll to Phone Pilot and highlight it; others ignore them.
    val name = ComponentName(context, PilotService::class.java).flattenToString()
    val key = ":settings:fragment_args_key"
    context.startActivity(
        Intent(SystemSettings.ACTION_ACCESSIBILITY_SETTINGS)
            .putExtra(key, name)
            .putExtra(":settings:show_fragment_args", Bundle().apply { putString(key, name) }),
    )
}

private fun openAppInfo(context: Context) =
    context.startActivity(Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))

@SuppressLint("BatteryLife") // Tasks run while other apps are in front, and this app is not on the Play Store.
private fun askBackground(context: Context) = try {
    context.startActivity(Intent(SystemSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
} catch (_: ActivityNotFoundException) {
    openAppInfo(context)
}
