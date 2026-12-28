package org.androidaudioplugin.soundpack.testkit

import android.content.res.AssetFileDescriptor
import android.os.ParcelFileDescriptor
import org.androidaudioplugin.soundpack.*
import org.androidaudioplugin.soundpack.SoundpackV2 as V2
import org.androidaudioplugin.soundpack.sdk.*
import org.androidaudioplugin.soundpack.sdk.SoundpackProvider.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** In-process test fixture. Declare with the private V2 authority in an instrumentation APK. */
class MixedFixtureProvider : UniversalSoundpackProvider() {
    companion object {
        const val PACK = "org.example.mixed"
        @Volatile var state = V2.LOADING
        @Volatile var generation = 0
        @Volatile var gate = CountDownLatch(1)
        val calls = AtomicInteger()
        @Volatile var instance: MixedFixtureProvider? = null
    }

    override fun onCreate(): Boolean { instance = this; return true }
    fun publish(status: String) {
        state = status
        generation++
        changed()
    }
    override fun resourceTypes() = listOf(ResourceType("beats", "Beats", patterns = listOf("*.wav"), usage = setOf("loop")))

    private val data = listOf(
        PublishedEntry("Drums/Kick.wav", listOf("beats"), setOf("one-shot", "sample")),
        PublishedEntry("Drums/Loop.wav", listOf("beats"), setOf("sample", "loop")),
        PublishedEntry("Songs/Test.wav", listOf("hostsample"))
    ).associateBy { it.path }

    fun snapshot(readers: List<MetadataProvider>): PublishedPack = object : PublishedPack(
        PackRecord(PACK, "Mixed", "3", "fixture", false), "org.example", state, readers, generation.toString()
    ) {
        override fun entry(path: String) = data[path]
        override fun entries() = data.values.asSequence()
        override fun file(path: String) = data[path]?.let { FileRecord(path, 4, 0) }
        override fun files() = data.keys.asSequence().mapNotNull(::file)
        override fun openFile(path: String): AssetFileDescriptor {
            val file = File(requireNotNull(context).cacheDir, "fixture.bin")
            file.writeText("RIFF")
            return AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, 4)
        }
    }

    override fun collections() = listOf(snapshot(listOf(
        MetadataProvider.filename,
        MetadataProvider.Slow("analysis") { _, _ ->
            calls.incrementAndGet()
            gate.await(8, TimeUnit.SECONDS)
            JSONObject().put("tempo", 120)
        },
        MetadataProvider.Slow("conflict") { _, _ -> JSONObject().put("filename", "Wrong.wav") }
    )))
}
