package org.androidaudioplugin.soundpack.manager

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.androidaudioplugin.soundpack.SoundpackKind
import org.androidaudioplugin.soundpack.host.FolderRegistry

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExportsScreen(registry: FolderRegistry) {
    val context = LocalContext.current
    val store = remember { AppExports(context) }
    val scope = rememberCoroutineScope()
    val choices = registry.servedKinds().filter { it.readScope == SoundpackKind.ReadScope.ENTRIES_ONLY }
    var kind by remember { mutableStateOf(choices.first()) }
    var pending by remember { mutableStateOf<Uri?>(null) }
    var name by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableLongStateOf(0) }
    var message by remember { mutableStateOf("") }
    var rows by remember { mutableStateOf(store.all()) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pending = uri
            name = ""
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
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("App exports", style = MaterialTheme.typography.headlineSmall)
        Text("Import a standalone file from another app. Its offline copy and the name below will be shared with all soundpack apps.")
        if (job == null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                choices.forEach { choice ->
                    FilterChip(kind == choice, { kind = choice }, { Text(choice.label) })
                }
            }
            Button(onClick = { pick.launch(arrayOf("*/*")) }) { Text("Choose export") }
            pending?.let { uri ->
                OutlinedTextField(name, { name = it }, label = { Text("Published filename") }, singleLine = true)
                Row {
                    Button(onClick = {
                        progress = 0
                        message = ""
                        job = scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    store.import(name, registry.types.definition(kind), {
                                        requireNotNull(context.contentResolver.openInputStream(uri))
                                    }) { bytes -> ensureActive(); progress = bytes }
                                }
                                pending = null
                            } catch (e: Exception) {
                                message = if (e is CancellationException) "Canceled" else e.message.orEmpty()
                            } finally { rows = store.all(); job = null }
                        }
                    }) { Text("Copy and share") }
                    TextButton(onClick = { pending = null }) { Text("Cancel") }
                }
            }
        } else {
            Text("Copying · ${progress / 1024} KiB")
            TextButton(onClick = { job?.cancel() }) { Text("Cancel import") }
        }
        Text(message)
        rows.forEach { pack ->
            Text(pack.record.label + " · Available offline")
            TextButton(onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) { store.remove(pack.record.id) }
                    rows = store.all()
                }
            }) { Text("Remove shared copy") }
        }
    }
}
