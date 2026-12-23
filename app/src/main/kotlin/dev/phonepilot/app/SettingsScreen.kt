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
import dev.phonepilot.core.Agent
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

            Toggle(R.string.set_name, R.string.set_name_info, s.nameOnly) { s.nameOnly = it }
            Toggle(R.string.set_interrupt, R.string.set_interrupt_info, s.interruptible) { s.interruptible = it }
            Toggle(R.string.set_music, R.string.set_music_info, s.duringMusic) { s.duringMusic = it }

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
    val agent by app.account.agent.collectAsState()
    val installed by app.linux.installed.collectAsState()
    val claude = agent == Agent.CLAUDE
    var model by remember(agent) { mutableStateOf(if (claude) app.settings.model else app.settings.gptModel) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.account), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(when (type) {
            AccountType.NONE -> R.string.account_none
            AccountType.SUBSCRIPTION -> R.string.account_subscription
            AccountType.API_KEY -> R.string.account_key
            AccountType.CHATGPT -> R.string.account_gpt
        }))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Agent.entries.forEach {
                FilterChip(agent == it, { app.choose(it) }, { Text(if (it == Agent.CLAUDE) "Claude" else "ChatGPT") }, enabled = install !is InstallState.Working)
            }
        }
        when (val s = install) {
            is InstallState.Working -> InstallProgress(s)
            is InstallState.Failed -> {
                Text(s.reason, color = MaterialTheme.colorScheme.error)
                OutlinedButton({ app.linux.install(app.scope, agent) }) { Text(stringResource(R.string.retry)) }
            }
            else -> if (agent in installed) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ app.openLogin(agent) }) {
                    Text(stringResource(if (type == AccountType.SUBSCRIPTION || type == AccountType.CHATGPT) R.string.switch_subscription else R.string.signin_subscription))
                }
                if (claude) OutlinedButton({ keyDialog = true }) { Text(stringResource(R.string.use_key)) }
                if (type != AccountType.NONE) {
                    OutlinedButton({ app.scope.launch { app.account.signOut() } }) { Text(stringResource(R.string.sign_out)) }
                }
                if (claude) OutlinedButton({ app.linux.install(app.scope, agent) }) { Text(stringResource(R.string.update_claude)) }
            }
        }
        Text(stringResource(R.string.model))
        val fast = stringResource(R.string.model_fast)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val models = if (claude) listOf(Settings.FAST to fast, "haiku" to "Haiku", "sonnet" to "Sonnet", "opus" to "Opus", "" to stringResource(R.string.model_default))
            else listOf("" to fast, "gpt-6-luna" to "Luna", "gpt-6.2-sol" to "Sol", "gpt-6.3-astra" to "Astra")
            models.forEach { (name, label) ->
                FilterChip(model == name, { model = name; if (claude) app.settings.model = name else app.settings.gptModel = name }, { Text(label) })
            }
        }
        Info(R.string.model_info)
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
