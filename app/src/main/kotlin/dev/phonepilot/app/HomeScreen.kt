package dev.phonepilot.app

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.phonepilot.core.Agent
import dev.phonepilot.core.EntryKind
import dev.phonepilot.core.LogEntry
import dev.phonepilot.core.Task
import dev.phonepilot.core.TaskState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(app: PilotApp, openSettings: () -> Unit) {
    val state by app.session.state.collectAsState()
    val control by app.control.collectAsState()
    val installed by app.linux.installed.collectAsState()
    val account by app.account.type.collectAsState()
    val agent by app.account.agent.collectAsState()
    val ready = agent in installed && account != AccountType.NONE
    val task = state.task?.takeIf { it.active }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconButton(openSettings) { Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.settings)) }
                },
            )
        },
        bottomBar = {
            Column {
                if (control == ControlState.ON && ready) VoiceButton(app)
                CommandBar(enabled = control == ControlState.ON && ready, running = task != null, onStop = app.session::stop) { app.session.enqueue(it) }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (control == ControlState.ON && ready) Status(agent)
            if (task != null) {
                Text(
                    stringResource(if (task.steps == 0 || task.state == TaskState.QUEUED) R.string.starting else R.string.working),
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelLarge,
                )
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            }
            if (state.queue.isNotEmpty()) ToDoList(state.queue, app.session::cancel)
            when {
                !ready || control != ControlState.ON -> SetupGuide(app)
                state.log.isNotEmpty() -> History(state.log)
                else -> Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
                    Text(stringResource(R.string.empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** The tasks that wait for the current one. */
@Composable
private fun ToDoList(tasks: List<Task>, onRemove: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp)) {
        Text(stringResource(R.string.todo), style = MaterialTheme.typography.labelLarge)
        tasks.take(4).forEachIndexed { i, task ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}. ${task.prompt}", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton({ onRemove(task.id) }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.todo_remove, task.prompt)) }
            }
        }
        if (tasks.size > 4) Text(stringResource(R.string.todo_more, tasks.size - 4), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Status(agent: Agent) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
            StatusLine(true, R.string.control_on)
            StatusLine(true, if (agent == Agent.CLAUDE) R.string.claude_on else R.string.gpt_on)
        }
    }
}

@Composable
private fun StatusLine(ok: Boolean, text: Int, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(if (ok) Color(0xFF2E9E5B) else Color(0xFFC77700), CircleShape))
        Text(stringResource(text), Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun History(log: List<LogEntry>) {
    val list = rememberLazyListState()
    LaunchedEffect(log.size) { list.animateScrollToItem(log.lastIndex) }
    LazyColumn(
        Modifier.fillMaxSize(), list, PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { items(log) { Entry(it) } }
}

@Composable
private fun Entry(entry: LogEntry) {
    val colors = MaterialTheme.colorScheme
    if (entry.kind == EntryKind.ACTION) {
        Text(entry.text, Modifier.padding(horizontal = 4.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        return
    }
    val mine = entry.kind == EntryKind.COMMAND
    val error = entry.kind == EntryKind.ERROR
    Box(Modifier.fillMaxWidth(), if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(
            Modifier.widthIn(max = 320.dp), RoundedCornerShape(16.dp),
            when { mine -> colors.primaryContainer; error -> colors.errorContainer; else -> colors.surfaceContainer },
            when { mine -> colors.onPrimaryContainer; error -> colors.onErrorContainer; else -> colors.onSurface },
        ) { SelectionContainer { Text(entry.text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) } }
    }
}

/** Starts voice mode and leaves the app, so that commands work on whatever is behind it. */
@Composable
private fun VoiceButton(app: PilotApp) {
    val on by app.voice.collectAsState()
    val activity = LocalActivity.current
    val context = LocalContext.current
    fun begin() {
        app.startVoice()
        activity?.moveTaskToBack(true)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) begin() else Toast.makeText(context, R.string.voice_no_mic, Toast.LENGTH_LONG).show()
    }
    Button(
        {
            if (on) app.stopVoice(closeApp = false)
            else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin()
            else permission.launch(Manifest.permission.RECORD_AUDIO)
        },
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Icon(painterResource(if (on) R.drawable.ic_close else R.drawable.ic_mic), null)
        Text(stringResource(if (on) R.string.voice_stop else R.string.voice_start), Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun CommandBar(enabled: Boolean, running: Boolean, onStop: () -> Unit, onSend: (String) -> Unit) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val heard = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        // Shown for checking first; speech is often misheard.
        if (result.resultCode == Activity.RESULT_OK && heard != null) text = heard
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(12.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                text, { text = it }, Modifier.weight(1f), maxLines = 4,
                placeholder = { Text(stringResource(if (running) R.string.input_next else R.string.input_hint)) }, shape = RoundedCornerShape(24.dp),
                trailingIcon = {
                    IconButton({
                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                        try {
                            voice.launch(intent)
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, R.string.no_speech, Toast.LENGTH_LONG).show()
                        }
                    }) { Icon(painterResource(R.drawable.ic_mic), stringResource(R.string.speak)) }
                },
            )
            if (running && text.isBlank()) {
                FilledIconButton(onStop, Modifier.size(52.dp)) { Icon(painterResource(R.drawable.ic_stop), stringResource(R.string.stop)) }
            } else {
                FilledIconButton({ onSend(text); text = "" }, Modifier.size(52.dp), enabled = enabled && text.isNotBlank()) {
                    Icon(painterResource(R.drawable.ic_send), stringResource(R.string.send))
                }
            }
        }
    }
}
