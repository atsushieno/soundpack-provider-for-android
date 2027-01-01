package org.androidaudioplugin.soundpack.manager

import android.content.Context
import org.androidaudioplugin.soundpack.*
import org.androidaudioplugin.soundpack.client.SoundpackBrowser
import org.androidaudioplugin.soundpack.client.SoundpackClient
import org.androidaudioplugin.soundpack.host.FolderRegistry
import org.androidaudioplugin.soundpack.host.UriMapping

/** The URIs the user gave to files in linked folders and to copied files. Reads the files as
 * other apps see them, from this app's own provider. Everything here blocks. */
internal class LocalUris(context: Context, private val registry: FolderRegistry) {
    private val browser = SoundpackBrowser(context)
    private val client = SoundpackClient(context, SoundpackKind.SFZ)
    private val exports = AppExports(context)
    private val authority = SoundpackV2.authority(context.packageName)

    /** A file that can have a URI. */
    data class Target(val sourceId: String, val path: String, val kind: String)

    /** [folder] is the linked folder that has the file, and [problem] why the URI does not work
     * now; null when it does. */
    data class Row(val mapping: UriMapping, val folder: String?, val problem: String?)

    /** A mapping to save, and the one it replaces. */
    data class Change(val old: UriMapping?, val new: UriMapping)

    /** Folder or file name of a pack this app has; null for one it does not have. */
    fun sourceLabel(id: String): String? = registry.folder(id)?.displayName ?: exports.pack(id)?.record?.label

    private fun packs() = browser.packs(browser.sources().single { it.authority == authority })

    private fun entries(pack: SoundpackBrowser.Collection): List<SoundpackBrowser.Item> = buildList {
        do {
            val page = browser.entries(pack, EntryQuery(limit = PAGE, offset = size))
            addAll(page)
        } while (page.size == PAGE)
    }

    private fun sizes(pack: SoundpackBrowser.Collection) = client.files(pack.pack).associate { it.path to it.size }

    fun owns(uri: SoundpackIdentity) = uri.via == authority

    /** The file and mapping behind an entry of this app. */
    fun target(uri: SoundpackIdentity): Pair<Target, UriMapping?> {
        val mapping = if (exports.pack(uri.packId) != null) null else registry.uriMapping(uri)
        return Target(mapping?.sourceId ?: uri.packId, mapping?.path ?: uri.entryPath, uri.kind) to mapping
    }

    fun rows(): List<Row> {
        val mappings = registry.uriMappings()
        if (mappings.isEmpty()) return emptyList()
        val packs = packs().associateBy { it.pack.id }
        val folders = registry.folders().associate { it.id to it.displayName }
        return mappings.groupBy { it.uri.packId }.flatMap { (id, mappings) ->
            val conflict = sourceLabel(id)
            val available = if (conflict != null) emptySet() else packs[id]?.let(::entries).orEmpty().mapTo(HashSet()) { it.entry.path }
            mappings.map { Row(it, folders[it.sourceId], when {
                conflict != null -> "$conflict has the same pack ID"
                it.uri.entryPath in available -> null
                else -> "File not found"
            }) }
        }
    }

    /** A URI to start from: what the other URIs of the folder imply, or one with its name. */
    fun suggest(target: Target): SoundpackIdentity {
        registry.uriMappings().filter { it.sourceId == target.sourceId && sourceLabel(it.uri.packId) == null }.forEach { mapping ->
            mapping.publishedPath(target.path)?.let { return SoundpackIdentity(target.kind, mapping.uri.packId, it) }
        }
        val label = sourceLabel(target.sourceId).orEmpty().let { if (registry.folder(target.sourceId) != null) it else PackPath.stem(it) }
        val id = label.replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-', '.', '_').take(100)
        return SoundpackIdentity(target.kind, id.ifEmpty { "my-sounds" }, target.path)
    }

    /** Throws IllegalArgumentException, with a message for the user, when [text] cannot be used. */
    fun draft(text: String, target: Target): UriMapping =
        UriMapping(UriMapping.parseUri(text), target.sourceId, target.path).also { mapping ->
            sourceLabel(mapping.uri.packId)?.let {
                throw IllegalArgumentException("${mapping.uri.packId} is the ID of $it on this device. Use another pack ID.")
            }
        }

