package dev.phonepilot.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.phonepilot.core.Agent

/** Asks whether Claude or ChatGPT should do the work, installs it, then asks how to sign in. Keeps the screen on while downloading. */
@Composable
fun AgentSetup(app: PilotApp, modifier: Modifier = Modifier) {
    val install by app.linux.state.collectAsState()
    val installed by app.linux.installed.collectAsState()
    var keyDialog by remember { mutableStateOf(false) }
    val view = LocalView.current
    val working = install is InstallState.Working
    DisposableEffect(working) {
        view.keepScreenOn = working
        onDispose { view.keepScreenOn = false }
    }
    Column(modifier, Arrangement.spacedBy(12.dp)) {
        when (val s = install) {
            is InstallState.Working -> InstallProgress(s)
            else -> {
                Text(stringResource(R.string.choose_info))
                if (s is InstallState.Failed) Text(s.reason, color = MaterialTheme.colorScheme.error)
                Agent.entries.forEach { AgentButton(app, it, it in installed) }
                if (Agent.CLAUDE in installed) OutlinedButton({ keyDialog = true }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.use_key)) }
            }
        }
    }
    if (keyDialog) KeyDialog(app) { keyDialog = false }
}

/** Installs the agent, or signs in if that is done. */
@Composable
private fun AgentButton(app: PilotApp, agent: Agent, installed: Boolean) {
    val claude = agent == Agent.CLAUDE
    Button({ app.choose(agent) }, Modifier.fillMaxWidth()) {
        Text(stringResource(
            if (installed) (if (claude) R.string.signin_claude else R.string.signin_gpt)
            else if (claude) R.string.install_claude else R.string.install_gpt,
        ))
    }
}

@Composable
fun InstallProgress(state: InstallState.Working) {
    val progress = state.progress
    Text(stringResource(state.step) + if (progress != null) " ${(progress * 100).toInt()}%" else "…")
    if (progress != null) LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
    else LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
fun KeyDialog(app: PilotApp, close: () -> Unit) {
    var key by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.use_key)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.key_info))
                OutlinedTextField(
                    key, { key = it }, label = { Text(stringResource(R.string.key_label)) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
        },
        confirmButton = {
            TextButton({ app.account.useKey(key); close() }, enabled = key.isNotBlank()) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
    )
}
