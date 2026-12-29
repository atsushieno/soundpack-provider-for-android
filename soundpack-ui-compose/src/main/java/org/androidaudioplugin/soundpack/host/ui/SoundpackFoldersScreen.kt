package org.androidaudioplugin.soundpack.host.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.androidaudioplugin.soundpack.SoundpackKind
import org.androidaudioplugin.soundpack.host.FolderRegistry

@Composable
fun SoundpackFoldersScreen(
    registry: FolderRegistry,
    modifier: Modifier = Modifier,
    initialKind: SoundpackKind? = null,
    onDone: (() -> Unit)? = null,
) {
    var error by remember { mutableStateOf<String?>(null) }
    val launch = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        error = it.data?.getStringExtra(FolderRegistry.EXTRA_ERROR)
    }
    Column(modifier) {
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        FolderPanel(registry, initialKind, onDone) { launch.launch(it) }
    }
}

/** All foreground operations are delegated so the panel also works in a view host. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FolderPanel(registry: FolderRegistry, initial: SoundpackKind? = null,
                         done: (() -> Unit)? = null, foreground: (Intent) -> Unit) {
    val context = LocalContext.current
    val owner = remember { context.applicationInfo.loadLabel(context.packageManager) }
    var types by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var folders by remember { mutableStateOf(emptyList<FolderRegistry.Folder>()) }
    var selected by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun work(block: () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try { withContext(Dispatchers.IO) { block() } }
            catch (e: Exception) { error = e.message }
            finally { busy = false; revision++ }
        }
    }
    DisposableEffect(registry) {
        val subscription = registry.observe { revision++ }
        onDispose { subscription.close() }
    }
    LaunchedEffect(revision) {
        folders = withContext(Dispatchers.IO) { registry.folders() }
        if (!selected.isNullOrEmpty() && folders.none { it.id == selected }) selected = null
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row {
            Text(owner.toString(), Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
            done?.let { TextButton(onClick = it) { Text("Done") } }
        }
        Text(if (registry.shared) "Shared with all soundpack apps" else "Private to this app",
            style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (types || selected != null) TextButton(onClick = { if (types) types = false else selected = null }) {
                Text(if (types) "Back" else "Folders")
            }
            if (!types) {
                Button(onClick = { selected = "" }) { Text("Add folder") }
                OutlinedButton(onClick = { types = true }) { Text("Manage types") }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (types) {
            TypesScreen(registry)
            return@Column
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            val expanded = maxWidth >= 680.dp
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (expanded || selected == null) LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (folders.isEmpty()) item { Text("Add a folder to start a collection.") }
                    items(folders, key = { it.id }) { folder ->
                        Card(onClick = { selected = folder.id }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp)) {
                                Text(folder.displayName, style = MaterialTheme.typography.titleMedium)
                                Text(folder.kinds.joinToString { it.label } + if (folder.imported) " · Imported" else " · In place")
                                Text(registry.progress(folder.id) ?: when {
                                    !folder.available -> "Unavailable"
                                    folder.importError != null -> "Copy incomplete"
                                    folder.scanError != null -> "Offline copy"
                                    folder.fileCount == 1 -> "1 file"
                                    else -> "${folder.fileCount} files"
                                }, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                if (selected != null) key(selected) {
                    val folder = folders.firstOrNull { it.id == selected }
                    val choices = registry.servedKinds()
                    var kinds by remember { mutableStateOf(folder?.kinds ?: setOfNotNull(initial ?: choices.firstOrNull())) }
                    var copy by remember { mutableStateOf(folder?.imported == true) }
                    var unlink by remember { mutableStateOf(false) }
                    Column(Modifier.weight(1.3f).verticalScroll(rememberScrollState()).padding(bottom = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(folder?.displayName ?: "New folder", style = MaterialTheme.typography.titleLarge)
                        if (folder?.scanError != null) {
                            Text("The original folder is unavailable. Reconnect storage and retry, or select the same folder to restore access.",
                                color = MaterialTheme.colorScheme.error)
                            if (folder.imported) Text("Completed copies are still available offline.")
                            OutlinedButton(onClick = { foreground(registry.restoreAccessIntent(folder)) }) {
                                Text("Restore access")
                            }
                        }
                        folder?.importError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        Text("Resource types", style = MaterialTheme.typography.titleMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            choices.forEach { k ->
                                FilterChip(k in kinds, { kinds = if (k in kinds) kinds - k else kinds + k }, { Text(k.label) })
                            }
                        }
                        choices.filter { it in kinds }.forEach {
                            val rule = registry.types.definition(it)
                            val formats = (rule.patterns + rule.mimeTypes).joinToString()
                            Text(if (rule.usage.isEmpty()) formats else "$formats → ${rule.usage.joinToString()}")
                        }
                        val whole = kinds.any { it.readScope == SoundpackKind.ReadScope.WHOLE_TREE }
                        Text(if (whole) "All non-hidden files in this tree will be readable, including dependencies."
                            else "Only matching files will be readable.", color = MaterialTheme.colorScheme.primary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(!copy, { copy = false }, { Text("Use in place") })
                            FilterChip(copy, { copy = true }, { Text("Import a copy") })
                        }
                        Text(if (copy) "Uses device storage. Completed copies work offline."
                            else "Requires the original folder. Switching removes the imported copy.")
                        val enabled = !busy && kinds.isNotEmpty() && choices.containsAll(kinds)
                        if (folder == null) {
                            Button(enabled = enabled, onClick = {
                                foreground(registry.pickFolderIntent(kinds, copy).putExtra("background", true))
                            }) { Text("Choose folder and link") }
                        } else {
                            Button(enabled = enabled, onClick = { work {
                                registry.applyRules(folder.id, kinds)
                                if (folder.imported != copy) registry.setImported(folder.id, copy)
                            } }) { Text("Apply current rules and storage") }
                            FlowRow {
                                TextButton(enabled = !busy, onClick = { registry.rescanInBackground(folder.id) }) {
                                    Text(if (folder.scanError != null || folder.importError != null) "Retry" else "Rescan")
                                }
                                val share = remember(folder) { registry.shareWithHubIntent(folder.id) }
                                if (share != null) TextButton(onClick = { foreground(share) }) { Text("Share with a hub") }
                                TextButton(onClick = { unlink = true }) { Text("Unlink") }
                            }
                            if (unlink) {
                                Text("Unlink this folder and delete its imported copy? Original files stay in place.")
                                Row {
                                    Button(enabled = !busy, onClick = { work { registry.remove(folder.id) } }) { Text("Confirm unlink") }
                                    TextButton(onClick = { unlink = false }) { Text("Cancel") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

open class SoundpackFoldersActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val registry = FolderRegistry.get(this)
        val kind = intent.getStringArrayExtra(FolderRegistry.EXTRA_KINDS)?.firstNotNullOfOrNull { registry.kind(it) }
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
                    SoundpackFoldersScreen(registry, initialKind = kind, onDone = { finish() })
                }
            }
        }
    }
}

class ManagementActivity : SoundpackFoldersActivity()
