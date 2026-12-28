package org.androidaudioplugin.soundpack.client

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.androidaudioplugin.soundpack.*
import org.androidaudioplugin.soundpack.SoundpackV2 as V2
import org.androidaudioplugin.soundpack.sdk.MetadataProvider
import org.androidaudioplugin.soundpack.testkit.MixedFixtureProvider as Fixture
import org.androidaudioplugin.soundpack.testkit.LegacyFixtureProvider as Legacy
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch

class BrowserTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val browser = SoundpackBrowser(context)

    @Test fun mixedAndSlow() = runBlocking {
        val source = browser.sources().single { it.endpoint.local && it.legacy == null }
        browser.info(source)
        val fixture = requireNotNull(Fixture.instance)
        fixture.publish(V2.LOADING)
        Fixture.gate = CountDownLatch(1)
        Fixture.calls.set(0)
        val pack = browser.packs(source).single()
        assertEquals(V2.LOADING, pack.state)
        assertEquals("beats", browser.types(source).single().id)
        val item = browser.entries(pack, EntryQuery(type = "beats", usage = setOf("sample"))).single()
        assertEquals("Drums/Loop.wav", item.entry.path)
        assertEquals(item, browser.entries(pack, EntryQuery(limit = 1, offset = 1)).single())
        assertTrue(browser.entries(pack, EntryQuery(type = "unknown")).isEmpty())
        assertEquals(0, Fixture.calls.get())
        assertEquals(V2.PENDING, browser.metadata(item, "analysis").state)
        assertEquals(V2.PENDING, browser.metadata(item, "analysis").state)
        assertEquals(V2.UNAVAILABLE, browser.metadata(item, "missing").state)
        val restored = item.identity.copy(via = "gone.example")
        browser.open(restored).use { session ->
            assertEquals(4L, session.openEntry().use { it.length })
            assertTrue(runCatching { session.openFile("unshared.wav") }.isFailure)
            assertTrue(runCatching { session.openFile("../outside") }.isFailure)
        }
        assertTrue(runCatching { browser.resolve(restored.copy(revision = "2")) }.isFailure)
        Fixture.gate.countDown()
        val result = withTimeout(5000) { browser.metadataFlow(item, "analysis").first { it.state == V2.READY } }
        assertTrue(result.metadata!!.contains("120"))
        assertEquals(1, Fixture.calls.get())
        fixture.publish(V2.UNAVAILABLE)
        assertTrue(browser.entries(pack).isEmpty())
        assertTrue(runCatching { browser.open(item).openEntry() }.isFailure)
        fixture.publish(V2.READY)
    }

    @Test fun invalidReaders() = runBlocking {
        val source = browser.sources().single { it.endpoint.local && it.legacy == null }
        browser.info(source)
        val fixture = requireNotNull(Fixture.instance)
        fixture.publish(V2.READY)
        val filename = MetadataProvider.filename
        assertTrue(runCatching { fixture.snapshot(listOf(filename, filename)) }.isFailure)
        assertTrue(runCatching { fixture.snapshot(listOf(MetadataProvider.sf2Presets)) }.isFailure)
        val item = browser.entries(browser.packs(source).single()).first()
        try {
            browser.metadata(item, "conflict")
            withTimeout(5000) {
                while (runCatching { browser.entries(item.collection) }.isSuccess) delay(20)
            }
        } finally { fixture.publish(V2.READY) }
    }

    @Test fun independentLegacySource() = runBlocking {
        val legacy = browser.sources().single { it.endpoint.local && it.legacy != null }
        val pack = browser.packs(legacy).single()
        val item = browser.entries(pack, EntryQuery(type = "hostsample")).single()
        assertTrue(item.usage.isEmpty())
        assertTrue(browser.entries(pack, EntryQuery(usage = setOf("hostsample"))).isEmpty())
        assertEquals("Song.wav", item.entry.path)
        browser.open(item.identity).use { assertEquals(4L, it.openEntry().use { afd -> afd.length }) }

        Legacy.started = CountDownLatch(1)
        Legacy.paused = CountDownLatch(1)
        val ready = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) {
            browser.observe { browser.packs(it) }.collect { updates ->
                if (updates.any { u -> u.value.orEmpty().any { it.pack.id == Fixture.PACK } }) ready.complete(Unit)
            }
        }
        try {
            assertTrue(Legacy.started.await(4, java.util.concurrent.TimeUnit.SECONDS))
            withTimeout(3000) { ready.await() }
            assertEquals(1L, Legacy.paused.count)
        } finally {
            Legacy.paused.countDown()
            job.cancelAndJoin()
        }
    }

    @Test fun installedSoundFont() = runBlocking {
        val sources = browser.sources()
        val source = sources.single { it.endpoint.packageName == "org.androidaudioplugin.soundpack.sample.sf2" }
        assertNull(source.legacy)
        val pack = withTimeout(5000) {
            browser.observe { browser.packs(it) }.first { updates ->
                updates.any { it.source == source && it.value?.singleOrNull()?.state == V2.READY }
            }.single { it.source == source }.value!!.single()
        }
        org.androidaudioplugin.soundpack.testkit.UniversalConformance(context, source.authority)
            .assertConforms(pack.pack.id, "private.txt")
        assertEquals("org.androidaudioplugin.soundpack.sample", pack.namespace)
        val item = browser.entries(pack, EntryQuery(path = "Sines.sf2")).single()
        assertEquals(setOf("instrument", "synth", "sine", "lead", "pad"), item.usage)
        val drums = browser.entries(pack, EntryQuery(type = "sf2", usage = setOf("instrument", "drums"))).single()
        assertEquals("Drums/Clicks.sf2", drums.entry.path)
        assertEquals("sf2", drums.identity.kind)
        assertFalse(item.entry.metadata!!.contains("presets"))
        assertEquals(setOf("filename", "sf2.presets"), browser.metadataProviders(pack).map { it.name }.toSet())
        browser.open(item).use { session ->
            assertTrue(session.openEntry().use { it.length > 4 })
        }
        val presets = withTimeout(5000) { browser.metadataFlow(item, "sf2.presets").first { it.state != V2.PENDING } }
        assertTrue(presets.metadata.orEmpty().contains("presets"))
    }
}
