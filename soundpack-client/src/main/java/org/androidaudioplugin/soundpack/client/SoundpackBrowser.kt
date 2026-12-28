package org.androidaudioplugin.soundpack.client

import android.content.*
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import org.androidaudioplugin.soundpack.*
import org.androidaudioplugin.soundpack.SoundpackV2 as V2
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Universal Kotlin client. Blocking functions belong on an IO thread. Source failures stay local. */
class SoundpackBrowser(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver

    data class Source(val endpoint: SoundpackClient.Endpoint, val legacy: SoundpackKind? = null) {
        val authority get() = endpoint.authority
        internal fun uri(vararg paths: String) = endpoint.uri(paths.toList())
    }
    data class Collection(val source: Source, val pack: SoundpackClient.Pack, val namespace: String?, val state: String)
    data class Item(val collection: Collection, val entry: SoundpackClient.Entry, val kinds: List<String>,
                    val usage: Set<String>, val mime: String?) {
        val identity get() = SoundpackIdentity(kinds.first(), entry.pack.id, entry.path,
            entry.pack.revision.takeUnless { entry.pack.live }, collection.source.authority)
    }
    data class MetadataType(val name: String, val speed: String)
    data class Details(val state: String, val metadata: String?)
    data class Update<T>(val source: Source, val value: T?, val failure: Exception?)

    @Suppress("DEPRECATION")
    fun sources(extraKinds: List<SoundpackKind> = emptyList()): List<Source> {
        val pm = app.packageManager
        val local = V2.authority(app.packageName, true)
        val infos = listOfNotNull(pm.resolveContentProvider(local, PackageManager.GET_META_DATA)
            ?.takeIf { it.packageName == app.packageName && !it.exported }) +
            pm.queryIntentContentProviders(Intent(V2.ACTION), PackageManager.GET_META_DATA)
                .mapNotNull { it.providerInfo }.filter { it.exported && it.authority == V2.authority(it.packageName) }
        val universal = infos.map { Source(SoundpackClient.Endpoint(it.authority, it.packageName, !it.exported)) }
        // A publisher can explicitly declare V1 views of the same data. Never start their
        // eager indexers just to discard duplicate results. Independent V1 packs remain visible.
        val mirrors = infos.flatMap { info ->
            info.metaData?.getString(V2.REPLACES)
                ?.split(' ')?.map { info.packageName + ".soundpack." + it }.orEmpty()
        }.toSet()
        val kinds = (SoundpackKind.BUILT_IN + extraKinds).distinct()
        val legacy = kinds.flatMap { kind ->
            SoundpackClient(app, kind).endpoints().filter { it.authority !in mirrors && it.kindPath == null }
                .map { Source(it, kind) }
        }
        val dynamic = SoundpackClient.typesProviders(app).filter { it.first !in mirrors }.map { (authority, pkg) ->
            Source(SoundpackClient.Endpoint(authority, pkg, false), SoundpackKind.forId("dynamic"))
        }
        return (universal + legacy + dynamic).distinctBy { it.authority }
    }

    fun info(source: Source): Bundle {
        require(source.legacy == null)
        return requireNotNull(resolver.call(source.uri(), SoundpackContract.METHOD_INFO, null, null)).also {
            require(it.getInt(SoundpackContract.KEY_PROTOCOL_VERSION) == V2.VERSION) { "Unsupported provider version" }
        }
    }

    private fun <T> read(uri: Uri, row: Cursor.() -> T): List<T> =
        resolver.query(uri, null, null, null, null)?.use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.row()) }
        } ?: throw IOException("No result from ${uri.authority}")

    private fun Cursor.text(name: String): String = requireNotNull(getString(getColumnIndexOrThrow(name)))
    private fun Cursor.optional(name: String): String? = getColumnIndex(name).takeIf { it >= 0 && !isNull(it) }?.let(::getString)
    private fun Cursor.list(name: String) = JSONArray(text(name)).let { json -> List(json.length()) { json.getString(it) } }
    private fun dynamic(source: Source) = source.legacy != null && source.endpoint.kindPath == null &&
        SoundpackContract.Types.matchesAuthority(source.authority)

    fun types(source: Source): List<ResourceType> {
        if (dynamic(source)) return SoundpackTypes.read(app, source.authority).map(ResourceType::from)
        source.legacy?.let { return listOf(ResourceType.from(it)) }
        return read(source.uri(V2.TYPES)) {
            ResourceType(text("type_id"), text("label"), text("description"), list("file_patterns"),
                list("mime_types").toSet(), list("usage_tags").toSet())
        }
    }

    fun packs(source: Source): List<Collection> {
        if (dynamic(source)) return SoundpackTypes.read(app, source.authority).flatMap {
            packs(Source(source.endpoint.copy(kindPath = it.id), it))
        }
        source.legacy?.let { kind ->
            return SoundpackClient(app, kind).packsOf(source.endpoint).map { Collection(source, it, null, V2.READY) }
        }
        info(source)
        return read(source.uri(V2.PACKS)) {
            val pack = SoundpackClient.Pack(source.endpoint, text("pack_id"), text("label"), text("revision"),
                text("source"), text("live") == "1", optional("file_count")?.toInt(), optional("total_bytes")?.toLong(),
                optional("summary"), optional("license"))
            require(SoundpackContract.isValidPackId(pack.id) && SoundpackContract.isValidRevision(pack.revision))
            val namespace = optional("namespace")
            require(namespace == null || V2.validNamespace(namespace, pack.id))
            val state = text("catalog_state")
            require(state in setOf(V2.READY, V2.LOADING, V2.STALE, V2.UNAVAILABLE))
            Collection(source, pack, namespace, state)
        }
    }

    fun entries(collection: Collection, query: EntryQuery = EntryQuery()): List<Item> {
        val source = collection.source
        val pack = collection.pack
        source.legacy?.let { kind ->
            val type = ResourceType.from(kind)
            val tags = setOf(kind.id)
            return SoundpackClient(app, kind).entries(pack).asSequence().mapNotNull { e ->
                val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(PackPath.extension(e.path))
                if (query.matches(e.path, mime, tags, type)) Item(collection, e, listOf(kind.id), tags, mime) else null
            }.drop(query.offset).take(query.limit).toList()
        }
        val uri = source.uri(V2.PACKS, pack.id, V2.ENTRIES).buildUpon().apply {
            query.type?.let { appendQueryParameter("type", it) }
            query.path?.let { appendQueryParameter("path", it) }
            query.usage.forEach { appendQueryParameter("usage", it) }
            query.mimeTypes.forEach { appendQueryParameter("mime", it) }
            query.extensions.forEach { appendQueryParameter("extension", it) }
            appendQueryParameter("limit", query.limit.toString())
            appendQueryParameter("offset", query.offset.toString())
        }.build()
        return read(uri) {
            val entry = SoundpackClient.Entry(pack, V2.path(text("entry_path")), text("label"),
                text("group_path"), list("scopes"), optional("metadata"))
            val kinds = list("identity_kinds")
            require(kinds.isNotEmpty() && kinds.all(SoundpackKind::isValidId))
            Item(collection, entry, kinds, list("usage_tags").toSet(), optional("mime_type"))
        }
    }

    fun metadataProviders(collection: Collection): List<MetadataType> {
        val source = collection.source
        if (source.legacy != null) return buildList {
            add(MetadataType(V2.FILENAME, V2.FAST))
            if (source.legacy == SoundpackKind.SF2) add(MetadataType(V2.PRESETS, V2.SLOW))
        }
        return read(source.uri(V2.PACKS, collection.pack.id, V2.PROVIDERS)) {
            MetadataType(text("name"), text("speed"))
        }.also { list ->
            require(list.any { it.speed == V2.FAST } && list.all { it.name.isNotBlank() && it.speed in setOf(V2.FAST,V2.SLOW) }
                && list.distinctBy { it.name }.size == list.size) { "Invalid metadata provider list" }
        }
    }

    fun metadataUri(item: Item, name: String): Uri = item.collection.source.uri(V2.PACKS, item.entry.pack.id, V2.METADATA)
        .buildUpon().appendQueryParameter("path", item.entry.path).appendQueryParameter("name", name).build()

    fun metadata(item: Item, name: String): Details {
        val source = item.collection.source
        if (source.legacy != null) {
            val json = when (name) {
                V2.FILENAME -> JSONObject().put("filename", PackPath.fileName(item.entry.path)).toString()
                V2.PRESETS -> item.entry.metadata.takeIf { source.legacy == SoundpackKind.SF2 }
                else -> null
            }
            return Details(if (json == null) V2.UNAVAILABLE else V2.READY, json)
        }
        return read(metadataUri(item, name)) { Details(text("details_state"), optional("metadata")) }.single()
    }

    fun metadataFlow(item: Item, name: String): Flow<Details> =
        changes(metadataUri(item, name), false).map { metadata(item, name) }.flowOn(Dispatchers.IO)

    fun resolve(identity: SoundpackIdentity): Item {
        val kind = SoundpackKind.forId(identity.kind)
        val candidates = sources(listOf(kind)).sortedBy { when {
            it.authority == identity.via -> 0
            it.endpoint.local -> 1
            it.legacy == null -> 2
            else -> 3
        } }
        val loading = mutableListOf<Collection>()
        var cause: Exception? = null
        for (source in candidates) {
            if (source.legacy != null && source.legacy != kind && !dynamic(source)) continue
            try {
                for (collection in packs(source)) {
                    val pack = collection.pack
                    if (pack.id != identity.packId || collection.state == V2.UNAVAILABLE) continue
                    if (!pack.live && identity.revision != null && identity.revision != pack.revision) continue
                    val item = entries(collection, EntryQuery(path = identity.entryPath, limit = 1)).singleOrNull()
                    if (item != null && item.entry.path == identity.entryPath && identity.kind in item.kinds) return item
                    if (!pack.live && collection.state == V2.LOADING) loading += collection
                }
            } catch (e: Exception) { cause = e }
        }
        // A newly started APK may still be publishing its first page. Retry only the
        // exact immutable entry, after trying every already available alternative.
        if (loading.isNotEmpty()) {
            val changes = java.util.concurrent.Semaphore(0)
            val observer = object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) = changes.release()
            }
            try {
                for (collection in loading) resolver.registerContentObserver(collection.source.uri(V2.PACKS), false, observer)
                val deadline = android.os.SystemClock.elapsedRealtime() + 1000
                do {
                    for (collection in loading) try {
                        val item = entries(collection, EntryQuery(path = identity.entryPath, limit = 1)).singleOrNull()
                        if (item != null && item.entry.path == identity.entryPath && identity.kind in item.kinds) return item
                    } catch (e: Exception) { cause = e }
                    val left = deadline - android.os.SystemClock.elapsedRealtime()
                } while (left > 0 && changes.tryAcquire(left, java.util.concurrent.TimeUnit.MILLISECONDS))
            } catch (e: SecurityException) { cause = e }
            finally { resolver.unregisterContentObserver(observer) }
        }
        throw SoundpackUnavailableException(identity, cause)
    }

    fun open(identity: SoundpackIdentity) = open(resolve(identity))
    fun open(item: Item) = PackSession(SoundpackClient(app, SoundpackKind.forId(item.kinds.first())),
        item.entry.pack, item.entry.path)

    private fun changes(uri: Uri, descendants: Boolean): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) { trySend(Unit) }
        }
        resolver.registerContentObserver(uri, descendants, observer)
        trySend(Unit)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.conflate()

    private fun packages(): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { trySend(Unit) }
        }
        val filter = IntentFilter().apply {
            addDataScheme("package")
            listOf(Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED, Intent.ACTION_PACKAGE_REMOVED,
                Intent.ACTION_PACKAGE_CHANGED).forEach(::addAction)
        }
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(receiver, filter)
        trySend(Unit)
        awaitClose { app.unregisterReceiver(receiver) }
    }.conflate()

    /** Each source gets an independent worker and refreshes replace just that source's rows. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun <T> observe(load: (Source) -> T): Flow<List<Update<T>>> = packages().flatMapLatest {
        val sources = sources()
        channelFlow {
            val updates = mutableMapOf<Source, Update<T>>()
            send(emptyList())
            for (source in sources) launch(Dispatchers.IO) {
                fun publish(update: Update<T>) = synchronized(updates) {
                    updates[source] = update
                    trySend(sources.mapNotNull(updates::get))
                }
                try {
                    val base = source.uri(if (dynamic(source)) V2.TYPES else V2.PACKS)
                    val events = if (source.legacy == null) merge(changes(base, false),
                        changes(source.uri(V2.TYPES), false)).conflate() else changes(base, true)
                    events.collect {
                        try { publish(Update(source, load(source), null)) }
                        catch (e: Exception) { currentCoroutineContext().ensureActive(); publish(Update(source, null, e)) }
                    }
                } catch (e: Exception) { currentCoroutineContext().ensureActive(); publish(Update(source, null, e)) }
            }
        }
    }.conflate().flowOn(Dispatchers.IO)
}
