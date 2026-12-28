package org.androidaudioplugin.soundpack.host.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.androidaudioplugin.soundpack.FilePatterns
import org.androidaudioplugin.soundpack.SoundpackKind
import org.androidaudioplugin.soundpack.host.FolderRegistry

/** The resource types folders are linked as: the default ones, which can be edited and reset,
 * and ones the user adds, for an app that reads its own file format. Apps find an added type by
 * its file types or label, and read it like any other kind. The definitions are kept in this
 * app's settings ([org.androidaudioplugin.soundpack.host.ResourceTypes]). */
@Composable
fun TypesScreen(registry: FolderRegistry, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    val kinds = remember(revision) { registry.types.all() }
    var editing by remember { mutableStateOf<Editing?>(null) }
    var deleting by remember { mutableStateOf<SoundpackKind?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    DisposableEffect(registry) {
        val observation = registry.types.observe { revision++ }
        onDispose { observation.close() }
    }


    fun work(block: () -> String) {
        message = null
        scope.launch {
            message = try {
                withContext(Dispatchers.IO) { block() }
                null
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            }
        }
    }

    editing?.let { target ->
        TypeEditor(registry, target.kind, { editing = null }) { label, description, patterns, tags, mime, whole ->
            editing = null
            work {
                registry.types.save(target.kind?.id, label, description, patterns, tags, mime,
                    if (whole) SoundpackKind.ReadScope.WHOLE_TREE else SoundpackKind.ReadScope.ENTRIES_ONLY).id
            }
        }
        return
    }
    deleting?.let { kind ->
        Column(Modifier.padding(16.dp)) {
            Text("Delete " + kind.label + "? This removes its assignments. Folders without other assignments and their imported copies will be unlinked.")
            Button(onClick = {
                deleting = null
                work { registry.removeType(kind.id); kind.id }
            }) { Text("Delete type") }
            TextButton(onClick = { deleting = null }) { Text("Cancel") }
        }
        return
    }
    Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Resource types", style = MaterialTheme.typography.headlineSmall)
        Text("Edits apply to new links. Apply the updated rules on a folder to change its assignments.")
        Button(onClick = { editing = Editing(null) }) { Text("Add a type") }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(kinds, key = { it.id }) { kind ->
                val builtIn = kind.isBuiltIn
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(kind.label, style = MaterialTheme.typography.titleMedium)
                        Text("${FilePatterns.format(kind.filePatterns)} · id ${kind.id}" + if (builtIn) " · default" else "",
                            style = MaterialTheme.typography.bodySmall)
                        if (kind.description.isNotEmpty())
                            Text(kind.description, style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { editing = Editing(kind) }) { Text("Edit") }
                            if (builtIn && registry.types.isEdited(kind.id))
                                TextButton(onClick = { work { registry.types.reset(kind.id); kind.id } }) { Text("Reset") }
                            if (!builtIn)
                                TextButton(onClick = { deleting = kind }) { Text("Delete") }
                        }
                    }
                }
            }
        }
    }

}

private class Editing(val kind: SoundpackKind?)

@Composable
private fun TypeEditor(registry: FolderRegistry, kind: SoundpackKind?, cancel: () -> Unit,
                       save: (String, String, List<String>, Set<String>, Set<String>, Boolean) -> Unit) {
    val rule = kind?.let(registry.types::definition)
    var label by remember { mutableStateOf(kind?.label.orEmpty()) }
    var description by remember { mutableStateOf(kind?.description.orEmpty()) }
    var patterns by remember { mutableStateOf(kind?.let { FilePatterns.format(it.filePatterns) }.orEmpty()) }
    var tags by remember { mutableStateOf(rule?.usage?.joinToString(" ").orEmpty()) }
    var mime by remember { mutableStateOf(rule?.mimeTypes?.joinToString(" ").orEmpty()) }
    var whole by remember { mutableStateOf(false) }
    fun words(text: String) = text.split(' ', ',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    val parsed = FilePatterns.parse(patterns)
    val valid = label.isNotBlank() && (parsed.isNotEmpty() || words(mime).isNotEmpty()) && parsed.all(FilePatterns::isValid)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(kind?.let { "Edit " + it.label } ?: "New resource type", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(label, { label = it }, label = { Text("Label") }, singleLine = true)
        OutlinedTextField(patterns, { patterns = it }, label = { Text("File patterns, e.g. *.wav, *.flac") }, singleLine = true)
        OutlinedTextField(mime, { mime = it }, label = { Text("Additional MIME types") }, singleLine = true)
        OutlinedTextField(tags, { tags = it }, label = { Text("Usage tags, e.g. sample loop") }, singleLine = true)
        Text("Separate tags with spaces. Leave blank for no default tags.")
        OutlinedTextField(description, { description = it }, label = { Text("Description") })
        if (kind == null) FilterChip(whole, { whole = !whole }, { Text("Include whole tree for dependencies") })
        Row {
            Button(enabled = valid, onClick = { save(label, description, parsed, words(tags), words(mime), whole) }) { Text("Save") }
            TextButton(onClick = cancel) { Text("Cancel") }
        }
    }
}
