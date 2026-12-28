package org.androidaudioplugin.soundpack.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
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
    var failed by mutableStateOf(false)
    var loading by mutableStateOf(first.size == limit)
    var retry by mutableIntStateOf(0)
}

/** Continue from the visible rows, including on retry. Publish at doubling intervals so a
 * large pack does not force a rebuild of the entire tree for every single page. */
internal fun remainingEntries(query: EntryQuery, visible: List<Item>, fetch: (EntryQuery) -> List<Item>) = flow {
    if (query.path != null || visible.size < query.limit) return@flow
    val rows = visible.toMutableList()
    val paths = rows.mapTo(hashSetOf()) { it.entry.path }
    var published = rows.size
    while (true) {
        currentCoroutineContext().ensureActive()
        val batch = fetch(query.copy(offset = query.offset + rows.size))
        if (batch.isNotEmpty()) {
            // A provider ignoring the offset must not keep the picker reading forever.
            check(paths.addAll(batch.map { it.entry.path })) { "Repeated entries page" }
            rows.addAll(batch)
        }
        val done = batch.size < query.limit
        if (rows.size > published && (done || rows.size >= published * 2)) {
            emit(rows.toList())
            published = rows.size
        }
        if (done) break
    }
}.flowOn(Dispatchers.IO)

/** A folder tree for each matching pack. [EntryQuery.limit] is the page size per publisher. */
@Composable
fun SoundpackPicker(browser: SoundpackBrowser, query: EntryQuery, selected: SoundpackIdentity?,
                    onSelect: (Item) -> Unit, modifier: Modifier = Modifier) =
    SoundpackPicker(browser, query, selected, onSelect, modifier, emptySet(), null)

/** Filter the current listing by all [usageFilter] tags without restarting discovery. Report
 * tags from the original query, so narrowing results never removes other filter choices. */
@Composable
fun SoundpackPicker(
    browser: SoundpackBrowser, query: EntryQuery, selected: SoundpackIdentity?,
    onSelect: (Item) -> Unit, modifier: Modifier, usageFilter: Set<String>,
    onAvailableTagsChanged: ((List<String>) -> Unit)?,
) = key(browser, query) {
    val updates by remember {
        browser.observe { source ->
            browser.packs(source).map { Listing(it, browser.entries(it, query), query.limit) }
        }
    }.collectAsState(initial = emptyList())

    val listings = remember(updates) { updates.flatMap { it.value.orEmpty() } }
    for (listing in listings) key(listing) {
        LaunchedEffect(listing.retry) {
            if (!listing.loading && !listing.failed) return@LaunchedEffect
            listing.loading = true
            listing.failed = false
            try {
                remainingEntries(query, listing.items) { browser.entries(listing.collection, it) }
                    .collect { listing.items = it }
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
    val reportTags = onAvailableTagsChanged != null
    val results by produceState(PickerResults(), batches, usageFilter, reportTags) {
        value = withContext(Dispatchers.Default) {
            pickerResults(batches.flatten(), usageFilter, reportTags)
        }
    }
    LaunchedEffect(results.tags) { onAvailableTagsChanged?.invoke(results.tags) }
    val roots = results.roots
    PickerList(roots, modifier, onSelect, isSelected = { selected == it.identity }, status = {
        updates.filter { it.failure != null }.forEach {
            Text("${it.source.authority} unavailable", color = MaterialTheme.colorScheme.error)
        }
        for (listing in listings) {
            val pack = listing.collection
            if (pack.state != SoundpackV2.READY) Text("${pack.pack.label} · ${pack.state}")
            if (listing.failed) Text("${pack.source.authority} unavailable", color = MaterialTheme.colorScheme.error)
        }
        if (roots.isEmpty()) Text(if (usageFilter.isEmpty()) "No matching sounds yet"
            else "No sounds match all selected tags.")
    }, packAction = { id ->
        val publishers = listings.filter { it.collection.pack.id == id }
        val failed = publishers.filter { it.failed }
        if (failed.isNotEmpty()) {
            TextButton(onClick = { failed.forEach { it.retry++ } }) { Text("Retry") }
        } else if (publishers.any { it.loading }) {
            Text("Loading…", style = MaterialTheme.typography.labelMedium)
        }
    })
}
