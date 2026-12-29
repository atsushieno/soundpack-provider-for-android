package org.androidaudioplugin.soundpack.manager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.androidaudioplugin.soundpack.SoundpackIdentity
import org.androidaudioplugin.soundpack.client.SoundpackBrowser
import org.androidaudioplugin.soundpack.EntryQuery
import org.androidaudioplugin.soundpack.host.FolderRegistry
import org.androidaudioplugin.soundpack.host.ui.EditEntryTagsButton
import org.androidaudioplugin.soundpack.host.ui.SoundpackFoldersScreen
import org.androidaudioplugin.soundpack.host.ui.TypesScreen
import org.androidaudioplugin.soundpack.ui.SoundpackPicker

/** The Soundpack Manager: folders shared with every soundpack app, a browser over everything
 * installed, and the resource types folders are linked as. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) { HubScreen() }
            }
        }
    }
}

private val tabs = listOf("Folders", "Browse", "Types", "Exports")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HubScreen() {
    val context = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        PrimaryTabRow(selectedTabIndex = tab) {
            tabs.forEachIndexed { index, title -> Tab(selected = tab == index, onClick = { tab = index }, text = { Text(title) }) }
        }
        val registry = remember { FolderRegistry.get(context) }
        when (tab) {
            0 -> SoundpackFoldersScreen(registry)
            1 -> BrowseTab(registry)
            2 -> TypesScreen(registry)
            else -> ExportsScreen(registry)
        }
    }
}

@Composable
private fun BrowseTab(registry: FolderRegistry) {
    val context = LocalContext.current
    val kinds = remember { registry.servedKinds() }
    var kind by rememberSaveable { mutableStateOf<String?>(null) }
    val browser = remember { SoundpackBrowser(context) }
    var tags by remember(kind) { mutableStateOf(emptyList<String>()) }
    var filter by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var selected by remember(kind, filter) { mutableStateOf<SoundpackIdentity?>(null) }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Match all selected tags. Select a linked file to edit its tags.", style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = kind == null, onClick = { kind = null }, label = { Text("All types") })
            kinds.forEach { FilterChip(selected = kind == it.id, onClick = { kind = it.id }, label = { Text(it.label) }) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(filter.isEmpty(), { filter = emptyList() }, { Text("All tags") })
            // Keep active filters removable even if the last matching entry was retagged.
            (tags + filter).distinct().forEach { tag ->
                val active = tag in filter
                FilterChip(active, { filter = if (active) filter - tag else filter + tag }, { Text(tag) })
            }
        }
        SoundpackPicker(browser, EntryQuery(type = kind), selected, onSelect = { selected = it.identity },
            modifier = Modifier.weight(1f).fillMaxWidth(), usageFilter = filter.toSet(),
            onAvailableTagsChanged = { tags = it })
        selected?.let { entry ->
            EditEntryTagsButton(registry, entry) { usage ->
                val type = kinds.firstOrNull { it.id == kind }
                if (!usage.containsAll(filter) || type != null && !usage.containsAll(registry.types.definition(type).usage))
                    selected = null
            }
            Text(entry.format(), style = MaterialTheme.typography.bodySmall)
        }
    }
}
