package org.androidaudioplugin.soundpack.manager

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.androidaudioplugin.soundpack.EntryQuery
import org.androidaudioplugin.soundpack.SoundpackIdentity
import org.androidaudioplugin.soundpack.client.SoundpackBrowser
import org.androidaudioplugin.soundpack.host.FolderRegistry
import org.androidaudioplugin.soundpack.host.UriMapping
import org.androidaudioplugin.soundpack.manager.LocalUris.Change
import org.androidaudioplugin.soundpack.manager.LocalUris.Target
import org.androidaudioplugin.soundpack.ui.SoundpackPicker

private class Editing(val target: Target, val mapping: UriMapping?)

/** The user's own URIs for files, by pack ID, and their export and import. */
@Composable
internal fun UrisScreen(registry: FolderRegistry) {
    val context = LocalContext.current
    val uris = remember { LocalUris(context, registry) }
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    DisposableEffect(registry) {
        val observer = registry.observe { refresh++ }
        onDispose { observer.close() }
    }
    val rows by produceState<List<LocalUris.Row>?>(null, refresh) {
        delay(100) // A scan reports many changes.
        value = withContext(Dispatchers.IO) {
            runCatching { uris.rows() }.getOrElse { e ->
                registry.uriMappings().map { LocalUris.Row(it, null, "Cannot check the file: ${e.message}") }
            }
        }
    }
    var busy by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var failed by rememberSaveable { mutableStateOf(false) }
    fun work(block: () -> String?) {
        busy = true
        message = null
        scope.launch {
            try {
                message = withContext(Dispatchers.IO) { block() }
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: e.javaClass.simpleName
                failed = true
            } finally { busy = false }
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { file ->
        if (file != null) work {
            val text = uris.export()
            requireNotNull(context.contentResolver.openOutputStream(file, "wt")) { "Cannot write the file." }
                .use { it.write(text.toByteArray()) }
            "Exported ${LocalUris.count(registry.uriMappings().size)}."
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file != null) work {
            val bytes = requireNotNull(context.contentResolver.openInputStream(file)) { "Cannot read the file." }
                .use { it.readNBytesCompat(MAX_IMPORT_BYTES + 1) }
            require(bytes.size <= MAX_IMPORT_BYTES) { "This file is too large to be a list of URIs." }
            uris.import(bytes.decodeToString())
        }
    }

    var openPack by rememberSaveable { mutableStateOf<String?>(null) }
    /** Choosing a file: for a new URI, or for [moving]. */
    var choosing by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf<UriMapping?>(null) }
    var editing by remember { mutableStateOf<Editing?>(null) }

    editing?.let { edit ->
        UriDialog(uris, edit.target, edit.mapping, close = { editing = null }, chooseFile = edit.mapping?.let { mapping ->
            { editing = null; moving = mapping; choosing = true }
        })
    }
    if (choosing) {
        FileChooser(uris, moving, close = { choosing = false; moving = null }) { target ->
            val mapping = moving
            choosing = false
            moving = null
            editing = Editing(target, mapping)
        }
        return
    }

    val groups = remember(rows) { rows.orEmpty().groupBy { it.mapping.uri.packId } }
    val page = openPack?.takeIf { it in groups }
    BackHandler(page != null) { openPack = null }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (page == null) {
            item {
                ScreenTitle("URIs", "Give files a URI that does not depend on where they are on this device, " +
                    "so that projects find them on other devices too.")
            }
            item {
                Button(enabled = !busy, onClick = { choosing = true }, modifier = Modifier.fillMaxWidth()) { Text("Add URI") }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // File managers do not agree on the type of .json files.
                    OutlinedButton(enabled = !busy, onClick = { import.launch(arrayOf("*/*")) }) { Text("Import") }
                    OutlinedButton(enabled = !busy && groups.isNotEmpty(), onClick = { export.launch("soundpack-uris.json") }) { Text("Export") }
                }
            }
        } else item {
            TextButton(onClick = { openPack = null }) { Text("All URIs") }
            ScreenTitle(page, LocalUris.count(groups.getValue(page).size))
        }
        item {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            message?.let { Text(it, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }
            if (rows.orEmpty().any { it.problem != null }) TextButton(enabled = !busy, onClick = {
                work { uris.findMissing().let { if (it == 0) "No missing files found. Add their folder, or choose the file of a URI yourself." else "Found $it." } }
            }) { Text("Find missing files") }
        }
        if (page == null) {
            if (rows != null && groups.isEmpty()) item { Text("No URIs yet", style = MaterialTheme.typography.bodyLarge) }
            items(groups.entries.toList(), key = { it.key }) { (id, mappings) ->
                val problems = mappings.count { it.problem != null }
                UriRow(id, LocalUris.count(mappings.size), if (problems > 0) "$problems not working" else null) { openPack = id }
            }
        } else {
            val mappings = groups.getValue(page)
            items(mappings, key = { it.mapping.uri.entryPath }) { (mapping, folder, problem) ->
                UriRow(mapping.uri.entryPath, listOfNotNull(folder, mapping.path).joinToString(" · "), problem) { editing = Editing(Target(mapping.sourceId, mapping.path, mapping.uri.kind), mapping) }
            }
            item {
                RemoveUris("Remove all", "Remove these ${LocalUris.count(mappings.size)}?", !busy) {
                    openPack = null
                    work { uris.remove(mappings.map { it.mapping }); null }
                }
            }
        }
    }
}

