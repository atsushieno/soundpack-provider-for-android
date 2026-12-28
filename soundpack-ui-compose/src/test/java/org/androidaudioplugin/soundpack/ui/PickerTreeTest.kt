package org.androidaudioplugin.soundpack.ui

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

    @Test fun foldersPrecedeFilesAndUseThePublishedGroup() {
        val bass = item("instruments/Bass.sfz", "Keys/Lower")
        val roots = browserTree(listOf(bass, item("alpha", ""), item("kit", "drums"),
            item("lead", "Keys"), item("beta", ""), item("Click", "")))
        assertEquals(6, roots.single().count)
        assertEquals(listOf("Sounds (folder)", "drums", "Keys", "alpha", "beta", "Click"),
            visibleRows(roots, emptySet()).map { it.node.title })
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
        assertEquals(listOf("Sounds (folder)", "A", "organ", "piano", "B", "Sounds (folder)", "A"),
            updated.map { it.node.title })
        assertEquals(initial[2].node.key, updated[3].node.key)
        assertEquals(updated.size, updated.distinctBy { it.node.key }.size)
        assertEquals(listOf("test.pack", "other.pack", "other.pack/A"),
            visibleRows(roots, open + "test.pack").map { it.node.key })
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
        assertTrue(leaves.last().detail.contains("other.app.provider · 1"))

        val live = item("piano", "", live = true)
        val mirror = item("piano", "", live = true, pkg = "other.app", legacy = true)
        val only = browserTree(listOf(mirror, live)).single().children.single() as PickerNode.Leaf
        assertSame(live, only.value)
    }
}
