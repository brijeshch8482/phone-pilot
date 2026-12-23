package dev.phonepilot.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(app: PilotApp, openBlocked: () -> Unit, back: () -> Unit) {
    val s = app.settings
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.settings)) },
            navigationIcon = { IconButton(back) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) } },
        )
    }) { padding ->
        Column(
            Modifier.padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            Arrangement.spacedBy(20.dp),
        ) {
            AccountSection(app)
            Toggle(R.string.set_confirm, R.string.set_confirm_info, s.confirmEverything) { s.confirmEverything = it }
            Toggle(R.string.set_shots, R.string.set_shots_info, s.screenshots) { s.screenshots = it }
            Toggle(R.string.set_speak, null, s.speak) { s.speak = it }

            var language by remember { mutableStateOf(s.voiceLanguage) }
            Column {
                Text(stringResource(R.string.voice_language))
                Info(R.string.voice_info)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("hi-IN" to "हिंदी / Hinglish", "en-IN" to "English").forEach { (tag, name) ->
                        FilterChip(language == tag, { language = tag; s.voiceLanguage = tag }, { Text(name) })
                    }
                }
            }

            var steps by remember { mutableIntStateOf(s.maxSteps) }
            Column {
                Text(stringResource(R.string.set_steps, steps))
                Slider(steps.toFloat(), { steps = it.toInt() }, valueRange = 20f..200f, steps = 17, onValueChangeFinished = { s.maxSteps = steps })
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.blocked_title))
                Info(R.string.set_blocked_info)
                OutlinedButton(openBlocked) { Text(stringResource(R.string.blocked_open)) }
            }

            OutlinedButton({ app.session.clearLog() }) { Text(stringResource(R.string.clear_log)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountSection(app: PilotApp) {
    val type by app.account.type.collectAsState()
    val install by app.linux.state.collectAsState()
    var keyDialog by remember { mutableStateOf(false) }
    var model by remember { mutableStateOf(app.settings.model) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.account), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(when (type) {
            AccountType.NONE -> R.string.account_none
            AccountType.SUBSCRIPTION -> R.string.account_subscription
            AccountType.API_KEY -> R.string.account_key
        }))
        when (val s = install) {
            InstallState.Ready -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(app::openLogin) {
                    Text(stringResource(if (type == AccountType.SUBSCRIPTION) R.string.switch_subscription else R.string.signin_subscription))
                }
                OutlinedButton({ keyDialog = true }) { Text(stringResource(R.string.use_key)) }
                if (type != AccountType.NONE) {
                    OutlinedButton({ app.scope.launch { app.account.signOut() } }) { Text(stringResource(R.string.sign_out)) }
                }
                OutlinedButton({ app.linux.install(app.scope) }) { Text(stringResource(R.string.update_claude)) }
            }
            is InstallState.Working -> InstallProgress(s)
            is InstallState.Failed -> {
                Text(s.reason, color = MaterialTheme.colorScheme.error)
                OutlinedButton({ app.linux.install(app.scope) }) { Text(stringResource(R.string.retry)) }
            }
            InstallState.Missing -> Unit
        }
        Text(stringResource(R.string.model))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("", "haiku", "sonnet", "opus").forEach { name ->
                FilterChip(
                    model == name, { model = name; app.settings.model = name },
                    { Text(if (name.isEmpty()) stringResource(R.string.model_default) else name.replaceFirstChar(Char::uppercase)) },
                )
            }
        }
    }
    if (keyDialog) KeyDialog(app) { keyDialog = false }
}

@Composable
private fun Toggle(title: Int, info: Int?, initial: Boolean, save: (Boolean) -> Unit) {
    var on by remember { mutableStateOf(initial) }
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch) { on = it; save(it) },
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title))
            info?.let { Info(it) }
        }
        Switch(on, null)
    }
}

@Composable
private fun Info(text: Int) =
    Text(stringResource(text), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
