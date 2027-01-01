package org.androidaudioplugin.soundpack.host.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.androidaudioplugin.soundpack.FilePatterns
import org.androidaudioplugin.soundpack.SoundpackKind
import org.androidaudioplugin.soundpack.host.FolderRegistry
import org.androidaudioplugin.soundpack.ui.*

/** The resource types folders are linked as: the default ones, which can be edited and reset,
 * and ones the user adds, for an app that reads its own file format. Apps find an added type by
 * its file types or label, and read it like any other kind. The definitions are kept in this
 * app's settings ([org.androidaudioplugin.soundpack.host.ResourceTypes]). */
@Composable
fun TypesScreen(registry: FolderRegistry, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    val kinds = remember(revision) { registry.types.all() }
    var editing by remember { mutableStateOf<Editing?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    DisposableEffect(registry) {
        val observation = registry.types.observe { revision++ }
        onDispose { observation.close() }
    }
    fun work(block: () -> Unit) {
        error = null
        editing = null
        scope.launch {
            try { withContext(Dispatchers.IO) { block() } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
        }
    }
    PageBack(editing != null || onBack != null) { if (editing != null) editing = null else onBack?.invoke() }

    editing?.let { target ->
        TypeEditor(registry, target.kind, modifier, back = { editing = null },
            reset = { kind -> work { registry.types.reset(kind.id) } },
            delete = { kind -> work { registry.removeType(kind.id) } }) { label, description, patterns, tags, mime, whole ->
            work {
                registry.types.save(target.kind?.id, label, description, patterns, tags, mime,
                    if (whole) SoundpackKind.ReadScope.WHOLE_TREE else SoundpackKind.ReadScope.ENTRIES_ONLY)
            }
        }
        return
    }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            PageHeader("File types", onBack)
            Text("Which files count as sounds in the folders you add.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            FilledTonalButton(onClick = { editing = Editing(null) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Add file type")
            }
        }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        items(kinds, key = { it.id }) { kind ->
            val rule = registry.types.definition(kind)
            ListRow(kind.label, patternSummary(registry, kind), Icons.Sound, { editing = Editing(kind) }) {
                val notes = listOfNotNull(rule.usage.sorted().joinToString().ifEmpty { null }?.let { "Tags: $it" },
                    if (kind.isBuiltIn && registry.types.isEdited(kind.id)) "Edited" else null)
                if (notes.isNotEmpty()) Text(notes.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private class Editing(val kind: SoundpackKind?)

@Composable
private fun TypeEditor(registry: FolderRegistry, kind: SoundpackKind?, modifier: Modifier, back: () -> Unit,
                       reset: (SoundpackKind) -> Unit, delete: (SoundpackKind) -> Unit,
                       save: (String, String, List<String>, Set<String>, Set<String>, Boolean) -> Unit) {
    val rule = kind?.let(registry.types::definition)
    var label by remember { mutableStateOf(kind?.label.orEmpty()) }
    var description by remember { mutableStateOf(kind?.description.orEmpty()) }
    var patterns by remember { mutableStateOf(kind?.let { FilePatterns.format(it.filePatterns) }.orEmpty()) }
    var tags by remember { mutableStateOf(rule?.usage?.joinToString(" ").orEmpty()) }
    var mime by remember { mutableStateOf(rule?.mimeTypes?.joinToString(" ").orEmpty()) }
    var whole by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    fun words(text: String) = text.split(' ', ',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    val parsed = FilePatterns.parse(patterns)
    val valid = label.isNotBlank() && (parsed.isNotEmpty() || words(mime).isNotEmpty()) && parsed.all(FilePatterns::isValid)
    val fill = Modifier.fillMaxWidth()
    Column(modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PageHeader(kind?.label ?: "New file type", back)
        OutlinedTextField(label, { label = it }, fill, label = { Text("Name") }, singleLine = true)
        OutlinedTextField(patterns, { patterns = it }, fill, label = { Text("Files") }, singleLine = true,
            supportingText = { Text("For example *.wav, *.flac") })
        OutlinedTextField(tags, { tags = it }, fill, label = { Text("Tags (optional)") }, singleLine = true,
            supportingText = { Text("Given to every file, for filtering. Separate them with spaces.") })
        if (kind == null) Row(fill.toggleable(whole, role = Role.Switch) { whole = it }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text("These files need others", style = MaterialTheme.typography.bodyLarge)
                Text("Apps can read the whole folder, such as the samples of an instrument.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = whole, onCheckedChange = null)
        }
        OutlinedTextField(description, { description = it }, fill, label = { Text("Description (optional)") })
        OutlinedTextField(mime, { mime = it }, fill, label = { Text("MIME types (optional)") }, singleLine = true)
        if (kind != null) Text("Folders you already added keep their settings until you update them on their page.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        WrapRow {
            Button(enabled = valid, onClick = { save(label, description, parsed, words(tags), words(mime), whole) }) { Text("Save") }
            TextButton(onClick = back) { Text("Cancel") }
            if (kind != null && kind.isBuiltIn && registry.types.isEdited(kind.id))
                TextButton(onClick = { reset(kind) }) { Text("Reset to default") }
            if (kind != null && !kind.isBuiltIn && !deleting) TextButton(onClick = { deleting = true }) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
        }
        if (kind != null && deleting) {
            Text("Delete ${kind.label}? Folders that contain nothing else will be removed from the list, with their offline copies. " +
                "The original files stay where they are.")
            WrapRow {
                Button(onClick = { delete(kind) }, colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) { Text("Delete type") }
                TextButton(onClick = { deleting = false }) { Text("Keep") }
            }
        }
    }
}
