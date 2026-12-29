package org.androidaudioplugin.soundpack.sdk

import android.content.*
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.system.Os
import android.system.OsConstants
import android.util.LruCache
import org.androidaudioplugin.soundpack.*
import org.androidaudioplugin.soundpack.SoundpackV2 as V2
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Read-only V2 endpoint. Implementations publish local snapshots and refresh them off the query path. */
abstract class UniversalSoundpackProvider : ContentProvider() {
    protected lateinit var root: Uri
        private set
    protected abstract fun collections(): List<PublishedPack>
    protected open fun collection(id: String) = collections().firstOrNull { it.record.id == id }
    protected open fun resourceTypes() = SoundpackKind.BUILT_IN.map(ResourceType::from)
    protected open fun rescan(id: String?) {}
    protected open fun capabilities(info: Bundle) {}
    protected fun changed() = context?.contentResolver?.notifyChange(root.buildUpon().appendPath(V2.PACKS).build(), null)

    override fun attachInfo(context: Context, info: ProviderInfo) {
        require(info.authority == V2.authority(context.packageName, !info.exported))
        root = Uri.Builder().scheme("content").authority(info.authority).build()
        super.attachInfo(context, info)
    }

    override fun onCreate() = true
    final override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = when (method) {
        SoundpackContract.METHOD_INFO -> Bundle().apply {
            putInt(SoundpackContract.KEY_PROTOCOL_VERSION, V2.VERSION)
            capabilities(this)
        }
        SoundpackContract.METHOD_RESCAN -> Bundle().also { rescan(arg) }
        else -> super.call(method, arg, extras)
    }

    private fun Uri.filter() = EntryQuery(
        getQueryParameter("type"), getQueryParameters("usage").toSet(),
        getQueryParameters("extension").toSet(), getQueryParameters("mime").toSet(),
        getQueryParameter("path"), getQueryParameter("limit")?.toInt() ?: 100,
        getQueryParameter("offset")?.toInt() ?: 0
    )

    private fun strings(values: Collection<String>) = JSONArray(values).toString()

