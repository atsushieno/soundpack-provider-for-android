package org.androidaudioplugin.soundpack.testkit

import android.content.res.AssetFileDescriptor
import android.os.ParcelFileDescriptor
import org.androidaudioplugin.soundpack.SoundpackKind
import org.androidaudioplugin.soundpack.sdk.SoundpackProvider
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Independent V1 endpoint in the same app as the mixed V2 test provider. */
class LegacyFixtureProvider : SoundpackProvider(SoundpackKind.HOST_SAMPLE) {
    companion object {
        @Volatile var started = CountDownLatch(1)
        @Volatile var paused = CountDownLatch(0)
    }

    override fun packs(): List<PackRecord> {
        started.countDown()
        paused.await(8, TimeUnit.SECONDS)
        return listOf(PackRecord("org.example.original", "Original", "1", "apk", false))
    }

    override fun entries(pack: PackRecord) = listOf(EntryRecord("Song.wav", "Song", ""))
    override fun files(pack: PackRecord) = listOf(FileRecord("Song.wav", 4, 0))
    override fun openPackFile(pack: PackRecord, path: String): AssetFileDescriptor {
        val file = File(requireNotNull(context).cacheDir, "legacy.wav").apply { writeText("RIFF") }
        return AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, 4)
    }
}
