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
    @Test fun linkEditDisconnectAndRecover() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val uri = DocumentsContract.buildTreeDocumentUri(app.packageName + ".tree", "root")
        app.grantUriPermission(app.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        val registry = FolderRegistry.get(app)
        val browser = SoundpackBrowser(app)
        val source = browser.sources().single { it.endpoint.local }
        val type = registry.types.add("Custom", "", listOf("*.wav"), SoundpackKind.ReadScope.ENTRIES_ONLY)
        registry.types.setFilters(type.id, setOf("sample", "loop"), emptySet())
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
            assertEquals(setOf("loop", "sample"), items().first().usage)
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
