package org.androidaudioplugin.soundpack.host

import org.androidaudioplugin.soundpack.PackPath
import org.androidaudioplugin.soundpack.SoundpackContract
import org.androidaudioplugin.soundpack.SoundpackIdentity
import org.androidaudioplugin.soundpack.SoundpackV2 as V2
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A URI the user gave to a file on this device (docs/DESIGN.md, "Give a file its URI").
 *
 * A linked folder's own URIs contain an id made from its location, so the same download gets
 * another URI wherever it was extracted elsewhere. [uri] replaces that one: it names the
 * content, and only this mapping knows where the content is. */
data class UriMapping(
    /** Without a revision or an authority: those belong to a copy, not to the content. */
    val uri: SoundpackIdentity,
    /** The pack that has the file here, such as a linked folder's `saf-<hash>`. */
    val sourceId: String,
    /** The file's path in that pack. */
    val path: String,
    /** The file's size when it was mapped. It helps to find the file on another device. */
    val size: Long? = null,
) {
    init {
        require(uri.revision == null && uri.via == null) { "A mapped URI has no rev or via" }
        for (file in listOf(uri.entryPath, path))
            require(PackPath.normalize(file) == file && !PackPath.isHidden(file)) { "Not a usable file path: $file" }
        require(SoundpackContract.isValidPackId(sourceId)) { "Invalid pack id: $sourceId" }
        // Clients and resource types recognize formats by the file name.
        require(PackPath.extension(uri.entryPath) == PackPath.extension(path)) {
            "The URI must end with the same file extension as ${PackPath.fileName(path)}"
        }
        require(size == null || size >= 0) { "Invalid size" }
    }

    /** The directory of the URI's pack and the one of the source that correspond to each other:
     * what is left of both paths without the directories they have in common at the end.
     * `Strings/violin.sfz` for `VPO-3.2/Strings/violin.sfz` makes the pack's root `VPO-3.2`, so
     * that `../Samples/a.wav` in the instrument still leads to its sample. */
    private val roots: Pair<String, String> by lazy {
        fun directories(file: String) = PackPath.parent(file).split('/').filter { it.isNotEmpty() }
        val published = directories(uri.entryPath)
        val local = directories(path)
        val common = published.asReversed().zip(local.asReversed()).takeWhile { (a, b) -> a == b }.size
        published.dropLast(common).joinToString("/") to local.dropLast(common).joinToString("/")
    }

    /** Mappings with the same root agree on where every other file is. */
    internal val root: Root get() = Root(sourceId, roots.first, roots.second)
    internal data class Root(val sourceId: String, val published: String, val local: String)

    /** Where another file of the source is in the URI's pack; null when it is outside of it. */
    fun publishedPath(local: String): String? = rebase(local, roots.second, roots.first)

    /** Where another path of the URI's pack is in the source; null when it is outside of it. */
    fun localPath(published: String): String? = rebase(published, roots.first, roots.second)

    private fun rebase(path: String, from: String, to: String): String? {
        val rest = if (from.isEmpty()) path else if (path.startsWith("$from/")) path.substring(from.length + 1) else return null
        val result = if (to.isEmpty()) rest else "$to/$rest"
        return result.takeIf { PackPath.normalize(it) == it && !PackPath.isHidden(it) }
    }

    /** A file that mappings can point to. */
    data class LocalFile(val sourceId: String, val path: String, val size: Long?)

    companion object {
        private const val FORMAT = "soundpack-uri-mappings"
        private const val VERSION = 1

        /** The exported file: JSON with one object per URI. */
        fun encode(mappings: List<UriMapping>): String {
            val rows = JSONArray()
            for (mapping in mappings) rows.put(JSONObject().put("uri", mapping.uri.format())
                .put("pack", mapping.sourceId).put("path", mapping.path).putOpt("size", mapping.size))
            return JSONObject().put("format", FORMAT).put("version", VERSION).put("mappings", rows).toString(2)
                // Android escapes every slash, which JSON does not need and people cannot read.
                .replace("\\/", "/")
        }

        /** Reads an exported file. All of it has to be valid: throws IllegalArgumentException with
         * the reason otherwise. */
        fun decode(text: String): List<UriMapping> {
            val rows = try {
                val root = JSONObject(text)
                require(root.optString("format") == FORMAT) { "This file has no URI mappings." }
                require(root.getInt("version") == VERSION) { "This file was made by a newer version." }
                root.getJSONArray("mappings")
            } catch (e: JSONException) {
                throw IllegalArgumentException("This file has no URI mappings.", e)
            }
            return List(rows.length()) { index ->
                try {
                    val row = rows.getJSONObject(index)
                    UriMapping(parseUri(row.getString("uri")), row.getString("pack"), row.getString("path"),
                        if (row.isNull("size")) null else row.getLong("size"))
                } catch (e: Exception) {
                    throw IllegalArgumentException("URI ${index + 1} in this file is not valid: ${e.message}", e)
                }
            }.also { mappings ->
                require(mappings.distinctBy { it.uri.packId to it.uri.entryPath }.size == mappings.size) {
                    "This file has the same URI more than once."
                }
            }
        }

        /** Reads a URI as users enter it. One copied from a saved project can have a revision and
         * an authority, which are dropped. */
        fun parseUri(text: String): SoundpackIdentity =
            requireNotNull(SoundpackIdentity.parse(text.trim())) {
                "Enter a URI such as ${SoundpackContract.IDENTITY_SCHEME}://sfz/org.example.strings/Violin.sfz"
            }.copy(revision = null, via = null)

        /** Finds the files of [missing] mappings among [files]. A file is the right one when it is
         * where a [working] mapping of the same pack implies. Otherwise it needs the same name and
         * size, and the most directories in common with the URI or the old path; without exactly
         * one best file, the mapping is left out. */
        fun find(missing: List<UriMapping>, working: List<UriMapping>, files: List<LocalFile>): List<UriMapping> {
            val places = files.associateBy { it.sourceId to it.path }
            val names = files.groupBy { PackPath.fileName(it.path) }
            val neighbors = working.groupBy { it.uri.packId }.mapValues { (_, rows) -> rows.distinctBy { it.root } }
            fun common(a: String, b: String) =
                a.split('/').asReversed().zip(b.split('/').asReversed()).takeWhile { (x, y) -> x == y }.size
            return missing.mapNotNull { mapping ->
                val implied = neighbors[mapping.uri.packId].orEmpty().mapNotNull { neighbor ->
                    neighbor.localPath(mapping.uri.entryPath)?.let { places[neighbor.sourceId to it] }
                }.distinct()
                val found = implied.singleOrNull() ?: run {
                    if (implied.isNotEmpty() || mapping.size == null) return@mapNotNull null
                    val wanted = setOf(mapping.path, mapping.uri.entryPath)
                    val scores = wanted.map(PackPath::fileName).distinct().flatMap { names[it].orEmpty() }
                        .filter { it.size == mapping.size }.groupBy { file -> wanted.maxOf { common(it, file.path) } }
                    scores.maxByOrNull { it.key }?.value?.singleOrNull()
                }
                found?.takeIf { PackPath.extension(it.path) == PackPath.extension(mapping.uri.entryPath) }
                    ?.let { mapping.copy(sourceId = it.sourceId, path = it.path, size = it.size) }
            }
        }
    }
}
