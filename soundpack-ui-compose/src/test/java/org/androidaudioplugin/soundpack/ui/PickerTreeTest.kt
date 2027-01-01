package org.androidaudioplugin.soundpack.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.androidaudioplugin.soundpack.EntryQuery
import org.androidaudioplugin.soundpack.SoundpackContract
import org.androidaudioplugin.soundpack.SoundpackKind
import org.androidaudioplugin.soundpack.SoundpackV2
import org.androidaudioplugin.soundpack.client.SoundpackBrowser
import org.androidaudioplugin.soundpack.client.SoundpackClient
import org.junit.Assert.*
import org.junit.Test

class PickerTreeTest {
    private fun item(path: String, group: String, id: String = "test.pack", pkg: String = "test.app",
                     revision: String = "1", live: Boolean = false, legacy: Boolean = false): SoundpackBrowser.Item {
        val endpoint = SoundpackClient.Endpoint("$pkg.provider", pkg, false)
        val source = SoundpackBrowser.Source(endpoint, SoundpackKind.SFZ.takeIf { legacy })
        val pack = SoundpackClient.Pack(endpoint, id, "Sounds", revision, SoundpackContract.SOURCE_FOLDER,
            live, null, null, null, null)
        val collection = SoundpackBrowser.Collection(source, pack, null, SoundpackV2.READY)
        val entry = SoundpackClient.Entry(pack, path, path.substringAfterLast('/'), group, emptyList(), null)
        return SoundpackBrowser.Item(collection, entry, listOf("sfz"), setOf("instrument"), null)
    }

    @Test fun selectorCommitsOnlySuccessfulLoadsAndAllowsRetry() = runBlocking {
        val state = SelectorState()
        val first = item("Keys/Piano.sfz", "Keys")
        val second = item("Bass.sfz", "")
        val caller = Thread.currentThread()
        state.expanded = true
        state.load(first) {
            assertNotSame(caller, Thread.currentThread())
            assertEquals(first.identity, it)
            true
        }
        assertFalse(state.expanded)
        state.expanded = true
        state.load(second) { false }
        assertSame(first, state.selected)
        assertTrue(state.expanded)
        assertTrue(state.error!!.contains("Bass.sfz"))
        state.load(second) { error("Storage disconnected") }
        assertEquals("Storage disconnected", state.error)
        assertSame(first, state.selected)
        state.load(second) { true }
        assertNull(state.error)
        assertSame(second, state.selected)
        assertFalse(state.expanded)
    }

