package org.androidaudioplugin.soundpack.host

import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
import android.os.Bundle
import org.androidaudioplugin.soundpack.*
import org.androidaudioplugin.soundpack.SoundpackV2 as V2
import org.androidaudioplugin.soundpack.sdk.*
import org.androidaudioplugin.soundpack.sdk.SoundpackProvider.FileRecord
import org.androidaudioplugin.soundpack.sdk.SoundpackProvider.PackRecord
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

/** The same registry backs both the legacy views and this mixed, paged endpoint. */
open class UniversalFolderProvider : UniversalSoundpackProvider() {
    private val registry by lazy { FolderRegistry.get(requireNotNull(context)) }
    private val index by lazy { FolderIndex.get(requireNotNull(context)) }
    private val opener by lazy { FolderOpener(requireNotNull(context)) }
    private val failed = ConcurrentHashMap<Pair<String, String>, String>()

    @Suppress("DEPRECATION")
    override fun capabilities(info: Bundle) {
        val meta = context?.packageManager?.resolveContentProvider(root.authority!!, PackageManager.GET_META_DATA)?.metaData
        for (key in listOf(V2.Panel.SERVICE, V2.Panel.ACTIVITY))
            meta?.getString(key)?.let { info.putString(key, it) }
    }

    override fun resourceTypes() = registry.servedKinds().map(registry.types::definition)
    override fun rescan(id: String?) = registry.rescanInBackground(id)
    override fun collections(): List<PublishedPack> {
        registry.ensureScannedOnce()
        return index.folders().map(::snapshot)
    }

    override fun collection(id: String): PublishedPack? {
        registry.ensureScannedOnce()
        return index.folder(id)?.let(::snapshot)
    }

    private fun snapshot(row: FolderIndex.FolderRow): PublishedPack {
        val id = row.id
        val partial = registry.partial[id]
        val kinds = row.kinds.mapNotNull(registry::kind)
        val rules = kinds.associate { it.id to registry.types.assignment(id, it) }
        val whole = kinds.any { it.readScope == SoundpackKind.ReadScope.WHOLE_TREE }
        val status = when {
            partial != null -> V2.LOADING
            row.scanError != null && !row.imported -> V2.UNAVAILABLE
            row.revision == 0L -> V2.LOADING
            registry.stale(id) -> V2.STALE
            else -> V2.READY
        }
        val record = PackRecord(id, row.displayName, row.revision.toString(), SoundpackContract.SOURCE_FOLDER, true,
            fileCount = row.fileCount.takeIf { whole }, totalBytes = row.totalBytes.takeIf { whole })
        val readers = listOf(MetadataProvider.filename, MetadataProvider.sf2Presets)
        return object : PublishedPack(record, null, status, readers, "${row.revision}:${row.scannedAt}") {
            private fun visible(path: String) = failed[id to path] != generation
            private fun published(entry: FolderIndex.PathRow): PublishedEntry? {
                val path = entry.path
                val ids = rules.keys.filter { it in entry.kinds }
                if (ids.isEmpty() || !visible(path)) return null
                return PublishedEntry(path, SoundpackKind.identityKinds(ids, path), entry.usage(ids.flatMap { rules.getValue(it).usage }.toSet()))
            }
            override fun entry(path: String): PublishedEntry? {
                val entry = partial?.entries?.get(path)?.let { FolderIndex.PathRow(path, it) }
                    ?: index.paths(id, path).firstOrNull() ?: return null
                return published(entry)
            }
            override fun entries() = (partial?.entries?.asSequence()?.map { FolderIndex.PathRow(it.key, it.value) }
                ?: index.paths(id)).mapNotNull(::published)

            private fun lookup(path: String) = partial?.files?.get(path) ?: index.file(id, path)
            private fun FolderIndex.FileRow.record() = FileRecord(path, size, lastModified)
            override fun file(path: String): FileRecord? =
                if (!visible(path) || !whole && entry(path) == null) null else lookup(path)?.record()
            override fun files() = if (whole) (partial?.files?.values?.asSequence() ?: index.files(id).asSequence())
                .filter { visible(it.path) }.map { it.record() }
            else entries().mapNotNull { lookup(it.path)?.record() }

            override fun openFile(path: String): AssetFileDescriptor {
                val file = lookup(path) ?: throw FileNotFoundException(path)
                try {
                    return opener.open(row, file)
                } catch (e: Exception) {
                    failed[id to path] = generation
                    registry.rescanInBackground(id)
                    changed()
                    throw FileNotFoundException("Source unavailable: $path").apply { initCause(e) }
                }
            }
        }
    }
}
