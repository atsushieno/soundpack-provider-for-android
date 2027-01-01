package org.androidaudioplugin.soundpack.host

import android.content.*
import android.database.MatrixCursor
import android.os.*
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import androidx.test.core.app.ApplicationProvider
import org.androidaudioplugin.soundpack.*
import org.androidaudioplugin.soundpack.client.SoundpackBrowser
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.*

/** Deterministic removable-storage and delayed-listing fixture. */
class TestTree : DocumentsProvider() {
    companion object {
        @Volatile var connected = true
        @Volatile var audio = "wave"
        val waiting = CountDownLatch(1)
        val proceed = CountDownLatch(1)
    }

    override fun onCreate() = true
    override fun queryRoots(projection: Array<out String>?) = MatrixCursor(arrayOf("root_id"))
    override fun isChildDocument(parentDocumentId: String, documentId: String) = parentDocumentId == "root"
    private fun rows(projection: Array<out String>?, vararg names: String): MatrixCursor {
        if (!connected) throw FileNotFoundException("Storage removed")
        return MatrixCursor(requireNotNull(projection)).apply {
            names.forEach { name ->
                val row = newRow()
                for (column in projection) row.add(when (column) {
                    Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID -> name
                    Document.COLUMN_SIZE -> audio.length
                    Document.COLUMN_LAST_MODIFIED -> 1000L
                    Document.COLUMN_MIME_TYPE -> if (name == "root" || name == "more") Document.MIME_TYPE_DIR else "audio/wav"
                    else -> null
                })
            }
        }
    }
    override fun queryDocument(documentId: String, projection: Array<out String>?) = rows(projection, documentId)
    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): MatrixCursor {
        if (parentDocumentId == "root") return rows(projection, "one.wav", "more")
        waiting.countDown()
        proceed.await(10, TimeUnit.SECONDS)
        return rows(projection, "other.txt", "two.wav")
    }
    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (!connected) throw FileNotFoundException("Storage removed")
        val file = File.createTempFile("fixture", ".tmp", requireNotNull(context).cacheDir).apply { writeText(audio) }
        return try { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }
        finally { file.delete() }
    }
}

