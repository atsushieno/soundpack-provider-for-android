package org.androidaudioplugin.soundpack.manager

import androidx.test.platform.app.InstrumentationRegistry
import org.androidaudioplugin.soundpack.*
import org.androidaudioplugin.soundpack.client.SoundpackBrowser
import org.androidaudioplugin.soundpack.host.FolderRegistry
import org.androidaudioplugin.soundpack.host.UriMapping
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Gives URIs to copied files, which need no system picker. Removes only its own, but looking for
 * missing files covers every URI in the Manager. */
class LocalUrisTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val registry = FolderRegistry.get(context)
    private val store = AppExports(context)
    private val uris = LocalUris(context, registry)
    private val browser = SoundpackBrowser(context)
    private val run = UUID.randomUUID().toString().take(8)
    private val files = mutableListOf<String>()

    private fun file(name: String, content: String) = store.import("$name-$run.wav",
        ResourceType.from(SoundpackKind.HOST_SAMPLE), { content.byteInputStream() }) {}.also { files += it }

    private fun mine() = registry.uriMappings().filter { run in it.uri.packId }
    private fun read(uri: SoundpackIdentity) =
        browser.open(uri).use { it.openEntry().createInputStream().use { stream -> stream.readBytes().decodeToString() } }

    @After
    fun cleanUp() {
        uris.remove(mine())
        files.forEach(store::remove)
    }

    @Test
    fun setEditExportAndImport() {
        val kick = file("Kick", "kick")
        val snare = file("Snare", "a longer snare")
        val target = LocalUris.Target(kick, "Kick-$run.wav", "hostsample")
        assertEquals("Kick-$run", uris.suggest(target).packId)
        val first = uris.draft("commons-soundpack://hostsample/org.example.$run/Drums/Kick.wav", target)
        uris.save(LocalUris.Change(null, first), emptyList())
        uris.save(LocalUris.Change(null, uris.draft("commons-soundpack://hostsample/org.example.$run/Drums/Snare.wav",
            LocalUris.Target(snare, "Snare-$run.wav", "hostsample"))), emptyList())
        assertEquals("kick", read(first.uri))
        assertEquals("the size helps to find it elsewhere", 4L, mine().first { it.sourceId == kick }.size)
        assertEquals(first.uri, uris.target(first.uri.copy(via = "any")).second?.uri)
        assertThrows(IllegalArgumentException::class.java) { uris.draft("commons-soundpack://hostsample/$kick/Kick.wav", target) }
        assertThrows(IllegalArgumentException::class.java) {
            uris.save(LocalUris.Change(null, first.copy(sourceId = snare, path = "Snare-$run.wav")), emptyList())
        }

        // Another pack ID for both.
        val old = mine().first { it.sourceId == kick }
        val renamed = uris.draft("commons-soundpack://hostsample/org.renamed.$run/Kick.wav", target)
        val others = uris.others(old, renamed)
        assertEquals(listOf("Snare.wav"), others.map { it.new.uri.entryPath })
        uris.save(LocalUris.Change(old, renamed), others)
        assertEquals(setOf("org.renamed.$run"), mine().map { it.uri.packId }.toSet())
        assertEquals("a longer snare", read(others.single().new.uri))

        // Another device has the kick under another name of its own, and no snare.
        val exported = UriMapping.encode(mine().map { it.copy(sourceId = "saf-elsewhere") })
        uris.remove(mine())
        assertTrue(runCatching { read(renamed.uri) }.isFailure)
        store.remove(snare)
        uris.import(exported)
        val rows = uris.rows().filter { run in it.mapping.uri.packId }.associateBy { it.mapping.uri.entryPath }
        assertNull(rows.getValue("Kick.wav").problem)
        assertNotNull(rows.getValue("Snare.wav").problem)
        assertEquals("kick", read(renamed.uri))

        // The URI works again once its file is there.
        val again = file("Snare", "a longer snare")
        uris.findMissing()
        assertEquals(again, mine().first { it.uri.entryPath == "Snare.wav" }.sourceId)
        assertEquals("a longer snare", read(others.single().new.uri))
    }
}
