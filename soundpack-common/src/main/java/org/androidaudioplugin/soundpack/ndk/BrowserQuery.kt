package org.androidaudioplugin.soundpack.ndk

import org.androidaudioplugin.soundpack.EntryQuery
import org.androidaudioplugin.soundpack.client.SoundpackBrowser
import org.json.JSONArray
import org.json.JSONObject

/** UTF-8 JSON keeps the C ABI independent of new columns and provider-defined fields. */
internal fun SoundpackBrowser.query(request: JSONObject): JSONArray {
    fun strings(key: String) = request.optJSONArray(key)?.let { a -> List(a.length()) { a.getString(it) }.toSet() }.orEmpty()
    fun optional(key: String) = if (request.isNull(key)) null else request.getString(key)
    val op = request.getString("op")
    val sources = sources()
    if (op == "sources") return JSONArray(sources.map {
        JSONObject().put("authority", it.authority).put("package", it.endpoint.packageName)
            .put("local", it.endpoint.local).put("version", if (it.legacy == null) 2 else 1)
    })
    val source = sources.single { it.authority == request.getString("authority") }
    if (op == "types") return JSONArray(types(source).map {
        JSONObject().put("type_id", it.id).put("label", it.label).put("description", it.description)
            .put("file_patterns", JSONArray(it.patterns)).put("usage_tags", JSONArray(it.usage))
            .put("mime_types", JSONArray(it.mimeTypes))
    })
    val packs = packs(source)
    if (op == "packs") return JSONArray(packs.map {
        JSONObject().put("pack_id", it.pack.id).put("namespace", it.namespace ?: JSONObject.NULL)
            .put("revision", it.pack.revision).put("live", it.pack.live).put("label", it.pack.label)
            .put("source", it.pack.source).put("catalog_state", it.state).put("kind", it.source.legacy?.id)
            .put("file_count", it.pack.fileCount).put("total_bytes", it.pack.totalBytes)
            .put("summary", it.pack.summary).put("license", it.pack.license)
    })
    val pack = packs.single { it.pack.id == request.getString("pack_id") &&
        (optional("kind") == null || it.source.legacy?.id == optional("kind")) }
    return when (op) {
        "metadata-providers" -> JSONArray(metadataProviders(pack).map {
            JSONObject().put("name", it.name).put("speed", it.speed)
        })
        "metadata" -> {
            val item = entries(pack, EntryQuery(path = request.getString("path"))).single()
            val result = metadata(item, request.getString("name"))
            JSONArray().put(JSONObject().put("details_state", result.state).put("metadata", result.metadata?.let(::JSONObject)))
        }
        "entries" -> {
            val query = EntryQuery(optional("type"), strings("usage"), strings("extension"), strings("mime"),
                optional("path"), request.optInt("limit", 100), request.optInt("offset", 0))
            JSONArray(entries(pack, query).map {
                JSONObject().put("identity", it.identity.format()).put("entry_path", it.entry.path)
                    .put("identity_kinds", JSONArray(it.kinds)).put("usage_tags", JSONArray(it.usage))
                    .put("label", it.entry.label).put("group_path", it.entry.groupPath).put("mime_type", it.mime)
                    .put("scopes", JSONArray(it.entry.scopes)).put("metadata", it.entry.metadata?.let(::JSONObject))
            })
        }
        else -> throw IllegalArgumentException("Unknown operation $op")
    }
}
