package dev.phonepilot.app

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import dev.phonepilot.core.Policy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class InstalledApp(val name: String, val packageName: String, val icon: Drawable, val always: Boolean)

private fun installedApps(context: Context): List<InstalledApp> {
    val pm = context.packageManager
    val policy = Policy(context.packageName)
    return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .filter { it.activityInfo.packageName != context.packageName }
        .map {
            val name = it.loadLabel(pm).toString()
            val pkg = it.activityInfo.packageName
            InstalledApp(name, pkg, it.loadIcon(pm), policy.isAlwaysBlocked(pkg, name))
        }
        .distinctBy { it.packageName }
        .sortedBy { it.name.lowercase() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlockedAppsScreen(app: PilotApp, back: () -> Unit) {
    val context = LocalContext.current
    val apps by produceState(emptyList<InstalledApp>()) { value = withContext(Dispatchers.IO) { installedApps(context) } }
    var chosen by remember { mutableStateOf(app.settings.blocked) }
    val (always, other) = apps.partition { it.always }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.blocked_title)) },
            navigationIcon = { IconButton(back) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) } },
        )
    }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item { Heading(R.string.blocked_always, R.string.blocked_always_info) }
            items(always, { it.packageName }) {
                AppRow(it) {
                    Text(stringResource(R.string.blocked_label), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge)
                }
            }
            item { Heading(R.string.blocked_other, R.string.blocked_other_info) }
            items(other, { it.packageName }) { a ->
                val on = a.packageName.lowercase() in chosen
                AppRow(a, Modifier.toggleable(on, role = Role.Switch) {
                    app.settings.setBlocked(a.packageName, it)
                    chosen = app.settings.blocked
                }) { Switch(on, null) }
            }
        }
    }
}

@Composable
private fun Heading(title: Int, info: Int) {
    Column(Modifier.padding(top = 12.dp, bottom = 8.dp), Arrangement.spacedBy(4.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(info), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun AppRow(app: InstalledApp, modifier: Modifier = Modifier, end: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        val icon = remember(app.packageName) { app.icon.toBitmap(96, 96).asImageBitmap() }
        Image(icon, null, Modifier.size(36.dp))
        Text(app.name, Modifier.weight(1f))
        end()
    }
}
