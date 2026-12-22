package dev.phonepilot.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import android.provider.Settings as SystemSettings
import android.speech.RecognizerIntent
import android.widget.Toast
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.phonepilot.core.EntryKind
import dev.phonepilot.core.LogEntry
import dev.phonepilot.core.TaskState
import kotlinx.coroutines.delay

private const val SETUP_COMMAND =
    "curl -fsSL https://raw.githubusercontent.com/brijeshch8482/phone-pilot/main/bridge/setup.sh | bash"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(app: PilotApp, openSettings: () -> Unit) {
    val state by app.session.state.collectAsState()
    val control by app.control.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(2000)
        }
    }
    // The bridge checks in at least every 25 seconds.
    val connected = control == ControlState.ON && now - state.bridgeSeenAt < 40_000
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
            CommandBar(enabled = connected && task == null, running = task != null, onStop = app.session::stop) { app.session.submit(it) }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Status(control, connected)
            if (task != null) {
                Text(
                    stringResource(if (task.steps == 0 || task.state == TaskState.QUEUED) R.string.starting else R.string.working),
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelLarge,
                )
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            }
            when {
                state.log.isNotEmpty() -> History(state.log)
                control == ControlState.ON && !connected -> Setup(app)
                else -> Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
                    Text(stringResource(R.string.empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun Status(control: ControlState, connected: Boolean) {
    val context = LocalContext.current
    var disclosure by rememberSaveable { mutableStateOf(false) }
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusLine(
                    control == ControlState.ON,
                    when (control) {
                        ControlState.ON -> R.string.control_on
                        ControlState.OFF -> R.string.control_off
                        ControlState.ERROR -> R.string.control_error
                    },
                    Modifier.weight(1f),
                )
                if (control == ControlState.OFF) TextButton({ disclosure = true }) { Text(stringResource(R.string.turn_on)) }
            }
            StatusLine(connected, if (connected) R.string.claude_on else R.string.claude_off)
        }
    }
    if (disclosure) {
        AlertDialog(
            onDismissRequest = { disclosure = false },
            title = { Text(stringResource(R.string.disclosure_title)) },
            text = { Text(stringResource(R.string.disclosure), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton({
                    disclosure = false
                    context.startActivity(Intent(SystemSettings.ACTION_ACCESSIBILITY_SETTINGS))
                }) { Text(stringResource(R.string.open_settings)) }
            },
            dismissButton = { TextButton({ disclosure = false }) { Text(stringResource(R.string.cancel)) } },
        )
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
private fun Setup(app: PilotApp) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.titleLarge)
        SetupStep(1, R.string.setup_1, SETUP_COMMAND)
        SetupStep(2, R.string.setup_2, "phone-pilot login")
        SetupStep(3, R.string.setup_3, "phone-pilot pair")
        TextButton({ copy(context, app.settings.token, sensitive = true) }) { Text(stringResource(R.string.copy_code)) }
        SetupStep(4, R.string.setup_4, "phone-pilot")
    }
}

@Composable
private fun SetupStep(number: Int, text: Int, command: String) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("$number. ${stringResource(text)}")
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(command, Modifier.weight(1f).padding(vertical = 12.dp), fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall)
                TextButton({ copy(context, command) }) { Text(stringResource(R.string.copy)) }
            }
        }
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

@Composable
private fun CommandBar(enabled: Boolean, running: Boolean, onStop: () -> Unit, onSend: (String) -> Boolean) {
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
                text, { text = it }, Modifier.weight(1f), enabled = !running, maxLines = 4,
                placeholder = { Text(stringResource(R.string.input_hint)) }, shape = RoundedCornerShape(24.dp),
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
                    }, enabled = !running) { Icon(painterResource(R.drawable.ic_mic), stringResource(R.string.speak)) }
                },
            )
            if (running) {
                FilledIconButton(onStop, Modifier.size(52.dp)) { Icon(painterResource(R.drawable.ic_stop), stringResource(R.string.stop)) }
            } else {
                FilledIconButton({ if (onSend(text)) text = "" }, Modifier.size(52.dp), enabled = enabled && text.isNotBlank()) {
                    Icon(painterResource(R.drawable.ic_send), stringResource(R.string.send))
                }
            }
        }
    }
}

internal fun copy(context: Context, text: String, sensitive: Boolean = false) {
    val clip = ClipData.newPlainText("Phone Pilot", text)
    if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    // Android 13 and later show their own message.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
}