class FolderV2Test {
    @Test fun migrateGeneratedTagsOnlyOnce() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val prefs = app.getSharedPreferences("soundpack-resource-types", Context.MODE_PRIVATE)
        val types = ResourceTypes.get(app)
        val id = "test-tag-migration"
        val rule = "rule.$id.sf2"
        val explicit = "rule.$id.sfz"
        val row = FolderIndex.FolderRow(id, "tree", "test", listOf("sf2", "sfz"), 1, 0, null, 0, 0, false, null)
        val original = prefs.getStringSet("tags.sfz", null)
        val migrated = prefs.getBoolean("explicitUsage", false)
        try {
            prefs.edit().remove("explicitUsage")
                .putString(rule, """{"patterns":["*.sf3"],"mime":[],"tags":["sf2"]}""")
                .putString(explicit, """{"patterns":["*.sfz"],"mime":[],"tags":["sfz"]}""")
                .putStringSet("tags.sfz", setOf("sfz")).apply()
            types.migrate(listOf(row))
            val updated = types.assignment(id, SoundpackKind.SF2)
            assertTrue(updated.usage.isEmpty())
            assertEquals(listOf("*.sf3"), updated.patterns)
            assertEquals(setOf("sfz"), types.assignment(id, SoundpackKind.SFZ).usage)
            prefs.edit().remove("tags.sfz").apply()
            types.migrate(listOf(row))
            assertEquals(setOf("sfz"), types.assignment(id, SoundpackKind.SFZ).usage)
        } finally {
            prefs.edit().remove(rule).remove(explicit).putStringSet("tags.sfz", original)
                .putBoolean("explicitUsage", migrated).apply()
        }
    }

    @Test fun linkEditDisconnectAndRecover() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val uri = DocumentsContract.buildTreeDocumentUri(app.packageName + ".tree", "root")
        app.grantUriPermission(app.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        val registry = FolderRegistry.get(app)
        val browser = SoundpackBrowser(app)
        val source = browser.sources().single { it.endpoint.local }
        val type = registry.types.add("Custom", "", listOf("*.wav"), SoundpackKind.ReadScope.ENTRIES_ONLY)
        assertTrue(registry.types.definition(type).usage.isEmpty())
        val id = FolderRegistry.packIdFor(uri)
        fun pack() = browser.packs(source).single { it.pack.id == id }
        fun items() = browser.entries(pack())
        fun bytes() = browser.open(items().first()).use { it.openEntry().createInputStream().use { s -> s.readBytes().decodeToString() } }
        try {
            registry.link(uri, setOf(type))
            assertTrue(TestTree.waiting.await(4, TimeUnit.SECONDS))
            assertEquals("loading", pack().state)
            assertEquals("wave", bytes())
            TestTree.proceed.countDown()
            registry.awaitBackgroundScans()
            assertEquals(2, items().size)
            assertTrue(items().all { it.usage.isEmpty() })
            assertTrue(browser.entries(pack(), EntryQuery(usage = setOf(type.id))).isEmpty())
            assertEquals(2, browser.entries(pack(), EntryQuery(type = type.id)).size)
            registry.types.setFilters(type.id, setOf("sample", "loop"), emptySet())
            assertTrue(items().all { it.usage.isEmpty() })
            registry.applyRules(id, setOf(type))
            assertEquals(setOf("loop", "sample"), items().first().usage)
            val first = items().single { it.entry.path == "one.wav" }.identity
            val before = registry.walkCount
            assertTrue(registry.ownsEntry(first))
            assertFalse(registry.ownsEntry(first.copy(via = "another.provider")))
            val custom = setOf("sample", "one-shot")
            registry.setEntryTags(id, first.entryPath, custom)
            assertEquals(before, registry.walkCount)
            assertEquals(first, browser.resolve(first).identity)
            assertEquals(custom, browser.resolve(first).usage)
            assertEquals("more/two.wav", browser.entries(pack(),
                EntryQuery(usage = setOf("sample", "loop"))).single().entry.path)
            assertEquals(first, browser.entries(pack(), EntryQuery(usage = custom)).single().identity)
            assertEquals("wave", bytes())
            assertThrows(IllegalArgumentException::class.java) {
                registry.setEntryTags(id, "more/other.txt", custom)
            }
            registry.rescan(id)
            assertEquals(custom, browser.resolve(first).usage)
            registry.types.setFilters(type.id, setOf("sample", "loop", "drums"), emptySet())
            registry.applyRules(id, setOf(type))
            assertEquals(custom + "drums", browser.resolve(first).usage)
            registry.setEntryTags(id, first.entryPath, emptySet())
            assertTrue(browser.resolve(first).usage.isEmpty())
            registry.setEntryTags(id, first.entryPath, null)
            assertEquals(setOf("sample", "loop", "drums"), browser.resolve(first).usage)

            // A URI of the user's own: listed once, and the old identity still opens.
            val given = UriMapping.parseUri("commons-soundpack://${type.id}/org.example.test/Loops/two.wav")
            registry.updateUriMappings(listOf(UriMapping(given, id, "more/two.wav")))
            try {
                val mapped = browser.entries(browser.packs(source).single { it.pack.id == given.packId }).single()
                assertEquals(given.copy(via = source.authority), mapped.identity)
                assertEquals(listOf("one.wav"), items().map { it.entry.path })
                for (saved in listOf(given, first.copy(entryPath = "more/two.wav")))
                    browser.open(saved).use { assertEquals("wave", it.openEntry().createInputStream().use { s -> s.readBytes().decodeToString() }) }
                assertTrue("only entries are shared", runCatching { browser.open(given).openFile("Loops/other.txt") }.isFailure)
                assertTrue(registry.ownsEntry(mapped.identity))
                registry.setEntryTags(given.packId, given.entryPath, setOf("mapped"))
                assertEquals(setOf("mapped"), registry.entryTags(id, "more/two.wav").usage)
                assertEquals(setOf("mapped"), browser.resolve(given).usage)
                registry.setEntryTags(given.packId, given.entryPath, null)
                assertThrows(IllegalArgumentException::class.java) {
                    registry.updateUriMappings(listOf(UriMapping(given.copy(packId = id), id, "more/two.wav")))
                }
            } finally { registry.updateUriMappings(emptyList(), registry.uriMappings().filter { it.uri.packId == given.packId }) }
            assertEquals(2, items().size)

            // An instrument finds its samples next to it, wherever the folder is.
            val instruments = registry.types.add("Instruments", "", listOf("two.wav"), SoundpackKind.ReadScope.WHOLE_TREE)
            val instrument = UriMapping.parseUri("commons-soundpack://${instruments.id}/org.example.test/Kit/two.wav")
            try {
                registry.applyRules(id, setOf(instruments))
                registry.updateUriMappings(listOf(UriMapping(instrument, id, "more/two.wav")))
                browser.open(instrument).use { session ->
                    assertEquals("wave", session.openFile("Kit/other.txt").createInputStream().use { it.readBytes().decodeToString() })
                    assertEquals(listOf("Kit/other.txt", "Kit/two.wav"), session.files.map { it.path })
                    assertTrue("outside of the instrument's folder", runCatching { session.openFile("one.wav") }.isFailure)
                }
            } finally {
                registry.updateUriMappings(emptyList(), registry.uriMappings().filter { it.uri.packId == instrument.packId })
                registry.applyRules(id, setOf(type))
                registry.removeType(instruments.id)
            }
            assertEquals(2, items().size)

            registry.types.update(type.withPresentation(filePatterns = listOf("*")))
            val wrongTree = DocumentsContract.buildTreeDocumentUri(app.packageName + ".tree", "another")
            assertThrows(IllegalArgumentException::class.java) { registry.restoreAccess(id, wrongTree) }
            registry.restoreAccess(id, uri)
            registry.awaitBackgroundScans()
            assertEquals(2, items().size)
            assertTrue(runCatching { browser.open(items().first()).openFile("more/other.txt") }.isFailure)
            TestTree.connected = false
            assertTrue(runCatching { bytes() }.isFailure)
            registry.awaitBackgroundScans()
            assertEquals("unavailable", pack().state)
            TestTree.connected = true
            assertNull(registry.setImported(id, true).importError)
            TestTree.connected = false
            registry.rescan(id)
            assertEquals("wave", bytes())
            TestTree.connected = true
            TestTree.audio = "refreshed"
            registry.rescan(id)
            assertEquals("refreshed", bytes())
            registry.applyRules(id, setOf(type))
            assertEquals(3, items().size)
        } finally {
            TestTree.proceed.countDown()
            registry.remove(id)
            registry.removeType(type.id)
        }
    }
}
