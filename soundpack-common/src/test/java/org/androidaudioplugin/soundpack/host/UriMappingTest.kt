package org.androidaudioplugin.soundpack.host

import android.content.res.AssetFileDescriptor
import org.androidaudioplugin.soundpack.SoundpackV2
import org.androidaudioplugin.soundpack.host.UriMapping.LocalFile
import org.androidaudioplugin.soundpack.sdk.PublishedEntry
import org.androidaudioplugin.soundpack.sdk.PublishedPack
import org.androidaudioplugin.soundpack.sdk.SoundpackProvider.FileRecord
import org.androidaudioplugin.soundpack.sdk.SoundpackProvider.PackRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException

class UriMappingTest {
    private fun mapping(uri: String, path: String, source: String = "saf-1", size: Long? = null) =
        UriMapping(UriMapping.parseUri("commons-soundpack://$uri"), source, path, size)

    private class Opened(val path: String) : FileNotFoundException(path)

    private class Source(id: String, val paths: List<String>, override val sharesTree: Boolean = true,
                         state: String = SoundpackV2.READY, revision: String = "1") :
        PublishedPack(PackRecord(id, id, revision, "folder", true), null, state) {
        private val sounds = paths.filter { it.endsWith(".sfz") || it.endsWith(".sf2") }
        override fun entry(path: String) = path.takeIf { it in sounds }
            ?.let { PublishedEntry(it, listOf(it.substringAfterLast('.')), setOf("strings"), mime = null) }
        override fun entries() = sounds.sorted().asSequence().mapNotNull(::entry)
        override fun file(path: String) = path.takeIf { it in if (sharesTree) paths else sounds }?.let { FileRecord(it, it.length.toLong(), 0) }
        override fun files() = paths.asSequence().mapNotNull(::file)
        override fun openFile(path: String): AssetFileDescriptor = throw Opened(path)
    }

    private fun pack(mappings: List<UriMapping>, vararg sources: Source) =
        MappedPack.of(mappings.first().uri.packId, mappings) { id -> sources.firstOrNull { it.record.id == id } }

    private fun opened(pack: PublishedPack, path: String) = assertThrows(Opened::class.java) { pack.open(path) }.path

    @Test
    fun filesKeepTheirPlaceAroundTheMappedOne() {
        val extracted = mapping("sfz/org.vpo/Strings/violin.sfz", "Downloads/VPO-3.2/Strings/violin.sfz")
        assertEquals("Downloads/VPO-3.2/Samples/a.wav", extracted.localPath("Samples/a.wav"))
        assertEquals("Strings/cello.sfz", extracted.publishedPath("Downloads/VPO-3.2/Strings/cello.sfz"))
        assertNull(extracted.publishedPath("Downloads/Other/a.wav"))
        assertNull(extracted.publishedPath("Downloads/VPO-3.2"))

        // The file name can differ, and the URI can have directories the folder does not.
        val renamed = mapping("sfz/org.vpo/v3/Strings/violin.sfz", "Strings/Violin (1).sfz")
        assertEquals("Samples/a.wav", renamed.localPath("v3/Samples/a.wav"))
        assertEquals("v3/Samples/a.wav", renamed.publishedPath("Samples/a.wav"))
        assertNull(renamed.localPath("Samples/a.wav"))
    }

    @Test
    fun uriIsValidated() {
        val copied = UriMapping.parseUri(" commons-soundpack://sf2/org.piano/Grand%20Piano.sf2?rev=3&via=some.app ")
        assertEquals("commons-soundpack://sf2/org.piano/Grand%20Piano.sf2", copied.format())
        for (bad in listOf("https://example.org/a.sf2", "commons-soundpack://sf2/org.piano", "commons-soundpack://sf2/org piano/a.sf2", ""))
            assertThrows(bad, IllegalArgumentException::class.java) { UriMapping.parseUri(bad) }
        assertThrows(IllegalArgumentException::class.java) { mapping("sf2/org.piano/Piano", "Piano.sf2") }
        assertThrows(IllegalArgumentException::class.java) { mapping("sf2/org.piano/.Piano.sf2", "Piano.sf2") }
        assertThrows(IllegalArgumentException::class.java) { mapping("sf2/org.piano/Piano.sf2", "../Piano.sf2") }
    }

    @Test
    fun exportsAndImports() {
        val mappings = listOf(mapping("sf2/org.piano/Grand%20Piano.sf2", "Download/グランド.sf2", size = 5_000_000_000),
            mapping("sfz/org.vpo/Strings/violin.sfz", "VPO/Strings/violin.sfz", "saf-2"))
        assertEquals(mappings, UriMapping.decode(UriMapping.encode(mappings)))
        assertEquals(emptyList<UriMapping>(), UriMapping.decode(UriMapping.encode(emptyList())))

        val text = UriMapping.encode(mappings)
        for (bad in listOf("", "[]", "{}", text.replace("\"version\": 1", "\"version\": 2"), text.replace("VPO/", "../"),
            text.replace("sfz/org.vpo/Strings/violin.sfz", "sf2/org.piano/Grand%20Piano.sf2"), UriMapping.encode(mappings + mappings)))
            assertThrows(bad, IllegalArgumentException::class.java) { UriMapping.decode(bad) }
    }