private const val MAX_IMPORT_BYTES = 32 * 1024 * 1024

/** InputStream.readNBytes needs API 33. */
private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (output.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - output.size()))
        if (count < 0) break
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

@Composable
private fun UriRow(title: String, details: String, problem: String?, onClick: () -> Unit) =
    Surface(onClick, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }

@Composable
private fun RemoveUris(label: String, question: String, enabled: Boolean, remove: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    Column {
        if (asking) Text("$question Projects that use them will not find these sounds. The files stay.")
        Row {
            TextButton(enabled = enabled, onClick = { if (asking) remove() else asking = true }) {
                Text(if (asking) "Remove" else label, color = MaterialTheme.colorScheme.error)
            }
            if (asking) TextButton(onClick = { asking = false }) { Text("Keep") }
        }
    }
}

@Composable
private fun FileChooser(uris: LocalUris, moving: UriMapping?, close: () -> Unit, choose: (Target) -> Unit) {
    val context = LocalContext.current
    val browser = remember { SoundpackBrowser(context) }
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            TextButton(onClick = close) { Text("Cancel") }
            ScreenTitle("Choose a file", moving?.let { "For ${it.uri.format()}" } ?: "It must be in one of your folders, or in Files.")
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
        SoundpackPicker(browser, EntryQuery(), null, onSelect = { item ->
            scope.launch {
                val uri = item.identity
                val target = withContext(Dispatchers.IO) { if (uris.owns(uri)) uris.target(uri) else null }
                when {
                    target == null -> error = "${item.entry.label} belongs to another app, which already gives it a URI."
                    moving == null && target.second != null -> error = "${item.entry.label} already has the URI ${target.second!!.uri.format()}"
                    else -> choose(target.first)
                }
            }
        }, modifier = Modifier.weight(1f).fillMaxWidth())
    }
}

/** Set a URI for the selected entry, if this app has the file. */
@Composable
internal fun EditUriButton(registry: FolderRegistry, selection: SoundpackIdentity, onSaved: () -> Unit) = key(selection) {
    val context = LocalContext.current
    val uris = remember { LocalUris(context, registry) }
    if (uris.owns(selection)) {
        val target by produceState<Pair<Target, UriMapping?>?>(null) { value = withContext(Dispatchers.IO) { uris.target(selection) } }
        var open by rememberSaveable { mutableStateOf(false) }
        target?.let { (file, mapping) ->
            OutlinedButton(onClick = { open = true }) { Text(if (mapping == null) "Set URI" else "Edit URI") }
            if (open) UriDialog(uris, file, mapping, close = { open = false }, onSaved = onSaved)
        }
    }
}

@Composable
private fun UriDialog(uris: LocalUris, target: Target, mapping: UriMapping?, close: () -> Unit,
                      chooseFile: (() -> Unit)? = null, onSaved: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf(mapping?.uri?.format()) }
    var draft by remember { mutableStateOf<UriMapping?>(null) }
    var others by remember { mutableStateOf(emptyList<Change>()) }
    var all by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(text) {
        draft = null
        others = emptyList()
        val value = text ?: run {
            text = withContext(Dispatchers.IO) { uris.suggest(target) }.format()
            return@LaunchedEffect
        }
        delay(300)
        try {
            val parsed = withContext(Dispatchers.IO) { uris.draft(value, target) }
            error = null
            draft = parsed
            others = withContext(Dispatchers.IO) { uris.others(mapping, parsed) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "This URI cannot be used."
        }
    }
    fun work(block: () -> Unit) {
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
                close()
                onSaved()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Could not save the URI."
            } finally { busy = false }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(if (mapping == null) "Set URI" else "Edit URI") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(target.path, style = MaterialTheme.typography.titleSmall)
                if (chooseFile != null) TextButton(enabled = !busy, onClick = chooseFile) { Text("Choose another file") }
                OutlinedTextField(text.orEmpty(), { text = it }, Modifier.fillMaxWidth(), label = { Text("URI") },
                    enabled = !busy && text != null, isError = error != null,
                    supportingText = { Text(error ?: ("commons-soundpack://type/pack ID/file. For an instrument with samples, " +
                        "keep the folders it shares with them.")) })
                if (others.isNotEmpty()) Row(Modifier.fillMaxWidth().toggleable(all, enabled = !busy, role = Role.Checkbox) { all = it }
                    .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Checkbox(all, onCheckedChange = null)
                    Text(if (mapping == null) "Also set matching URIs for " + if (others.size == 1) "the other file around it" else "the ${others.size} other files around it"
                        else "Also change ${LocalUris.count(others.size)} of ${mapping.uri.packId}")
                }
                if (mapping != null) RemoveUris("Remove URI", "Remove this URI?", !busy) { work { uris.remove(listOf(mapping)) } }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Cancel") } },
        confirmButton = {
            TextButton(enabled = !busy && draft != null && error == null, onClick = {
                val new = draft ?: return@TextButton
                val more = if (all) others else emptyList()
                work { uris.save(Change(mapping, new), more) }
            }) { Text("Save") }
        },
    )
}
