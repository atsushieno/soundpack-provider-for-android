package org.androidaudioplugin.soundpack.host.ui

import android.content.Intent
import android.provider.DocumentsContract
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.androidaudioplugin.soundpack.EntryQuery
import org.androidaudioplugin.soundpack.FilePatterns
import org.androidaudioplugin.soundpack.PackPath
import org.androidaudioplugin.soundpack.SoundpackContract
import org.androidaudioplugin.soundpack.SoundpackKind
import org.androidaudioplugin.soundpack.client.SoundpackBrowser
import org.androidaudioplugin.soundpack.host.FolderRegistry
import org.androidaudioplugin.soundpack.ui.*

/** A linked folder with what the list shows about it, read off the main thread. */
private class LinkedFolder(
    val folder: FolderRegistry.Folder, val progress: String?, val counts: List<Pair<String, Int>>, val outdated: Boolean,
) {
    val location = folderLocation(folder.treeUri.authority, DocumentsContract.getTreeDocumentId(folder.treeUri))
    val hasContent = counts.any { it.second > 0 }
}

/** A folder of another app, such as the Soundpack Manager, which this app can use as well. */
private class SharedFolder(val id: String, val name: String, val owner: String)

private const val LIST = "list"
private const val ADD = "add"
private const val TYPES = "types"
private const val FOLDER = "folder:"

/** The list of folders is the first page; the others open from it and return to it. Everything
 * scrolls, since a plugin view can be small. All foreground operations are delegated, so the panel
 * also works in a view host, where it must not use dialogs or other windows. */
@Composable
internal fun FolderPanel(
    registry: FolderRegistry,
    initial: SoundpackKind? = null,
    done: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    manageTypes: Boolean = true,
    linked: String? = null,
    launchError: String? = null,
    foreground: (Intent) -> Unit,
) {
    val context = LocalContext.current
    var page by rememberSaveable { mutableStateOf(LIST) }
    var revision by remember { mutableIntStateOf(0) }
    var folders by remember { mutableStateOf<List<LinkedFolder>?>(null) }
    var added by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun work(block: () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try { withContext(Dispatchers.IO) { block() } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
            finally { busy = false; revision++ }
        }
    }
    DisposableEffect(registry) {
        val subscription = registry.observe { revision++ }
        onDispose { subscription.close() }
    }
    LaunchedEffect(linked) { if (linked != null) added = linked }
    LaunchedEffect(registry, revision) {
        val before = folders?.map { it.folder.id }
        try {
            val current = withContext(Dispatchers.IO) {
                registry.folders().map { folder ->
                    LinkedFolder(folder, registry.progress(folder.id),
                        folder.kinds.map { it.label to registry.entryCount(folder.id, it) }, registry.rulesOutdated(folder.id))
                }
            }
            folders = current
            // The system picker returns no result to a hosted panel, so notice the new folder here.
            if (before != null) current.firstOrNull { it.folder.id !in before }?.let { added = it.folder.id }
            if (page.startsWith(FOLDER) && current.none { FOLDER + it.folder.id == page }) page = LIST
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Could not read the folders."
        }
    }
    val shared = if (registry.shared) emptyList() else sharedFolders(context.packageName, initial)

    fun link(kind: SoundpackKind) {
        // Return to the list, where the new folder appears.
        page = LIST
        foreground(registry.pickFolderIntent(setOf(kind)).putExtra("background", true))
    }
    PageBack(page == ADD || page.startsWith(FOLDER)) { page = LIST }

    if (page == TYPES) {
        TypesScreen(registry, modifier, onBack = { page = LIST })
        return
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val wide = maxWidth >= 720.dp
        Row {
            if (wide || page == LIST) FolderList(
                registry, folders, shared, done, added, page.removePrefix(FOLDER).takeIf { wide && page.startsWith(FOLDER) }, busy, error ?: launchError,
                onAdd = { if (initial != null) link(initial) else page = ADD },
                onOpen = { page = FOLDER + it },
                onTypes = { page = TYPES }.takeIf { manageTypes },
                modifier = Modifier.weight(1f),
            )
            if (wide && page != LIST) VerticalDivider()
            val back = { page = LIST }
            if (page == ADD) AddFolder(registry, back, ::link, { page = TYPES }.takeIf { manageTypes }, Modifier.weight(1f))
            val open = folders?.firstOrNull { FOLDER + it.folder.id == page }
            if (open != null) key(open.folder.id) {
                FolderSettings(registry, open, busy, error, back, ::work, foreground, Modifier.weight(1f))
            } else if (page.startsWith(FOLDER)) {
                Box(Modifier.weight(1f).padding(16.dp)) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            }
        }
    }
}