    /** What else can follow the change from [old] to [new]: for a new URI, the files around it that
     * have none, and for an edited one, the other URIs of its pack. */
    fun others(old: UriMapping?, new: UriMapping): List<Change> {
        val mappings = registry.uriMappings()
        val candidates = if (old != null) {
            if (old.key == new.key || PackPath.extension(old.path) != PackPath.extension(new.path)) return emptyList()
            // From the old URIs, not from the files, whose names the user may not have kept.
            val move = new.copy(path = old.uri.entryPath)
            mappings.filter { it.uri.packId == old.uri.packId && it.key != old.key }.mapNotNull { other ->
                move.publishedPath(other.uri.entryPath)?.let {
                    Change(other, other.copy(uri = other.uri.copy(packId = new.uri.packId, entryPath = it)))
                }
            }.filter { it.new.key != it.old?.key }
        } else packs().filter { it.pack.id == new.sourceId }.flatMap(::entries).filter { it.entry.path != new.path }.mapNotNull { item ->
            new.publishedPath(item.entry.path)?.let {
                Change(null, UriMapping(SoundpackIdentity(item.kinds.first(), new.uri.packId, it), new.sourceId, item.entry.path))
            }
        }
        val changing = (candidates.mapNotNull { it.old } + listOfNotNull(old)).mapTo(HashSet()) { it.key }
        val kept = mappings.map { it.key }.filterTo(HashSet()) { it !in changing } + new.key
        return candidates.filter { it.new.key !in kept }
    }

    fun save(change: Change, others: List<Change>) {
        val changes = others + change
        val removed = changes.mapNotNullTo(HashSet()) { it.old?.key }
        val added = changes.mapTo(HashSet()) { it.new.key }
        registry.uriMappings().firstOrNull { it.key in added && it.key !in removed }?.let {
            throw IllegalArgumentException("${it.path} already has the URI ${it.uri.format()}")
        }
        registry.updateUriMappings(withSizes(changes.map { it.new }), changes.mapNotNull { it.old })
    }

    fun remove(mappings: List<UriMapping>) = registry.updateUriMappings(emptyList(), mappings)

    private fun withSizes(mappings: List<UriMapping>): List<UriMapping> {
        val packs = packs().associateBy { it.pack.id }
        return mappings.groupBy { it.sourceId }.flatMap { (id, rows) ->
            val sizes = packs[id]?.let { runCatching { sizes(it) }.getOrNull() }.orEmpty()
            rows.map { it.copy(size = sizes[it.path] ?: it.size) }
        }
    }

    /** Points URIs whose file is missing to where it is now. Returns how many were found. */
    fun findMissing(): Int {
        val (missing, working) = rows().filter { sourceLabel(it.mapping.uri.packId) == null }.partition { it.problem != null }
        if (missing.isEmpty()) return 0
        val files = packs().filter { sourceLabel(it.pack.id) != null }.flatMap { pack ->
            val sizes = sizes(pack)
            entries(pack).map { UriMapping.LocalFile(pack.pack.id, it.entry.path, sizes[it.entry.path]) }
        }
        val found = UriMapping.find(missing.map { it.mapping }, working.map { it.mapping }, files)
        if (found.isNotEmpty()) registry.updateUriMappings(found)
        return found.size
    }

    fun export(): String = UriMapping.encode(registry.uriMappings())

    /** Adds the URIs of an exported file and looks for their files. A URI that works here already is
     * replaced only when the file says where else its content is on this device. Returns a summary. */
    fun import(text: String): String {
        val (skipped, usable) = UriMapping.decode(text).partition { sourceLabel(it.uri.packId) != null }
        val working = rows().filter { it.problem == null }.mapTo(HashSet()) { it.mapping.key }
        val packs = packs().associateBy { it.pack.id }
        fun here(mapping: UriMapping) = sourceLabel(mapping.sourceId) != null && packs[mapping.sourceId]?.let {
            browser.entries(it, EntryQuery(path = mapping.path, limit = 1)).isNotEmpty()
        } == true
        registry.updateUriMappings(usable.filter { it.key !in working || here(it) })
        findMissing()
        val keys = usable.mapTo(HashSet()) { it.key }
        val missing = rows().count { it.mapping.key in keys && it.problem != null }
        return listOfNotNull(
            "Imported ${count(usable.size)}.",
            if (missing > 0) "${files(missing)} not found. Add the folder, then tap Find missing files." else null,
            if (skipped.isNotEmpty()) "Skipped ${count(skipped.size)} of folders you already have." else null,
        ).joinToString(" ")
    }

    companion object {
        private const val PAGE = 1000
        fun count(uris: Int) = if (uris == 1) "1 URI" else "$uris URIs"
        fun files(files: Int) = if (files == 1) "1 file was" else "$files files were"
    }
}

/** What a URI is found by. The kind is not part of it. */
internal val UriMapping.key get() = uri.packId to uri.entryPath
