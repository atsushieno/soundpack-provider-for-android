package org.androidaudioplugin.soundpack.manager

import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.androidaudioplugin.soundpack.SoundpackKind
import org.androidaudioplugin.soundpack.host.FolderRegistry

/** Standalone files copied from other apps ([AppExports]), shared like the folders. */
@Composable
internal fun FilesScreen(registry: FolderRegistry) {
    val context = LocalContext.current
    val store = remember { AppExports(context) }
    val scope = rememberCoroutineScope()
    val choices = remember { registry.servedKinds().filter { it.readScope == SoundpackKind.ReadScope.ENTRIES_ONLY } }
    var kind by remember { mutableStateOf<SoundpackKind?>(null) }
    var pending by remember { mutableStateOf<Uri?>(null) }
    var name by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableLongStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    var rows by remember { mutableStateOf(store.all()) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pending = uri
            name = ""
            error = null
        }
    }
    LaunchedEffect(pending) {
        val uri = pending ?: return@LaunchedEffect
        name = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull().orEmpty()
        }
        kind = choices.firstOrNull { it.isEntryCandidate(name) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ScreenTitle("Files", "Single files copied from other apps. All soundpack apps can use them.")
        val uri = pending
        if (job != null) {
            Text("Copying $name · ${Formatter.formatShortFileSize(context, progress)}")
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = { job?.cancel() }) { Text("Cancel") }
        } else if (uri == null) {
            Button(onClick = { pick.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) { Text("Add file") }
        } else {
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("File name") }, singleLine = true)
            Text("File type", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                choices.forEach { choice -> FilterChip(kind == choice, { kind = choice }, { Text(choice.label) }) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = kind != null && name.isNotBlank(), onClick = {
                    val type = kind ?: return@Button
                    progress = 0
                    error = null
                    job = scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                store.import(name, registry.types.definition(type), {
                                    requireNotNull(context.contentResolver.openInputStream(uri))
                                }) { bytes -> ensureActive(); progress = bytes }
                            }
                            pending = null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: "Could not copy the file."
                        } finally { rows = store.all(); job = null }
                    }
                }) { Text("Copy and share") }
                TextButton(onClick = { pending = null }) { Text("Cancel") }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (rows.isEmpty() && uri == null) Text("No files yet", style = MaterialTheme.typography.bodyLarge)
        rows.forEach { pack ->
            val id = pack.record.id
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(pack.record.label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            pack.record.totalBytes?.let { Text(Formatter.formatShortFileSize(context, it), style = MaterialTheme.typography.bodySmall) }
                        }
                        TextButton(onClick = { removing = if (removing == id) null else id }) { Text(if (removing == id) "Keep" else "Remove") }
                    }
                    if (removing == id) {
                        Text("Delete this copy? Apps can no longer use it. The original file stays.")
                        TextButton(onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { store.remove(id) }
                                removing = null
                                rows = store.all()
                            }
                        }) { Text("Delete copy", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
}
