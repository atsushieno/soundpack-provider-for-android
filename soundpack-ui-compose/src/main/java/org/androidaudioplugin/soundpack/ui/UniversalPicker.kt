package org.androidaudioplugin.soundpack.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.androidaudioplugin.soundpack.*
import org.androidaudioplugin.soundpack.client.SoundpackBrowser

/** Incremental results. Keep independent sources visible when an immutable pack has multiple publishers. */
@Composable
fun SoundpackPicker(browser: SoundpackBrowser, query: EntryQuery, selected: SoundpackIdentity?,
                    onSelect: (SoundpackBrowser.Item) -> Unit, modifier: Modifier = Modifier) {
    var pages by remember(browser, query) { mutableIntStateOf(1) }
    val updates by remember(browser, query, pages) {
        browser.observe { source ->
            browser.packs(source).map { pack ->
                val rows = buildList {
                    for (i in 0 until pages) {
                        val batch = browser.entries(pack, query.copy(offset = query.offset + i * query.limit))
                        addAll(batch)
                        if (batch.size < query.limit) break
                    }
                }
                pack to rows
            }
        }
    }.collectAsState(initial = emptyList())
    val groups = updates.flatMap { it.value.orEmpty() }
    val items = groups.flatMap { it.second }.sortedBy { it.collection.source.legacy != null }
        .groupBy { it.entry.pack.id to it.entry.path }
    LazyColumn(modifier) {
        updates.filter { it.failure != null }.forEach { update ->
            item { Text("${update.source.authority} unavailable", color = MaterialTheme.colorScheme.error) }
        }
        groups.filter { it.first.state != SoundpackV2.READY }.forEach { (pack, _) ->
            item { Text("${pack.pack.label} · ${pack.state}") }
        }
        if (items.isEmpty()) item { Text("No matching sounds yet") }
        for ((_, alternatives) in items) {
            val preferred = alternatives.first()
            val copies = if (preferred.entry.pack.live) listOf(preferred)
                else alternatives.distinctBy { it.collection.source.endpoint.packageName to it.entry.pack.revision }
            items(copies) { item ->
                val entry = item.entry
                val active = selected == item.identity
                ListItem(modifier = Modifier.clickable { onSelect(item) },
                    headlineContent = { Text(entry.label, color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) },
                    supportingContent = {
                        Text(listOf(entry.pack.label, entry.groupPath, item.usage.joinToString(),
                            if (copies.size > 1) "${item.collection.source.authority} · ${entry.pack.revision}" else "")
                            .filter { it.isNotEmpty() }.joinToString(" · "))
                    })
            }
        }
        if (groups.any { it.second.size == pages * query.limit })
            item { TextButton(onClick = { pages++ }) { Text("Show more") } }
    }
}