@Composable
private fun sharedFolders(self: String, kind: SoundpackKind?): List<SharedFolder> {
    val context = LocalContext.current
    val browser = remember { SoundpackBrowser(context) }
    val folders by produceState(emptyList<SharedFolder>(), browser, kind) {
        // By extension where possible: another app may not have this type.
        val extensions = kind?.filePatterns.orEmpty().map { PackPath.extension("x$it") }
        val sample = if (extensions.isEmpty() || "" in extensions) EntryQuery(type = kind?.id, limit = 1)
            else EntryQuery(extensions = extensions.toSet(), limit = 1)
        browser.observe { source ->
            if (source.endpoint.packageName == self) emptyList()
            else browser.packs(source).filter { it.pack.source == SoundpackContract.SOURCE_FOLDER }
                // An app for one kind has no use for the others.
                .filter { kind == null || browser.entries(it, sample).isNotEmpty() }
                .map { SharedFolder(it.pack.id, it.pack.label, appLabel(context, source.endpoint.packageName)) }
        }.collect { updates -> value = updates.flatMap { it.value.orEmpty() }.distinctBy { it.id } }
    }
    return folders
}

@Composable
private fun FolderList(
    registry: FolderRegistry, folders: List<LinkedFolder>?, shared: List<SharedFolder>, done: (() -> Unit)?,
    added: String?, selected: String?, busy: Boolean, error: String?,
    onAdd: () -> Unit, onOpen: (String) -> Unit, onTypes: (() -> Unit)?, modifier: Modifier,
) {
    val context = LocalContext.current
    val owner = remember { appLabel(context, context.packageName) }
    val state = rememberLazyListState()
    val known = folders.orEmpty().map { it.folder.id }.toSet()
    val others = shared.filter { it.id !in known }
    val messages = (if (error != null) 1 else 0) + (if (busy) 1 else 0)
    LaunchedEffect(added, added in known) {
        val index = folders.orEmpty().indexOfFirst { it.folder.id == added }
        // After the header, the button and any message.
        if (index >= 0) state.animateScrollToItem(index + 2 + messages)
    }
    LazyColumn(modifier, state, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "header") {
            Column(Modifier.padding(top = 8.dp)) {
                PageHeader("Folders", null) { if (done != null) TextButton(onClick = done) { Text("Done") } }
                Text(if (registry.shared) "All soundpack apps can use these folders." else "Only $owner can use these folders.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item(key = "add") {
            Button(onClick = onAdd, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Add folder")
            }
        }
        if (error != null) item(key = "error") { Text(error, color = MaterialTheme.colorScheme.error) }
        if (busy) item(key = "busy") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        when {
            folders == null -> item(key = "loading") { Text("Loading folders…") }
            folders.isEmpty() -> item(key = "empty") {
                Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Folder, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("No folders yet", style = MaterialTheme.typography.titleMedium)
                    Text("Add a folder that contains your sounds. Your files stay where they are.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            else -> items(folders, key = { it.folder.id }) { item ->
                ListRow(item.folder.displayName, item.location, Icons.Folder, { onOpen(item.folder.id) },
                    highlighted = item.folder.id == (selected ?: added)) { FolderStatus(item) }
            }
        }
        if (others.isNotEmpty()) {
            item(key = "others") { SectionTitle("Shared by other apps") }
            items(others, key = { "other:" + it.id }) { ListRow(it.name, "From ${it.owner}", Icons.Folder, null) }
        }
        if (onTypes != null) item(key = "types") { TextButton(onClick = onTypes) { Text("File types") } }
    }
}

@Composable
private fun FolderStatus(item: LinkedFolder) {
    val folder = item.folder
    val style = MaterialTheme.typography.bodyMedium
    val problem = when {
        item.progress != null -> null
        !folder.available -> "Folder unavailable"
        folder.importError != null -> "Offline copy incomplete"
        folder.scanError != null -> "Original folder unavailable, using the offline copy"
        folder.scannedAt > 0 && !item.hasContent -> contentSummary(item.counts)
        else -> null
    }
    when {
        item.progress != null -> {
            Text(item.progress, style = style)
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        }
        problem != null -> Text(problem, style = style, color = MaterialTheme.colorScheme.error)
        folder.scannedAt == 0L -> Text("Waiting to scan…", style = style)
        else -> Text(contentSummary(item.counts) + if (folder.imported) " · Offline copy" else "", style = style)
    }
    if (item.outdated && item.progress == null) Text("Uses older file type settings", style = MaterialTheme.typography.bodySmall)
}

/** The user says what the folder is for, then picks it. Nothing is guessed from its content. */
@Composable
private fun AddFolder(registry: FolderRegistry, back: () -> Unit, pick: (SoundpackKind) -> Unit,
                      onTypes: (() -> Unit)?, modifier: Modifier) {
    LazyColumn(modifier, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { PageHeader("Add folder", back) }
        item {
            Text("What does the folder contain? Choose one, then pick the folder.", style = MaterialTheme.typography.bodyLarge)
        }
        items(registry.servedKinds(), key = { it.id }) { kind ->
            ListRow(kind.label, patternSummary(registry, kind), Icons.Sound, { pick(kind) }) {
                if (registry.shared) Text(accessSummary(listOf(kind)), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (onTypes != null) item { TextButton(onClick = onTypes) { Text("Something else? Add a file type") } }
    }
}

internal fun patternSummary(registry: FolderRegistry, kind: SoundpackKind): String {
    val rule = registry.types.definition(kind)
    return FilePatterns.format(rule.patterns.map { if (it == FilePatterns.NO_EXTENSION) "files without extension" else it } + rule.mimeTypes)
}

private fun accessSummary(kinds: Collection<SoundpackKind>) =
    if (kinds.any { it.readScope == SoundpackKind.ReadScope.WHOLE_TREE }) "Apps can read every file in the folder, except hidden ones."
    else "Apps can read only the matching files."

@Composable
private fun FolderSettings(
    registry: FolderRegistry, item: LinkedFolder, busy: Boolean, error: String?, back: () -> Unit,
    work: (() -> Unit) -> Unit, foreground: (Intent) -> Unit, modifier: Modifier,
) {
    val context = LocalContext.current
    val folder = item.folder
    val choices = registry.servedKinds()
    // Unsaved choices. Saving, or a change from elsewhere, starts again from the folder.
    var kinds by remember(folder.kinds) { mutableStateOf(folder.kinds) }
    var copy by remember(folder.imported) { mutableStateOf(folder.imported) }
    var removing by remember { mutableStateOf(false) }
    val share by produceState<Intent?>(null, folder.id, folder.kinds) {
        value = withContext(Dispatchers.IO) { registry.shareWithHubIntent(folder.id) }
    }
    val idle = !busy && item.progress == null
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PageHeader(folder.displayName, back)
        item.location?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = muted) }
        FolderStatus(item)
        if (item.progress == null && folder.scannedAt > 0)
            Text("%,d files · %s".format(folder.fileCount, Formatter.formatShortFileSize(context, folder.totalBytes)),
                style = MaterialTheme.typography.bodyMedium, color = muted)
        if (busy && item.progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        (error ?: folder.importError)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (folder.scanError != null) {
            Text("Reconnect the storage and scan again, or select the same folder again to restore access.",
                style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { foreground(registry.restoreAccessIntent(folder)) }) { Text("Restore access") }
        }
        if (item.outdated) {
            Text("The file type was edited after this folder was added.", style = MaterialTheme.typography.bodyMedium)
            FilledTonalButton(enabled = idle, onClick = { work { registry.applyRules(folder.id, folder.kinds) } }) {
                Text("Use the new settings")
            }
        }

        SectionTitle("Contains")
        WrapRow {
            choices.forEach { k ->
                FilterChip(k in kinds, { kinds = if (k in kinds) kinds - k else kinds + k }, { Text(k.label) })
            }
        }
        Text(when {
            kinds.isEmpty() -> "Choose at least one."
            registry.shared -> accessSummary(kinds)
            else -> choices.filter { it in kinds }.joinToString { patternSummary(registry, it) }
        }, style = MaterialTheme.typography.bodyMedium, color = muted)

        SectionTitle("Storage")
        Row(Modifier.fillMaxWidth().toggleable(copy, role = Role.Switch) { copy = it }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Keep an offline copy", style = MaterialTheme.typography.bodyLarge)
                Text(when {
                    copy -> "Loads faster and works without the original folder. Takes up storage."
                    folder.imported -> "The copy will be deleted. The original folder stays."
                    else -> "Off: files are read from the original folder."
                }, style = MaterialTheme.typography.bodyMedium, color = muted)
            }
            Switch(checked = copy, onCheckedChange = null)
        }
        if (kinds != folder.kinds || copy != folder.imported) WrapRow {
            Button(enabled = idle && kinds.isNotEmpty() && choices.containsAll(kinds), onClick = {
                val newKinds = kinds
                val newCopy = copy
                work {
                    if (newKinds != folder.kinds) registry.setKinds(folder.id, newKinds)
                    if (newCopy != folder.imported) registry.setImported(folder.id, newCopy)
                }
            }) { Text("Save changes") }
            TextButton(onClick = { kinds = folder.kinds; copy = folder.imported }) { Text("Cancel") }
        }

        HorizontalDivider()
        WrapRow {
            OutlinedButton(enabled = idle, onClick = { registry.rescanInBackground(folder.id) }) { Text("Scan again") }
            share?.let { intent -> OutlinedButton(onClick = { foreground(intent) }) { Text(intent.component?.let { "Share with " + appLabel(context, it.packageName) } ?: "Share with other apps") } }
            if (!removing) OutlinedButton(enabled = idle, onClick = { removing = true },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Remove folder") }
        }
        if (removing) {
            Text("Remove ${folder.displayName} from the list?" + (if (folder.imported) " Its offline copy will be deleted." else "") +
                " The original files stay where they are.")
            WrapRow {
                Button(enabled = idle, onClick = { work { registry.remove(folder.id) } },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError)) { Text("Remove") }
                TextButton(onClick = { removing = false }) { Text("Keep") }
            }
        }
    }
}
