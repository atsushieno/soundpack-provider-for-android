package org.androidaudioplugin.soundpack.manager

import androidx.test.platform.app.InstrumentationRegistry
import org.androidaudioplugin.soundpack.*
import org.androidaudioplugin.soundpack.client.SoundpackBrowser
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CancellationException

class AppExportsTest {
    @Test fun appExportAndOfflineRead() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = AppExports(context)
        val browser = SoundpackBrowser(context)
        val source = browser.sources().single { it.authority == SoundpackV2.authority(context.packageName) }
        val type = ResourceType.from(SoundpackKind.HOST_SAMPLE).copy(usage = setOf("audition"))
        val name = "Export-" + UUID.randomUUID() + ".wav"
        val bytes = "RIFF".toByteArray()
        assertThrows(CancellationException::class.java) {
            store.import(name, type, { bytes.inputStream() }) { throw CancellationException() }
        }
        assertThrows(SecurityException::class.java) {
            store.import(name, type, { throw SecurityException("Grant revoked") }) {}
        }
        assertFalse(browser.packs(source).any { it.pack.label == name })
        val id = store.import(name, type, { bytes.inputStream() }) {}
        try {
            val pack = browser.packs(source).single { it.pack.id == id }
            val item = browser.entries(pack, EntryQuery(usage = setOf("audition"))).single()
            assertEquals(name, item.entry.path)
            browser.open(item.identity).use {
                assertArrayEquals(bytes, it.openEntry().createInputStream().use { stream -> stream.readBytes() })
            }
        } finally { store.remove(id) }
        assertFalse(browser.packs(source).any { it.pack.id == id })
    }
}
