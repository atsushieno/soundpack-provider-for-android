package org.androidaudioplugin.soundpack.sdk

import android.content.res.AssetFileDescriptor
import android.webkit.MimeTypeMap
import org.androidaudioplugin.soundpack.EntryQuery
import org.androidaudioplugin.soundpack.PackPath
import org.androidaudioplugin.soundpack.ResourceType
import org.androidaudioplugin.soundpack.Sf2Presets
import org.androidaudioplugin.soundpack.SoundpackContract
import org.androidaudioplugin.soundpack.SoundpackKind
import org.androidaudioplugin.soundpack.SoundpackV2 as V2
import org.json.JSONObject
import java.io.FileNotFoundException

data class PublishedEntry(
    val path: String,
    val kinds: List<String>,
    val usage: Set<String> = emptySet(),
    val label: String = PackPath.stem(path),
    val group: String = PackPath.parent(path),
    val mime: String? = MimeTypeMap.getSingleton().getMimeTypeFromExtension(PackPath.extension(path)),
    val scopes: List<String> = emptyList()
) {
    init {
        V2.path(path)
        require(kinds.isNotEmpty() && kinds.all(SoundpackKind::isValidId))
    }
}

/** Fast readers receive only the listing. A slow reader may open the selected resource. */
sealed class MetadataProvider(val name: String) {
    init { require(name.isNotBlank()) }
    class Fast(name: String, val read: (PublishedEntry) -> JSONObject) : MetadataProvider(name)
    class Slow(name: String, val read: (PublishedEntry, () -> AssetFileDescriptor) -> JSONObject?) : MetadataProvider(name)

    companion object {
        val filename = Fast(V2.FILENAME) { JSONObject().put("filename", PackPath.fileName(it.path)) }
        val sf2Presets = Slow(V2.PRESETS) { entry, open ->
            if ("sf2" !in entry.kinds && PackPath.extension(entry.path) !in setOf("sf2", "sf3")) null
            else AssetFileSource(open()).use { JSONObject(Sf2Presets.toJson(Sf2Presets.read(it))) }
        }
    }
}

/** Cheap snapshot of one collection. Keep lookup independent of listing and of mutable tags.
 * file() must return only approved files, including explicitly shared dependencies. */
abstract class PublishedPack(
    val record: SoundpackProvider.PackRecord,
    val namespace: String?,
    val state: String = V2.READY,
    readers: List<MetadataProvider> = listOf(MetadataProvider.filename),
    val generation: String = record.revision
) {
    val metadata = readers.associateBy { it.name }

    /** Whether files other than entries can be read, such as an instrument's samples. */
    open val sharesTree: Boolean get() = false

    init {
        require(SoundpackContract.isValidPackId(record.id) && SoundpackContract.isValidRevision(record.revision))
        require(namespace == null || V2.validNamespace(namespace, record.id))
        require(readers.size == metadata.size && readers.any { it is MetadataProvider.Fast }) {
            "Metadata provider names must be unique and at least one fast reader is required"
        }
    }

    abstract fun entry(path: String): PublishedEntry?
    /** Return entries in path order. The sequence is consumed only up to the requested page. */
    abstract fun entries(): Sequence<PublishedEntry>
    abstract fun file(path: String): SoundpackProvider.FileRecord?
    abstract fun files(): Sequence<SoundpackProvider.FileRecord>
    protected abstract fun openFile(path: String): AssetFileDescriptor

    fun open(path: String): AssetFileDescriptor {
        if (state == V2.UNAVAILABLE || file(V2.path(path)) == null) throw FileNotFoundException(path)
        return openFile(path)
    }

    fun page(query: EntryQuery, type: ResourceType?): Sequence<PublishedEntry> {
        val candidates = query.path?.let { sequenceOf(entry(it)).filterNotNull() } ?: entries()
        return candidates.filter { query.matches(it.path, it.mime, it.usage, type) }
            .drop(query.offset).take(query.limit)
    }
}
