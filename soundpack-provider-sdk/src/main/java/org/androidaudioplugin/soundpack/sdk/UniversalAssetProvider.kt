package org.androidaudioplugin.soundpack.sdk

import android.content.ComponentName
import android.content.pm.PackageManager
import android.util.Log
import org.androidaudioplugin.soundpack.*
import org.androidaudioplugin.soundpack.SoundpackV2 as V2
import org.androidaudioplugin.soundpack.sdk.SoundpackProvider.FileRecord
import org.androidaudioplugin.soundpack.sdk.SoundpackProvider.PackRecord
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** XML-backed V2 provider. Only a declared wholeTree exposes supporting files. */
open class UniversalAssetProvider : UniversalSoundpackProvider() {
    @Suppress("DEPRECATION")
    protected open fun declarations(): List<AssetPack> {
        val app = requireNotNull(context)
        val info = app.packageManager.getProviderInfo(ComponentName(app, javaClass), PackageManager.GET_META_DATA)
        return app.resources.getXml(info.metaData.getInt(SoundpackContract.META_DATA_PACKS)).use(AssetPack::parse)
    }

    protected open fun readers(pack: AssetPack) = listOf(MetadataProvider.filename, MetadataProvider.sf2Presets)

    private val snapshots by lazy {
        val packs = declarations()
        require(packs.distinctBy { it.id }.size == packs.size)
        require(packs.all { it.namespace != null }) { "V2 asset packs require a namespace" }
        val result = ConcurrentHashMap(packs.associate { it.id to Snapshot(it, V2.LOADING) })
        thread(name = "soundpack-assets", isDaemon = true) {
            for (pack in packs) {
                result[pack.id] = try {
                    index(pack)
                } catch (e: Exception) {
                    Log.e("Soundpack", "Cannot index ${pack.id}", e)
                    Snapshot(pack, V2.UNAVAILABLE)
                }
                changed()
            }
        }
        result
    }

    override fun collections(): List<PublishedPack> = snapshots.values.sortedBy { it.record.id }
    override fun collection(id: String): PublishedPack? = snapshots[id]

    private inner class Snapshot(val pack: AssetPack, state: String,
        val resources: Map<String, FileRecord> = emptyMap(),
        val items: Map<String, PublishedEntry> = emptyMap()
    ) : PublishedPack(PackRecord(pack.id, pack.label, pack.revision, SoundpackContract.SOURCE_APK,
        false, pack.summary, pack.license, resources.size, resources.values.sumOf { it.size }),
        pack.namespace, state, readers(pack)) {
        override fun entry(path: String) = items[path]
        override fun entries() = items.values.asSequence()
        override fun file(path: String) = resources[path]
        override fun files() = resources.values.asSequence()
        override fun openFile(path: String) = requireNotNull(context).assets.openFd(pack.assetRoot + "/" + path)
    }

    private fun index(pack: AssetPack): Snapshot {
        val app = requireNotNull(context)
        val assets = app.assets
        val updated = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
        val files = sortedMapOf<String, FileRecord>()
        val entries = sortedMapOf<String, PublishedEntry>()
        val types = resourceTypes().associateBy { it.id }
        val explicit = pack.entries.associateBy { it.path }
        fun walk(parent: String, depth: Int) {
            require(depth <= PackPath.MAX_DEPTH && files.size < 65536)
            val full = if (parent.isEmpty()) pack.assetRoot else pack.assetRoot + "/" + parent
            val children = assets.list(full).orEmpty()
            if (children.isNotEmpty() || parent.isEmpty()) {
                for (name in children) if (!name.startsWith('.') && PackPath.isValidName(name))
                    walk(if (parent.isEmpty()) name else "$parent/$name", depth + 1)
                return
            }
            val path = V2.path(parent)
            val item = explicit[path]
            val pattern = pack.entryPatterns.firstOrNull { it.glob.matches(path) }
            val id = item?.kind ?: pattern?.kind ?: pack.kind
            val type = types[id]
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(PackPath.extension(path))
            if (item != null || pattern != null || (explicit.isEmpty() && pack.entryPatterns.isEmpty() &&
                    type?.formatMatches(path, mime) == true)) {
                val kind = requireNotNull(id) { "Missing identity kind for $path" }
                entries[path] = PublishedEntry(path, listOf(kind),
                    item?.usage ?: pattern?.usage ?: pack.usage ?: type?.usage ?: setOf(kind),
                    item?.label ?: PackPath.stem(path), item?.group ?: pattern?.group ?: PackPath.parent(path),
                    mime, item?.scopes ?: pattern?.scopes ?: emptyList())
            }
            if (pack.wholeTree || path in entries)
                files[path] = FileRecord(path, assets.openFd(full).use { it.length }, updated)
        }
        walk("", 0)
        require(entries.keys.containsAll(explicit.keys)) { "Missing declared entries" }
        return Snapshot(pack, V2.READY, files, entries)
    }
}
