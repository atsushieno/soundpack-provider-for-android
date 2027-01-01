package org.androidaudioplugin.soundpack.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.androidaudioplugin.soundpack.SoundpackIdentity
import org.androidaudioplugin.soundpack.client.SoundpackClient

/** Every entry of [client]'s kind, from every provider the app can read, as a collapsible tree:
 * pack, then the entry's group path, then the entry. A generalisation of sfizz's SfzTree. It
 * updates when packs are installed or folders change. */
@Composable
fun SoundpackPicker(
    client: SoundpackClient,
    selected: SoundpackIdentity?,
    onSelect: (SoundpackClient.Entry) -> Unit,
    modifier: Modifier = Modifier,
    /** Change it to reload the catalog. */
    refreshKey: Any? = null,
) = key(client) {
    val context = LocalContext.current
    var roots by remember { mutableStateOf<List<PickerNode.Folder<SoundpackClient.Entry>>?>(null) }
    var failures by remember { mutableStateOf(emptyList<SoundpackClient.Failure>()) }

    LaunchedEffect(client, refreshKey) {
        client.catalogFlow()
            .map { catalog ->
                catalog to catalog.packs.map { pack ->
                    val root = packFolder<SoundpackClient.Entry>(pack) { appLabel(context, it) }
                    runCatching { client.entries(pack) }.getOrDefault(emptyList()).forEach { root.add(it, it) }
                    root.sort()
                    root
                }
            }
            .flowOn(Dispatchers.IO)
            .collect { (catalog, loaded) ->
                roots = loaded
                failures = catalog.failures
            }
    }

    PickerList(roots.orEmpty(), modifier, onSelect, isSelected = { entry ->
        selected != null && selected.packId == entry.pack.id && selected.entryPath == entry.path
    }, status = {
        when {
            roots == null -> Text("Looking for ${client.kind.id.uppercase()} content…", Modifier.padding(12.dp))
            roots.isNullOrEmpty() -> Text("No ${client.kind.id.uppercase()} content found. Install a pack, or link a folder.", Modifier.padding(12.dp))
        }
        failures.forEach {
            Text("Cannot read sounds from ${appLabel(context, it.endpoint.packageName)}: ${it.error.message}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    })
}

@Composable
internal fun <T> PickerList(
    roots: List<PickerNode.Folder<T>>,
    modifier: Modifier,
    onSelect: (T) -> Unit,
    isSelected: (T) -> Boolean,
    status: @Composable () -> Unit,
    packAction: @Composable (String) -> Unit = {},
) {
    var toggled by remember { mutableStateOf(emptySet<String>()) }
    val rows = remember(roots, toggled) { visibleRows(roots, toggled) }
    LazyColumn(modifier) {
        // Anchor the top while independently discovered packs arrive above the first visible pack.
        item { Column(Modifier.heightIn(min = 1.dp)) { status() } }
        items(rows, key = { it.node.key }) { row ->
            val node = row.node
            val leaf = node as? PickerNode.Leaf
            val active = leaf != null && isSelected(leaf.value)
            val colors = MaterialTheme.colorScheme
            Row(
                Modifier.fillMaxWidth()
                    .background(when {
                        active -> colors.secondaryContainer
                        row.depth == 0 -> colors.surfaceContainer
                        else -> Color.Transparent
                    })
                    .semantics {
                        if (leaf == null) stateDescription = if (row.expanded) "Expanded" else "Collapsed"
                    }
                    .clickable {
                        if (leaf != null) onSelect(leaf.value)
                        else toggled = if (node.key in toggled) toggled - node.key else toggled + node.key
                    }
                    .heightIn(min = 48.dp)
                    .padding(start = (8 + row.depth.coerceAtMost(6) * 16).dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (leaf != null) Icon(Icons.Sound, null, Modifier.size(20.dp),
                    tint = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant)
                else Icon(Icons.Expand, null, Modifier.size(20.dp).rotate(if (row.expanded) 0f else -90f), tint = colors.onSurfaceVariant)
                val detail = when (node) { is PickerNode.Leaf -> node.detail; is PickerNode.Folder -> node.detail }
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Text(node.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = if (leaf == null) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium)
                    if (detail.isNotEmpty()) {
                        Text(detail, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
                if (node is PickerNode.Folder) {
                    if (row.depth == 0 && row.expanded) packAction(node.key)
                    Text(node.count.toString(), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}