    @Test fun selectorPreventsConcurrentLoadsAndReleasesBusyStateOnCancellation() = runBlocking {
        val state = SelectorState()
        val first = item("Piano.sfz", "")
        val started = CompletableDeferred<Unit>()
        val job = launch {
            state.load(first) {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        state.load(item("Bass.sfz", "")) { throw AssertionError("Concurrent load") }
        assertSame(first, state.loading)
        job.cancelAndJoin()
        assertNull(state.selected)
        assertNull(state.loading)
        assertNull(state.error)
    }

    @Test fun foldersPrecedeFilesAndUseThePublishedGroup() {
        val bass = item("instruments/Bass.sfz", "Keys/Lower")
        val roots = browserTree(listOf(bass, item("alpha", ""), item("kit", "drums"),
            item("lead", "Keys"), item("beta", ""), item("Click", "")))
        assertEquals(6, roots.single().count)
        assertEquals(listOf("Sounds", "drums", "Keys", "alpha", "beta", "Click"),
            visibleRows(roots, emptySet()).map { it.node.title })
        assertEquals("Folder · test.app", roots.single().detail)
        val expanded = visibleRows(roots, setOf("test.pack/Keys", "test.pack/Keys/Lower"))
        assertEquals(listOf(0, 1, 1, 2, 3, 2, 1, 1, 1), expanded.map { it.depth })
        val leaf = expanded[4].node as PickerNode.Leaf
        assertSame(bass, leaf.value)
        assertEquals("instrument", leaf.detail)
        assertEquals("instruments/Bass.sfz", leaf.value.identity.entryPath)
    }

    @Test fun sameNamesStayIndependentAcrossPacksAndPages() {
        val first = item("A/piano", "A")
        val second = item("A/piano", "A", id = "other.pack")
        val open = setOf("test.pack/A")
        val initial = visibleRows(browserTree(listOf(first, second)), open)
        val roots = browserTree(listOf(first, second, item("B/piano", "B"), item("A/organ", "A")))
        val updated = visibleRows(roots, open)
        assertEquals(listOf("Sounds", "A", "organ", "piano", "B", "Sounds", "A"),
            updated.map { it.node.title })
        assertEquals(initial[2].node.key, updated[3].node.key)
        assertEquals(updated.size, updated.distinctBy { it.node.key }.size)
        assertEquals(listOf("test.pack", "other.pack", "other.pack/A"),
            visibleRows(roots, open + "test.pack").map { it.node.key })
    }

    @Test fun automaticallyLoadsThroughTheLastPageWithoutChangingFilters() = runBlocking {
        val query = EntryQuery(type = "sfz", usage = setOf("instrument"), offset = 1, limit = 2)
        val all = (0..6).map { item("$it.sfz", "Group $it") }
        val requests = mutableListOf<EntryQuery>()
        val updates = remainingEntries(query, all.subList(1, 3)) { next ->
            requests += next
            all.drop(next.offset).take(next.limit)
        }.toList()
        assertEquals(listOf(3, 5, 7).map { query.copy(offset = it) }, requests)
        assertEquals(all.drop(1), updates.last())
        assertEquals(6, browserTree(updates.last()).single().count)
    }

    @Test fun retryContinuesFromVisibleRowsAndStopsOnShortPage() = runBlocking {
        val visible = (1..4).map { item("$it.sfz", "") }
        val last = item("last.sfz", "Later")
        val updates = remainingEntries(EntryQuery(limit = 2), visible) {
            assertEquals(4, it.offset)
            listOf(last)
        }.toList()
        assertEquals(visible + last, updates.single())
    }

    @Test(expected = IllegalStateException::class)
    fun repeatedPageStopsAutomaticLoading() {
        val first = listOf(item("piano", ""))
        runBlocking {
            remainingEntries(EntryQuery(limit = 1), first) {
                assertEquals(1, it.offset)
                first
            }.toList()
        }
    }

    @Test fun filterCombinesTagsAcrossProvidersAndKeepsOtherChoices() {
        val kick = item("kick.wav", "Drums").copy(usage = setOf("sample", "one-shot"))
        val loop = item("break.wav", "Loops", id = "other.pack", pkg = "other.app")
            .copy(usage = setOf("sample", "loop"))
        val more = item("more.wav", "Other").copy(usage = setOf("loop"))
        val all = listOf(kick, loop, more)
        val result = pickerResults(all, setOf("sample", "loop"), true)
        assertEquals(listOf("loop", "one-shot", "sample"), result.tags)
        assertEquals("other.pack", result.roots.single().key)
        assertEquals(1, result.roots.single().count)
        assertEquals(2, pickerResults(all, setOf("sample"), true).roots.size)
        assertTrue(pickerResults(all, setOf("unknown"), true).roots.isEmpty())
    }

    @Test fun foldersAddedFromASelectorUseTheQueriedType() {
        val kinds = SoundpackKind.BUILT_IN
        assertEquals(SoundpackKind.SF2, folderKind(kinds, EntryQuery(type = "sf2")))
        assertEquals(SoundpackKind.SFZ, folderKind(kinds, EntryQuery(extensions = setOf(".sfz"))))
        assertEquals(SoundpackKind.SFZ_ARIA, folderKind(kinds, EntryQuery(extensions = setOf("xml", "sfz"))))
        assertEquals(SoundpackKind.ARIA, folderKind(kinds, EntryQuery(extensions = setOf("xml"))))
        assertEquals(SoundpackKind.SF2, folderKind(kinds, EntryQuery(extensions = setOf("sf3"))))
        assertNull(folderKind(kinds, EntryQuery(type = "unknown")))
        assertNull(folderKind(kinds, EntryQuery()))
    }

    @Test fun mirrorsPreferUniversalButKeepDistinctImmutableRevisionsAndPublishers() {
        val preferred = item("piano", "")
        val legacy = item("piano", "", legacy = true)
        val older = item("piano", "", revision = "0")
        val copy = item("piano", "", pkg = "other.app")
        val roots = browserTree(listOf(legacy, preferred, older, copy))
        val leaves = roots.single().children.filterIsInstance<PickerNode.Leaf<SoundpackBrowser.Item>>()
        assertEquals(listOf(preferred, older, copy), leaves.map { it.value })
        assertEquals(3, leaves.distinctBy { it.key }.size)
        assertTrue(leaves.last().detail.contains("other.app · version 1"))

        val live = item("piano", "", live = true)
        val mirror = item("piano", "", live = true, pkg = "other.app", legacy = true)
        val only = browserTree(listOf(mirror, live)).single().children.single() as PickerNode.Leaf
        assertSame(live, only.value)
    }
}
