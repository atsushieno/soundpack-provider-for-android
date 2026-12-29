package org.androidaudioplugin.soundpack.ui

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.androidaudioplugin.soundpack.EntryQuery
import org.androidaudioplugin.soundpack.SoundpackIdentity
import org.androidaudioplugin.soundpack.client.SoundpackBrowser
import org.androidaudioplugin.soundpack.host.FolderRegistry
import org.androidaudioplugin.soundpack.host.ui.FolderPanel

/**
 * Collapsible resource browser for an app or a service-hosted view. [onLoad] runs on
 * Dispatchers.IO. Return true to commit the selection, or false to keep the previous one.
 * [content] can supply e.g. instrument controls. It is detached during a load or folder edit.
 *
 * Enable [manageFolders] only in apps declaring a folder provider. The panel uses the
 * calling app's registry. [launchFolderIntent] can delegate user-initiated picker and
 * sharing requests to a foreground host. Otherwise the app starts them directly.
 */
@Composable
fun SoundpackSelector(
    browser: SoundpackBrowser,
    query: EntryQuery,
    onLoad: suspend (SoundpackIdentity) -> Boolean,
    modifier: Modifier = Modifier,
    label: String = query.type?.uppercase() ?: "Sound",
    placeholder: String = "Select sound",
    manageFolders: Boolean = false,
    launchFolderIntent: ((Intent) -> Unit)? = null,
    content: (@Composable () -> Unit)? = null,
) = key(browser, query) {
    val state = remember { SelectorState() }
    val scope = rememberCoroutineScope()
    var folders by remember { mutableStateOf(false) }
    if (folders && manageFolders) {
        Box(modifier) {
            SelectorFolders(query.type, launchFolderIntent) { folders = false }
        }
    } else Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val loading = state.loading
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { state.expanded = !state.expanded },
                enabled = loading == null,
                modifier = Modifier.weight(1f),
            ) {
                val title = when {
                    loading != null -> "Loading ${loading.entry.label}…"
                    state.expanded -> "▼ $label"
                    else -> "▶ $label: ${state.selected?.entry?.label ?: placeholder}"
                }
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (manageFolders) {
                Button(enabled = loading == null, onClick = { folders = true }) { Text("Folders") }
            }
        }
        if (loading != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (state.expanded && loading == null) {
            SoundpackPicker(
                browser, query, state.selected?.identity,
                onSelect = { item -> scope.launch { state.load(item, onLoad) } },
                modifier = Modifier.fillMaxWidth().then(
                    if (content == null) Modifier.weight(1f) else Modifier.heightIn(max = 240.dp)
                ),
            )
        }
        if (content != null && loading == null) {
            HorizontalDivider()
            Box(Modifier.weight(1f)) { content() }
        }
    }
}

internal class SelectorState {
    var expanded by mutableStateOf(false)
    var selected by mutableStateOf<SoundpackBrowser.Item?>(null)
        private set
    var loading by mutableStateOf<SoundpackBrowser.Item?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    suspend fun load(item: SoundpackBrowser.Item, onLoad: suspend (SoundpackIdentity) -> Boolean) {
        if (loading != null) return
        loading = item
        error = null
        try {
            if (withContext(Dispatchers.IO) { onLoad(item.identity) }) {
                selected = item
                expanded = false
            } else {
                error = "Could not load ${item.entry.label}."
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Could not load ${item.entry.label}."
        } finally {
            loading = null
        }
    }
}

@Composable
private fun SelectorFolders(type: String?, launch: ((Intent) -> Unit)?, done: () -> Unit) {
    val context = LocalContext.current
    var registry by remember { mutableStateOf<FolderRegistry?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(context) {
        try {
            registry = withContext(Dispatchers.IO) { FolderRegistry.get(context) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Could not open folders."
        }
    }
    Column {
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val owner = registry
        if (owner == null) {
            if (error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = done) { Text("Done") }
        } else {
            FolderPanel(owner, type?.let(owner::kind), done) { intent ->
                error = null
                try {
                    if (launch != null) launch(intent)
                    else context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                    error = e.message ?: "Open the app directly to manage folder access."
                }
            }
        }
    }
}
