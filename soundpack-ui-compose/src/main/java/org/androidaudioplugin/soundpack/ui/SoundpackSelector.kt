package org.androidaudioplugin.soundpack.ui

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.androidaudioplugin.soundpack.EntryQuery
import org.androidaudioplugin.soundpack.PackPath
import org.androidaudioplugin.soundpack.SoundpackIdentity
import org.androidaudioplugin.soundpack.SoundpackKind
import org.androidaudioplugin.soundpack.client.SoundpackBrowser
import org.androidaudioplugin.soundpack.host.FolderRegistry
import org.androidaudioplugin.soundpack.host.ui.FolderPanel

/**
 * Collapsible resource browser for an app or a service-hosted view. [onLoad] runs on
 * Dispatchers.IO. Return true to commit the selection, or false to keep the previous one.
 * [content] can supply e.g. instrument controls. It is detached during a load or folder edit.
 * Without it the sounds are always listed; with it, they are listed on demand above it.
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
            SelectorFolders(query, launchFolderIntent) { folders = false }
        }
    } else Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val loading = state.loading
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val title = if (loading != null) "Loading ${loading.entry.label}…"
                else "$label: ${state.selected?.entry?.label ?: placeholder}"
            if (content == null) Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            else OutlinedButton(
                onClick = { state.expanded = !state.expanded },
                enabled = loading == null,
                modifier = Modifier.weight(1f).semantics {
                    stateDescription = if (state.expanded) "Expanded" else "Collapsed"
                },
            ) {
                Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Expand, null, Modifier.rotate(if (state.expanded) 180f else 0f))
            }
            if (manageFolders) FilledTonalButton(enabled = loading == null, onClick = { folders = true }) {
                Icon(Icons.Folder, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Folders")
            }
        }
        if (loading != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if ((content == null || state.expanded) && loading == null) {
            SoundpackPicker(
                browser, query, state.selected?.identity,
                onSelect = { item -> scope.launch { state.load(item, onLoad) } },
                modifier = Modifier.fillMaxWidth().then(
                    if (content == null) Modifier.weight(1f) else Modifier.heightIn(max = 240.dp)
                ),
                usageFilter = emptySet(), onAvailableTagsChanged = null,
                empty = if (manageFolders) ({
                    Text("Add a folder that contains your sounds, or install a sound pack.")
                    Button(onClick = { folders = true }) { Text("Add a folder") }
                }) else null,
            )
        }
        if (content != null && loading == null) {
            HorizontalDivider()
            Box(Modifier.weight(1f)) { content() }
        }
    }
}

/** What a folder added for [query] contains, so that the user need not choose it: the queried type,
 * or else the one with the most queried extensions, and the first of those. */
internal fun folderKind(kinds: List<SoundpackKind>, query: EntryQuery): SoundpackKind? =
    if (query.type != null) kinds.firstOrNull { it.id == query.type }
    else {
        val queried = query.extensions.map { it.removePrefix(".").lowercase() }.toSet()
        kinds.map { kind -> kind to kind.filePatterns.map { PackPath.extension("x$it") }.toSet().count { it in queried } }
            .filter { it.second > 0 }.maxByOrNull { it.second }?.first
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
private fun SelectorFolders(query: EntryQuery, launch: ((Intent) -> Unit)?, done: () -> Unit) {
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
            FolderPanel(owner, folderKind(owner.servedKinds(), query), done) { intent ->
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
