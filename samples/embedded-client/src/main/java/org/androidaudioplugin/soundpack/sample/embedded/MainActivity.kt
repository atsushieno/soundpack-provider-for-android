package org.androidaudioplugin.soundpack.sample.embedded

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.androidaudioplugin.soundpack.SoundpackKind
import org.androidaudioplugin.soundpack.client.Sf2Metadata
import org.androidaudioplugin.soundpack.client.SoundpackBrowser
import org.androidaudioplugin.soundpack.EntryQuery
import org.androidaudioplugin.soundpack.host.FolderRegistry
import org.androidaudioplugin.soundpack.host.ui.EditEntryTagsButton
import org.androidaudioplugin.soundpack.host.ui.SoundpackFoldersActivity
import org.androidaudioplugin.soundpack.ui.SoundpackPicker

/** Picks SFZ or SF2 entries from installed packs, this app's own linked folders, and the folders
 * shared in the Soundpack Manager. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) { SampleScreen() }
            }
        }
    }
}

@Composable
private fun SampleScreen() {
    val context = LocalContext.current
    val registry = remember { FolderRegistry.get(context) }
    var kind by remember { mutableStateOf(SoundpackKind.SFZ) }
    val browser = remember { SoundpackBrowser(context) }
    var selected by remember(kind) { mutableStateOf<SoundpackBrowser.Item?>(null) }
    var detail by remember { mutableStateOf("") }
    var linkResult by remember { mutableStateOf<String?>(null) }

    // The UI-free path: SoundpackFolderPickerActivity picks and links in one go.
    val link = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val counts = data?.getBundleExtra(FolderRegistry.EXTRA_ENTRY_COUNTS)
        linkResult = when {
            counts != null -> "Linked: " + counts.keySet().joinToString { "${counts.getInt(it)} ${it.uppercase()}" }
            else -> data?.getStringExtra(FolderRegistry.EXTRA_ERROR) ?: "Cancelled"
        }
    }

    Column(Modifier.safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Soundpack embedded sample", style = MaterialTheme.typography.headlineSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(SoundpackKind.SFZ, SoundpackKind.SF2).forEach {
                FilterChip(selected = kind == it, onClick = { kind = it }, label = { Text(it.id.uppercase()) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                context.startActivity(Intent(context, SoundpackFoldersActivity::class.java).putExtra(FolderRegistry.EXTRA_KINDS, arrayOf(kind.id)))
            }) { Text("Manage folders") }
            // The kind chosen above, then the folder (D6).
            OutlinedButton(onClick = { link.launch(registry.pickFolderIntent(setOf(kind))) }) { Text("Link ${kind.id.uppercase()} folder (UI-free)") }
        }
        linkResult?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        SoundpackPicker(browser, EntryQuery(type = kind.id), selected?.identity, onSelect = { selected = it }, Modifier.weight(1f).fillMaxWidth())
        selected?.let { entry ->
            LaunchedEffect(entry) { detail = withContext(Dispatchers.IO) { describe(browser, entry) } }
            EditEntryTagsButton(registry, entry.identity)
            Text(entry.identity.format(), style = MaterialTheme.typography.bodySmall)
            Text(detail, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private suspend fun describe(browser: SoundpackBrowser, item: SoundpackBrowser.Item): String = try {
    if ("sf2" in item.kinds) {
        val data = browser.metadataFlow(item, "sf2.presets").first { it.state != "pending" }
        Sf2Metadata.presets(item.entry.copy(metadata = data.metadata)).take(12)
            .joinToString("\n") { "${it.bank}:${it.program} ${it.name}" }.ifEmpty { "No presets" }
    } else browser.open(item).use { session ->
        session.openEntry().use { it.createInputStream().bufferedReader().readLine().orEmpty() }
    }
} catch (e: Exception) {
    "Cannot open: " + e.message
}
