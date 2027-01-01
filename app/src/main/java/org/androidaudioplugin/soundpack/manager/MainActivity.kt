package org.androidaudioplugin.soundpack.manager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.androidaudioplugin.soundpack.EntryQuery
import org.androidaudioplugin.soundpack.PackPath
import org.androidaudioplugin.soundpack.SoundpackIdentity
import org.androidaudioplugin.soundpack.client.SoundpackBrowser
import org.androidaudioplugin.soundpack.host.FolderRegistry
import org.androidaudioplugin.soundpack.host.ui.EditEntryTagsButton
import org.androidaudioplugin.soundpack.host.ui.SoundpackFoldersScreen
import org.androidaudioplugin.soundpack.host.ui.TypesScreen
import org.androidaudioplugin.soundpack.ui.SoundpackPicker
import org.androidaudioplugin.soundpack.ui.SoundpackTheme

/** The Soundpack Manager: folders shared with every soundpack app, a browser over everything
 * installed, single files, the file types folders are linked as, and the URIs of the files. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            SoundpackTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { HubScreen() }
            }
        }
    }
}

private enum class Page(val title: String, val icon: Int) {
    FOLDERS("Folders", R.drawable.ic_folders),
    BROWSE("Browse", R.drawable.ic_browse),
    FILES("Files", R.drawable.ic_files),
    TYPES("Types", R.drawable.ic_types),
    URIS("URIs", R.drawable.ic_uris),
}

@Composable
private fun HubScreen() {
    val context = LocalContext.current
    val registry = remember { FolderRegistry.get(context) }
    var page by rememberSaveable { mutableStateOf(Page.FOLDERS) }
    val pages = rememberSaveableStateHolder()
    Column(Modifier.fillMaxSize().imePadding()) {
        Box(Modifier.weight(1f).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            pages.SaveableStateProvider(page) {
                when (page) {
                    Page.FOLDERS -> SoundpackFoldersScreen(registry, manageTypes = false)
                    Page.BROWSE -> BrowseScreen(registry)
                    Page.FILES -> FilesScreen(registry)
                    Page.TYPES -> TypesScreen(registry)
                    Page.URIS -> UrisScreen(registry)
                }
            }
        }
        NavigationBar {
            Page.entries.forEach {
                NavigationBarItem(selected = page == it, onClick = { page = it },
                    icon = { Icon(painterResource(it.icon), null) }, label = { Text(it.title) })
            }
        }
    }
}

@Composable
internal fun ScreenTitle(title: String, description: String) = Column {
    Text(title, Modifier.heightIn(min = 48.dp).wrapContentHeight().semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun BrowseScreen(registry: FolderRegistry) {
    val context = LocalContext.current
    val kinds = remember { registry.servedKinds() }
    var kind by rememberSaveable { mutableStateOf<String?>(null) }
    val browser = remember { SoundpackBrowser(context) }
    var tags by remember(kind) { mutableStateOf(emptyList<String>()) }
    var filter by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var selected by remember(kind, filter) { mutableStateOf<SoundpackIdentity?>(null) }
    Column(Modifier.fillMaxSize().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.padding(horizontal = 16.dp)) {
            ScreenTitle("Browse", "Sounds in your folders and in installed apps.")
        }
        ChipRow {
            FilterChip(selected = kind == null, onClick = { kind = null }, label = { Text("All types") })
            kinds.forEach { FilterChip(selected = kind == it.id, onClick = { kind = it.id }, label = { Text(it.label) }) }
        }
        // Keep active filters removable even if the last matching entry was retagged.
        val choices = (tags + filter).distinct()
        if (choices.isNotEmpty()) ChipRow {
            FilterChip(filter.isEmpty(), { filter = emptyList() }, { Text("All tags") })
            choices.forEach { tag ->
                val active = tag in filter
                FilterChip(active, { filter = if (active) filter - tag else filter + tag }, { Text(tag) })
            }
        }
        SoundpackPicker(browser, EntryQuery(type = kind), selected, onSelect = { selected = it.identity },
            modifier = Modifier.weight(1f).fillMaxWidth(), usageFilter = filter.toSet(),
            onAvailableTagsChanged = { tags = it })
        selected?.let { entry ->
            Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(PackPath.fileName(entry.entryPath), style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(PackPath.parent(entry.entryPath), style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EditEntryTagsButton(registry, entry) { usage ->
                            val type = kinds.firstOrNull { it.id == kind }
                            if (!usage.containsAll(filter) || type != null && !usage.containsAll(registry.types.definition(type).usage))
                                selected = null
                        }
                        // The entry is listed under its new URI.
                        EditUriButton(registry, entry) { selected = null }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChipRow(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
