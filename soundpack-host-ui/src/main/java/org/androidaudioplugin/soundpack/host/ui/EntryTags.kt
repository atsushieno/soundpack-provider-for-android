package org.androidaudioplugin.soundpack.host.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.androidaudioplugin.soundpack.SoundpackIdentity
import org.androidaudioplugin.soundpack.host.FolderRegistry

/** Only the app that linked this entry can edit its tags. No remote write endpoint is needed. */
@Composable
fun EditEntryTagsButton(
    registry: FolderRegistry, selection: SoundpackIdentity, onSaved: (Set<String>) -> Unit = {},
) = key(registry, selection) {
    var refresh by remember { mutableIntStateOf(0) }
    DisposableEffect(registry) {
        val observer = registry.observe { refresh++ }
        onDispose { observer.close() }
    }
    val owned by produceState(false, refresh) {
        value = withContext(Dispatchers.IO) { registry.ownsEntry(selection) }
    }
    if (owned) {
        var editing by rememberSaveable { mutableStateOf(false) }
        OutlinedButton(onClick = { editing = true }) { Text("Edit tags") }
        if (editing) EntryTagsDialog(registry, selection, { editing = false }, onSaved)
    }
}

@Composable
private fun EntryTagsDialog(
    registry: FolderRegistry, selection: SoundpackIdentity, close: () -> Unit,
    onSaved: (Set<String>) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var defaults by remember { mutableStateOf<Set<String>?>(null) }
    var text by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try {
            val tags = withContext(Dispatchers.IO) { registry.entryTags(selection.packId, selection.entryPath) }
            defaults = tags.inherited
            if (text == null) text = tags.usage.joinToString(" ")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Could not read tags."
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("Edit tags") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(selection.entryPath, style = MaterialTheme.typography.titleSmall)
                defaults?.let { inherited ->
                    Text("Folder tags: " + inherited.joinToString().ifEmpty { "None" })
                    OutlinedTextField(
                        value = text.orEmpty(), onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Usage tags") }, enabled = !busy, singleLine = true,
                        supportingText = { Text("Separate tags with spaces. Leave blank to clear all tags for this file.") },
                    )
                    TextButton(enabled = !busy, onClick = { text = inherited.joinToString(" ") }) {
                        Text("Use folder tags")
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Cancel") } },
        confirmButton = {
            TextButton(enabled = !busy && defaults != null, onClick = {
                val usage = text.orEmpty().split(Regex("[,\\s]+")).filter(String::isNotBlank).toSet()
                busy = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            registry.setEntryTags(selection.packId, selection.entryPath, usage)
                        }
                        close()
                        onSaved(usage)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.message ?: "Could not save tags."
                    } finally {
                        busy = false
                    }
                }
            }) { Text("Save") }
        },
    )
}
