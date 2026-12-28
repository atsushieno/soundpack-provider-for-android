package org.androidaudioplugin.soundpack.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.androidaudioplugin.soundpack.EntryQuery
import org.androidaudioplugin.soundpack.SoundpackIdentity
import org.androidaudioplugin.soundpack.SoundpackV2
import org.androidaudioplugin.soundpack.client.SoundpackBrowser
import org.androidaudioplugin.soundpack.client.SoundpackBrowser.Item

/** A new listing on every source notification invalidates in-flight pages, even for live packs
 * whose first page and revision did not change. */
private class Listing(val collection: SoundpackBrowser.Collection, first: List<Item>, limit: Int) {
    var items by mutableStateOf(first)
    var more by mutableStateOf(first.size == limit)
    var failed by mutableStateOf(false)
    var loading by mutableStateOf(false)
    var retry by mutableIntStateOf(0)
}

/** A folder tree for each matching pack. [EntryQuery.limit] is the page size per publisher. */
@Composable
fun SoundpackPicker(browser: SoundpackBrowser, query: EntryQuery, selected: SoundpackIdentity?,
                    onSelect: (Item) -> Unit, modifier: Modifier = Modifier) = key(browser, query) {
    val updates by remember {
        browser.observe { source ->
            browser.packs(source).map { Listing(it, browser.entries(it, query), query.limit) }
        }
    }.collectAsState(initial = emptyList())

    val listings = remember(updates) { updates.flatMap { it.value.orEmpty() } }
    val requested = remember { mutableStateMapOf<String, Int>() }
    for (listing in listings) key(listing) {
        val pages = requested[listing.collection.pack.id] ?: 1
        LaunchedEffect(pages, listing.retry) {
            if (!listing.more || pages == 1) return@LaunchedEffect
            listing.loading = true
            try {
                while (listing.more && listing.items.size / query.limit < pages) {
                    val offset = query.offset + listing.items.size
                    val batch = withContext(Dispatchers.IO) {
                        browser.entries(listing.collection, query.copy(offset = offset))
                    }
                    listing.items = listing.items + batch
                    listing.more = batch.size == query.limit
                }
                listing.failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                listing.failed = true
            } finally {
                listing.loading = false
            }
        }
    }

    val batches = listings.map { it.items }
    val roots by produceState(emptyList<PickerNode.Folder<Item>>(), batches) {
        value = withContext(Dispatchers.Default) { browserTree(batches.flatten()) }
    }
    PickerList(roots, modifier, onSelect, isSelected = { selected == it.identity }, status = {
        updates.filter { it.failure != null }.forEach {
            Text("${it.source.authority} unavailable", color = MaterialTheme.colorScheme.error)
        }
        for (listing in listings) {
            val pack = listing.collection
            if (pack.state != SoundpackV2.READY) Text("${pack.pack.label} · ${pack.state}")
            if (listing.failed) Text("${pack.source.authority} unavailable", color = MaterialTheme.colorScheme.error)
        }
        if (roots.isEmpty()) Text("No matching sounds yet")
    }, packAction = { id ->
        val publishers = listings.filter { it.collection.pack.id == id && it.more }
        if (publishers.isNotEmpty()) {
            val loading = publishers.any { it.loading }
            val failed = publishers.filter { it.failed }
            TextButton(enabled = !loading, onClick = {
                if (failed.isEmpty()) requested[id] = (requested[id] ?: 1) + 1
                else failed.forEach { it.retry++ }
            }) {
                Text(when {
                    loading -> "Loading…"
                    failed.isNotEmpty() -> "Retry"
                    else -> "Show more"
                })
            }
        }
    })
}
