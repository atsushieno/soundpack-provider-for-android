package org.androidaudioplugin.soundpack.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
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
) = SoundpackPicker(browser, query, selected, onSelect, modifier, usageFilter, onAvailableTagsChanged, null)

/** [empty] is what the user can do when there is nothing to choose from. */
@Composable
internal fun SoundpackPicker(
    browser: SoundpackBrowser, query: EntryQuery, selected: SoundpackIdentity?,
    onSelect: (Item) -> Unit, modifier: Modifier, usageFilter: Set<String>,
    onAvailableTagsChanged: ((List<String>) -> Unit)?, empty: (@Composable () -> Unit)?,
) = key(browser, query) {
    val context = LocalContext.current
    // Sources answer one by one. Without any, there is nothing to wait for.
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(3000); waited = true }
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
            pickerResults(batches.flatten(), usageFilter, reportTags) { appLabel(context, it) }
        }
    }
    LaunchedEffect(results.tags) { onAvailableTagsChanged?.invoke(results.tags) }
    val roots = results.roots
    PickerList(roots, modifier, onSelect, isSelected = { selected == it.identity }, status = {
        updates.filter { it.failure != null }.forEach {
            Unavailable(appLabel(context, it.source.endpoint.packageName))
        }
        for (listing in listings) {
            val pack = listing.collection
            if (pack.state != SoundpackV2.READY) Text(pack.pack.label + when (pack.state) {
                SoundpackV2.LOADING -> ": reading…"
                SoundpackV2.STALE -> ": checking for changes…"
                else -> ": not available"
            }, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
            if (listing.failed) Unavailable(appLabel(context, pack.source.endpoint.packageName))
        }
        if (roots.isEmpty()) Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // The tree is built after the entries arrive.
            val looking = if (updates.isEmpty()) !waited else listings.any { it.loading || it.collection.state == SoundpackV2.LOADING } ||
                usageFilter.isEmpty() && batches.any { it.isNotEmpty() }
            when {
                looking -> Text("Looking for sounds…")
                usageFilter.isNotEmpty() -> Text("No sounds have all the selected tags.")
                else -> { Text("No sounds found"); empty?.invoke() }
            }
        }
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

@Composable
private fun Unavailable(app: String) = Text("Cannot read sounds from $app", Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
