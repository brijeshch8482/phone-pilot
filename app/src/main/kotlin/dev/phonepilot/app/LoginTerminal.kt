package dev.phonepilot.app

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import dev.phonepilot.core.Agent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Runs the sign-in of [agent] in a terminal, and closes itself once it worked. */
class LoginTerminal(private val app: PilotApp, val agent: Agent) : TerminalSessionClient {
    enum class State { RUNNING, CHECKING, FAILED }

    val state = MutableStateFlow(State.RUNNING)
    val link = MutableStateFlow<String?>(null)
    var view: TerminalView? = null

    val session: TerminalSession

    init {
        val command = app.linux.command(listOf(LinuxEnv.program(agent)) + if (agent == Agent.CLAUDE) listOf("auth", "login", "--claudeai") else listOf("login")).toTypedArray()
        val env = app.linux.environment().map { "${it.key}=${it.value}" }.toTypedArray()
        session = TerminalSession(command[0], app.filesDir.path, command, env, 500, this)
    }

    fun paste() {
        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip ?: return
        val text = clip.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(app)?.toString()?.trim().orEmpty()
        if (text.isNotEmpty() && '\n' !in text) session.write(text + "\r")
    }

    fun close() {
        view = null
        session.finishIfRunning()
    }

    override fun onTextChanged(changedSession: TerminalSession) {
        view?.onScreenUpdated()
        // Joined, because a long link wraps over several rows.
        val text = changedSession.emulator?.screen?.transcriptText ?: return
        SIGN_IN_LINK.findAll(text).lastOrNull()?.let { link.value = it.value }
    }

    override fun onSessionFinished(finishedSession: TerminalSession) {
        if (app.login.value !== this) return
        state.value = State.CHECKING
        val worked = finishedSession.exitStatus == 0
        app.scope.launch {
            if (worked && app.account.checkSubscription(agent)) {
                if (app.login.value === this@LoginTerminal) app.closeLogin()
                // The browser may still be in front.
                app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else {
                state.value = State.FAILED
            }
        }
    }

    override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Terminal", text.orEmpty()))
    }

    override fun onPasteTextFromClipboard(session: TerminalSession?) = paste()
    override fun onTitleChanged(changedSession: TerminalSession) = Unit
    override fun onBell(session: TerminalSession) = Unit
    override fun onColorsChanged(session: TerminalSession) = Unit
    override fun getTerminalCursorStyle(): Int? = null
    override fun onTerminalCursorStateChange(state: Boolean) = Unit
    override fun setTerminalShellPid(session: TerminalSession, pid: Int) = Unit
    override fun hasLogLevelDebug() = false
    override fun hasLogLevelVerbose() = false
    override fun logError(tag: String?, message: String?) { Log.e(TAG, message.orEmpty()) }
    override fun logWarn(tag: String?, message: String?) { Log.w(TAG, message.orEmpty()) }
    override fun logInfo(tag: String?, message: String?) = Unit
    override fun logDebug(tag: String?, message: String?) = Unit
    override fun logVerbose(tag: String?, message: String?) = Unit
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) { Log.e(TAG, message, e) }
    override fun logStackTrace(tag: String?, e: Exception?) { Log.e(TAG, "Terminal", e) }

    private companion object {
        const val TAG = "LoginTerminal"
        val SIGN_IN_LINK = Regex("https://(?:[a-z.]+\\.)?(?:claude\\.ai|claude\\.com|anthropic\\.com|openai\\.com)/[^\\s\"'<>]*oauth[^\\s\"'<>]*")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginScreen(app: PilotApp, terminal: LoginTerminal) {
    val state by terminal.state.collectAsState()
    val link by terminal.link.collectAsState()
    val context = LocalContext.current
    val claude = terminal.agent == Agent.CLAUDE
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(if (claude) R.string.login_title else R.string.login_title_gpt)) },
            navigationIcon = { IconButton(app::closeLogin) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) } },
        )
    }) { padding ->
        Column(Modifier.padding(padding).imePadding().fillMaxSize().padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
            when (state) {
                LoginTerminal.State.RUNNING -> {
                    Text(stringResource(if (claude) R.string.login_help else R.string.login_help_gpt))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({ link?.let { open(context, it) } }, enabled = link != null) { Text(stringResource(R.string.open_signin)) }
                        if (claude) OutlinedButton(terminal::paste, enabled = link != null) { Text(stringResource(R.string.paste_code)) }
                    }
                }
                LoginTerminal.State.CHECKING -> Text(stringResource(R.string.login_checking))
                LoginTerminal.State.FAILED -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.login_failed), Modifier.weight(1f))
                    Button({ app.openLogin(terminal.agent) }) { Text(stringResource(R.string.retry)) }
                }
            }
            // A new terminal needs a new view.
            androidx.compose.runtime.key(terminal) {
                AndroidView(
                    factory = { terminalView(it, terminal) },
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(bottom = 12.dp),
                )
            }
        }
    }
}

private fun open(context: Context, link: String) = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
} catch (_: ActivityNotFoundException) {
    Toast.makeText(context, R.string.no_browser, Toast.LENGTH_LONG).show()
}

private fun terminalView(context: Context, terminal: LoginTerminal) = TerminalView(context, null).apply {
    setBackgroundColor(Color.BLACK)
    val padding = (8 * resources.displayMetrics.density).toInt()
    setPadding(padding, padding, padding, padding)
    setTerminalViewClient(ViewClient(this))
    setTextSize((13 * resources.displayMetrics.scaledDensity).toInt())
    setTypeface(Typeface.MONOSPACE)
    isFocusable = true
    isFocusableInTouchMode = true
    terminal.view = this
    attachSession(terminal.session)
    requestFocus()
}

private class ViewClient(private val view: TerminalView) : TerminalViewClient {
    override fun onSingleTapUp(e: MotionEvent?) {
        view.requestFocus()
        view.context.getSystemService(InputMethodManager::class.java).showSoftInput(view, 0)
    }

    override fun onScale(scale: Float) = 1f
    override fun shouldBackButtonBeMappedToEscape() = false
    override fun shouldEnforceCharBasedInput() = true
    override fun shouldUseCtrlSpaceWorkaround() = false
    override fun isTerminalViewSelected() = true
    override fun copyModeChanged(copyMode: Boolean) = Unit
    override fun onKeyDown(keyCode: Int, e: KeyEvent?, session: TerminalSession?) = false
    override fun onKeyUp(keyCode: Int, e: KeyEvent?) = false
    override fun onLongPress(event: MotionEvent?) = false
    override fun readControlKey() = false
    override fun readAltKey() = false
    override fun readShiftKey() = false
    override fun readFnKey() = false
    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?) = false
    override fun onEmulatorSet() = Unit
    override fun logError(tag: String?, message: String?) = Unit
    override fun logWarn(tag: String?, message: String?) = Unit
    override fun logInfo(tag: String?, message: String?) = Unit
    override fun logDebug(tag: String?, message: String?) = Unit
    override fun logVerbose(tag: String?, message: String?) = Unit
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) = Unit
    override fun logStackTrace(tag: String?, e: Exception?) = Unit
}