    final override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                             selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val segments = uri.pathSegments
        val cursor = when (segments) {
            listOf(V2.TYPES) -> MatrixCursor(V2.typeColumns).apply {
                resourceTypes().forEach { addRow(arrayOf<Any?>(it.id, it.label, it.description,
                    strings(it.patterns), strings(it.mimeTypes), strings(it.usage))) }
            }
            listOf(V2.PACKS) -> MatrixCursor(V2.packColumns).apply {
                collections().forEach { pack ->
                    val r = pack.record
                    addRow(arrayOf<Any?>(r.id, r.label, r.revision, r.source, if (r.live) 1 else 0,
                        r.fileCount, r.totalBytes, r.summary, r.license, pack.namespace, pack.state))
                }
            }
            else -> {
                require(segments.size == 3 && segments.first() == V2.PACKS &&
                    SoundpackContract.isValidPackId(segments[1])) { "Unknown route" }
                val pack = requireNotNull(collection(segments[1])) { "Unknown pack" }
                checkValid(pack)
                queryPack(uri, segments.last(), pack)
            }
        }
        cursor.setNotificationUri(requireNotNull(context).contentResolver, uri)
        return cursor
    }

    private fun queryPack(uri: Uri, route: String, pack: PublishedPack): MatrixCursor = when (route) {
        V2.ENTRIES -> MatrixCursor(V2.entryColumns).apply {
            val query = uri.filter()
            val type = query.type?.let { id -> resourceTypes().firstOrNull { it.id == id } }
            if (pack.state != V2.UNAVAILABLE) pack.page(query, type).forEach { entry ->
                val data = fast(pack, entry)
                addRow(arrayOf<Any?>(entry.path, entry.label, entry.group, strings(entry.scopes),
                    data.toString(), strings(entry.kinds), PackPath.extension(entry.path), entry.mime, strings(entry.usage)))
            }
        }
        V2.FILES -> MatrixCursor(SoundpackContract.Files.COLUMNS).apply {
            if (pack.state != V2.UNAVAILABLE) pack.files().forEach {
                addRow(arrayOf<Any?>(V2.path(it.path), it.size, it.lastModified))
            }
        }
        V2.PROVIDERS -> MatrixCursor(V2.providerColumns).apply {
            pack.metadata.values.forEach {
                addRow(arrayOf<Any?>(it.name, if (it is MetadataProvider.Fast) V2.FAST else V2.SLOW))
            }
        }
        V2.METADATA -> MatrixCursor(V2.metadataColumns).apply {
            val path = V2.path(requireNotNull(uri.getQueryParameter("path")))
            val name = requireNotNull(uri.getQueryParameter("name"))
            val entry = if (pack.state != V2.UNAVAILABLE) pack.entry(path) else null
            val reader = pack.metadata[name]
            val result = when {
                entry == null || reader == null -> Details(V2.UNAVAILABLE)
                reader is MetadataProvider.Fast -> Details(V2.READY, fast(pack, entry, name).toString())
                reader is MetadataProvider.Slow -> slow(pack, entry, reader, uri)
                else -> error("Unknown reader")
            }
            addRow(arrayOf<Any?>(result.state, result.json))
        }
        else -> throw IllegalArgumentException("Unknown route")
    }

    private data class Version(val id: String, val generation: String)
    private data class Key(val version: Version, val path: String, val name: String)
    private data class Details(val state: String, val json: String? = null)
    private fun version(pack: PublishedPack) = Version(pack.record.id, pack.generation)
    private val invalid = ConcurrentHashMap<Version, String>()
    private val results = object : LruCache<Key, Details>(4 * 1024 * 1024) {
        override fun sizeOf(key: Key, value: Details) = 128 + 2 * (key.path.length + (value.json?.length ?: 0))
    }
    private val pending = mutableMapOf<Key, MutableSet<Uri>>()
    private val workers = ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS, ArrayBlockingQueue(64)).apply {
        allowCoreThreadTimeOut(true)
    }

    private fun checkValid(pack: PublishedPack) {
        invalid[version(pack)]?.let { throw IllegalStateException(it) }
    }

    private fun equalJson(a: Any, b: Any): Boolean = when {
        a is JSONObject && b is JSONObject -> a.length() == b.length() &&
            a.keys().asSequence().all { b.has(it) && equalJson(a.get(it), b.get(it)) }
        a is JSONArray && b is JSONArray -> a.length() == b.length() &&
            (0 until a.length()).all { equalJson(a.get(it), b.get(it)) }
        a is Number && b is Number -> a.toString().toBigDecimal().compareTo(b.toString().toBigDecimal()) == 0
        else -> a == b
    }

    private fun merge(pack: PublishedPack, entry: PublishedEntry, values: Map<String, JSONObject>): JSONObject {
        val merged = JSONObject()
        val owners = mutableMapOf<String, String>()
        for ((name, data) in values) for (field in data.keys()) {
            val value = data.get(field)
            if (merged.has(field) && !equalJson(merged.get(field), value)) {
                val reason = "Contradictory $field for ${entry.path} from ${owners[field]} and $name"
                invalid[version(pack)] = reason
                throw IllegalStateException(reason)
            }
            owners[field] = name
            merged.put(field, value)
        }
        return merged
    }

    private fun fastValues(pack: PublishedPack, entry: PublishedEntry) =
        pack.metadata.values.filterIsInstance<MetadataProvider.Fast>().associate { it.name to it.read(entry) }

    private fun fast(pack: PublishedPack, entry: PublishedEntry, name: String? = null): JSONObject {
        val values = fastValues(pack, entry)
        val merged = merge(pack, entry, values)
        return if (name == null) merged else values.getValue(name)
    }

    private fun slow(pack: PublishedPack, entry: PublishedEntry, reader: MetadataProvider.Slow, uri: Uri): Details {
        val key = Key(version(pack), entry.path, reader.name)
        synchronized(pending) {
            results.get(key)?.let { return it }
            pending[key]?.let { it.add(uri); return Details(V2.PENDING) }
            pending[key] = mutableSetOf(uri)
            try {
                workers.execute {
                    try {
                        val data = runCatching { reader.read(entry) { pack.open(entry.path) } }.getOrNull()
                        val current = collection(key.version.id) ?: return@execute
                        if (version(current) != key.version || current.state == V2.UNAVAILABLE) return@execute
                        val values = fastValues(pack, entry).toMutableMap()
                        synchronized(results) {
                            if (data != null) {
                                for (other in pack.metadata.keys) {
                                    results.get(key.copy(name = other))?.json?.let { values[other] = JSONObject(it) }
                                }
                                values[reader.name] = data
                                merge(pack, entry, values)
                            }
                            results.put(key, if (data == null) Details(V2.UNAVAILABLE) else Details(V2.READY, data.toString()))
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("SoundpackV2", "Metadata failure", e)
                        results.put(key, Details(V2.UNAVAILABLE))
                    } finally {
                        val waiting = synchronized(pending) { pending.remove(key).orEmpty() }
                        waiting.forEach { context?.contentResolver?.notifyChange(it, null) }
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                pending.remove(key)
                return Details(V2.UNAVAILABLE)
            }
        }
        return Details(V2.PENDING)
    }

    final override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read only")
        val route = SoundpackContract.route(uri.pathSegments) as? SoundpackContract.Route.File
            ?: throw FileNotFoundException("Invalid path")
        val pack = collection(route.packId) ?: throw FileNotFoundException("Unknown pack")
        checkValid(pack)
        if (!pack.record.live && pack.record.revision != route.revision) throw FileNotFoundException("Revision")
        val path = PackPath.normalize(route.path)?.takeUnless(PackPath::isHidden) ?: throw FileNotFoundException("Path")
        val afd = pack.open(path)
        try {
            val stat = Os.fstat(afd.fileDescriptor)
            if (!OsConstants.S_ISREG(stat.st_mode) || afd.startOffset !in 0..stat.st_size ||
                afd.declaredLength > stat.st_size - afd.startOffset) throw FileNotFoundException("Invalid descriptor")
            return if (afd.declaredLength >= 0) afd else AssetFileDescriptor(afd.parcelFileDescriptor,
                afd.startOffset, stat.st_size - afd.startOffset)
        } catch (e: Exception) {
            afd.close()
            throw e
        }
    }

    override fun getType(uri: Uri) = if (SoundpackContract.route(uri.pathSegments) is SoundpackContract.Route.File)
        "application/octet-stream" else null
    final override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    final override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    final override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
}