    @Test
    fun findsFilesElsewhere() {
        val violin = mapping("sfz/org.vpo/Strings/violin.sfz", "VPO/Strings/violin.sfz", "saf-old", 10)
        val files = listOf(LocalFile("saf-1", "Backup/violin.sfz", 10), LocalFile("saf-1", "VPO-4/Strings/violin.sfz", 10),
            LocalFile("saf-1", "Strings/violin.sfz", 11))
        assertEquals(listOf(violin.copy(sourceId = "saf-1", path = "VPO-4/Strings/violin.sfz")), UriMapping.find(listOf(violin), emptyList(), files))
        // Two equally good files, or only ones of another size: the user has to choose.
        assertTrue(UriMapping.find(listOf(violin), emptyList(), files + LocalFile("saf-2", "B/Strings/violin.sfz", 10)).isEmpty())
        assertTrue(UriMapping.find(listOf(violin.copy(size = 12)), emptyList(), files).isEmpty())
        // Once one file of the pack is known, the others follow, whatever their size.
        val cello = mapping("sfz/org.vpo/Strings/cello.sfz", "VPO-4/Strings/cello.sfz")
        assertEquals("VPO-4/Strings/violin.sfz", UriMapping.find(listOf(violin.copy(size = 12)), listOf(cello), files).single().path)
    }

    @Test
    fun servesMappedFilesAndTheirDependencies() {
        val vpo = Source("saf-1", listOf("VPO-3.2/Samples/a.wav", "VPO-3.2/Strings/violin.sfz", "VPO-3.2/Strings/cello.sfz", "Other/secret.txt"))
        val violin = mapping("sfz.custom/org.vpo/Strings/violin.sfz", "VPO-3.2/Strings/violin.sfz")
        val pack = pack(listOf(violin), vpo)!!
        val entry = pack.entries().single()
        assertEquals("Strings/violin.sfz", entry.path)
        assertEquals("Strings", entry.group)
        assertEquals("the URI's kind comes first, so that clients save it", listOf("sfz.custom", "sfz"), entry.kinds)
        assertEquals(setOf("strings"), entry.usage)
        assertEquals("VPO-3.2/Strings/violin.sfz", opened(pack, "Strings/violin.sfz"))
        assertEquals("VPO-3.2/Samples/a.wav", opened(pack, "Samples/a.wav"))
        assertEquals(listOf("Samples/a.wav", "Strings/cello.sfz", "Strings/violin.sfz"), pack.files().map { it.path }.toList())
        assertNull(pack.file("secret.txt"))
        assertNull("a file without a URI is not an entry", pack.entry("Strings/cello.sfz"))

        assertNull("no source on this device", pack(listOf(violin)))
        val missing = pack(listOf(violin), Source("saf-1", listOf("VPO-3.2/Samples/a.wav")))!!
        assertTrue(missing.entries().none())
        assertNull(missing.file("Strings/violin.sfz"))
        val unplugged = pack(listOf(violin), Source("saf-1", vpo.paths, state = SoundpackV2.UNAVAILABLE))!!
        assertEquals(SoundpackV2.UNAVAILABLE, unplugged.state)
    }

    @Test
    fun selfContainedFilesShareNothingElse() {
        val downloads = Source("saf-1", listOf("Piano.sf2", "Private.sf2", "notes.txt"), sharesTree = false)
        val other = Source("saf-2", listOf("dl/Organ.sf2"), sharesTree = false)
        val pack = pack(listOf(mapping("sf2/org.keys/Piano.sf2", "Piano.sf2"), mapping("sf2/org.keys/Organ.sf2", "dl/Organ.sf2", "saf-2")), downloads, other)!!
        assertEquals(listOf("Organ.sf2", "Piano.sf2"), pack.files().map { it.path }.toList())
        assertNull(pack.file("Private.sf2"))
        assertEquals("dl/Organ.sf2", opened(pack, "Organ.sf2"))
    }

    @Test
    fun conflictingDependenciesAreNotGuessed() {
        val a = Source("saf-1", listOf("A/piano.sfz", "A/samples/c4.wav", "A/samples/only-a.wav"))
        val b = Source("saf-2", listOf("B/organ.sfz", "B/samples/c4.wav"))
        val pack = pack(listOf(mapping("sfz/org.keys/piano.sfz", "A/piano.sfz"), mapping("sfz/org.keys/organ.sfz", "B/organ.sfz", "saf-2")), a, b)!!
        assertNull(pack.file("samples/c4.wav"))
        assertNotNull(pack.file("samples/only-a.wav"))
        assertEquals(listOf("organ.sfz", "piano.sfz", "samples/only-a.wav"), pack.files().map { it.path }.toList())
    }

    @Test
    fun revisionFollowsContentAndMappings() {
        val violin = mapping("sfz/org.vpo/violin.sfz", "violin.sfz")
        fun revision(mappings: List<UriMapping>, revision: String = "1") =
            pack(mappings, Source("saf-1", listOf("violin.sfz"), revision = revision))!!.record.revision
        assertEquals(revision(listOf(violin)), revision(listOf(violin)))
        assertNotEquals(revision(listOf(violin)), revision(listOf(violin), "2"))
        assertNotEquals(revision(listOf(violin)), revision(listOf(violin.copy(path = "old/violin.sfz"))))
    }

    @Test
    fun mappedFilesAreListedOnce() {
        val source = MappedPack.unlisted(Source("saf-1", listOf("cello.sfz", "violin.sfz"))) { setOf("violin.sfz") }
        assertEquals(listOf("cello.sfz"), source.entries().map { it.path }.toList())
        assertNotNull("a project can have the old URI", source.entry("violin.sfz"))
        assertEquals("violin.sfz", opened(source, "violin.sfz"))
        assertFalse(source.files().none { it.path == "violin.sfz" })
    }
}
