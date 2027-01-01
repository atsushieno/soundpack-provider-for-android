package org.androidaudioplugin.soundpack.host

import android.content.res.AssetFileDescriptor
import org.androidaudioplugin.soundpack.PackPath
import org.androidaudioplugin.soundpack.SoundpackContract
import org.androidaudioplugin.soundpack.SoundpackV2 as V2
import org.androidaudioplugin.soundpack.sdk.MetadataProvider
import org.androidaudioplugin.soundpack.sdk.PublishedEntry
import org.androidaudioplugin.soundpack.sdk.PublishedPack
import org.androidaudioplugin.soundpack.sdk.SoundpackProvider.FileRecord
import org.androidaudioplugin.soundpack.sdk.SoundpackProvider.PackRecord
import java.io.FileNotFoundException

/** The pack that the user's URIs name ([UriMapping]), made of files of other packs. It gives
 * access to nothing that [sources] do not serve already. */
internal class MappedPack private constructor(
    private val mappings: Map<String, UriMapping>, private val sources: Map<String, PublishedPack>,
    id: String, revision: String,
) : PublishedPack(
    PackRecord(id, id, revision, SoundpackContract.SOURCE_FOLDER, true), null, state(sources.values),
    listOf(MetadataProvider.filename, MetadataProvider.sf2Presets),
    revision + sources.entries.joinToString("") { "|${it.key}:${it.value.generation}:${it.value.state}" }
) {
    /** Instruments need files that have no URI of their own, such as samples. */
    private val roots = mappings.values.map { it.root to it }.distinctBy { it.first }.map { it.second }
        .filter { sources[it.sourceId]?.sharesTree == true }

    override val sharesTree get() = roots.isNotEmpty()

    private fun source(id: String) = sources[id]?.takeIf { it.state != V2.UNAVAILABLE }

    override fun entry(path: String): PublishedEntry? {
        val mapping = mappings[path] ?: return null
        val entry = source(mapping.sourceId)?.entry(mapping.path) ?: return null
        // The URI's kind first, since clients save that one.
        return entry.copy(path = path, kinds = (listOf(mapping.uri.kind) + entry.kinds).distinct(),
            label = PackPath.stem(path), group = PackPath.parent(path), scopes = emptyList())
    }

    override fun entries() = mappings.keys.sorted().asSequence().mapNotNull(::entry)

    /** The source and the file in it. Null as well when mappings with different roots lead to
     * different files: a wrong sample would be worse than a missing one. */
    private fun locate(path: String): Pair<PublishedPack, FileRecord>? {
        mappings[path]?.let { mapping ->
            val source = source(mapping.sourceId) ?: return null
            return source.file(mapping.path)?.let { source to it }
        }
        return roots.mapNotNull { root ->
            val source = source(root.sourceId) ?: return@mapNotNull null
            root.localPath(path)?.let(source::file)?.let { source to it }
        }.distinctBy { (source, file) -> source.record.id to file.path }.singleOrNull()
    }

    override fun file(path: String) = locate(path)?.second?.let { FileRecord(path, it.size, it.lastModified) }

    override fun files(): Sequence<FileRecord> {
        // One pass over each source: a lookup per file is slow for an instrument with many samples.
        val found = sortedMapOf<String, Pair<String, FileRecord>>()
        val ambiguous = hashSetOf<String>()
        for (root in roots) for (local in source(root.sourceId)?.files().orEmpty()) {
            val path = root.publishedPath(local.path)?.takeIf { it !in mappings } ?: continue
            val other = found.put(path, root.sourceId to FileRecord(path, local.size, local.lastModified))
            if (other != null) ambiguous += path
        }
        found -= ambiguous
        return (mappings.keys.mapNotNull(::file) + found.values.map { it.second }).sortedBy { it.path }.asSequence()
    }

    override fun openFile(path: String): AssetFileDescriptor {
        val (source, file) = locate(path) ?: throw FileNotFoundException(path)
        return source.open(file.path)
    }

    /** A source without the files that have a URI of their own, so that they are listed once and
     * get saved with that URI. Everything can still be opened: projects may have the old one. */
    private class Unlisted(private val source: PublishedPack, private val hidden: () -> Set<String>) : PublishedPack(
        source.record, source.namespace, source.state, source.metadata.values.toList(), source.generation) {
        override val sharesTree get() = source.sharesTree
        override fun entry(path: String) = source.entry(path)
        override fun entries(): Sequence<PublishedEntry> {
            val paths = hidden()
            return source.entries().filter { it.path !in paths }
        }
        override fun file(path: String) = source.file(path)
        override fun files() = source.files()
        override fun openFile(path: String) = source.open(path)
    }

    companion object {
        /** Null when this device has none of the packs the mappings point into. */
        fun of(id: String, mappings: List<UriMapping>, source: (String) -> PublishedPack?): MappedPack? {
            val sources = mappings.map { it.sourceId }.distinct().sorted().mapNotNull { key -> source(key)?.let { key to it } }.toMap()
            if (sources.isEmpty()) return null
            // Moves with the content and the mappings, but not with each rescan.
            val content = mappings.hashCode() * 31 + sources.map { (key, pack) -> key to pack.record.revision }.hashCode()
            return MappedPack(mappings.associateBy { it.uri.entryPath }, sources, id, Integer.toHexString(content))
        }

        fun unlisted(source: PublishedPack, hidden: () -> Set<String>): PublishedPack = Unlisted(source, hidden)

        private fun state(sources: Collection<PublishedPack>): String {
            val states = sources.map { it.state }.filter { it != V2.UNAVAILABLE }
            return when {
                states.isEmpty() -> V2.UNAVAILABLE
                V2.LOADING in states -> V2.LOADING
                V2.STALE in states -> V2.STALE
                else -> V2.READY
            }
        }
    }
}
