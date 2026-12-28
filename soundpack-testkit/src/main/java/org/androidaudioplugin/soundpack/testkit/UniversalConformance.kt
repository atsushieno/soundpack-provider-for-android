package org.androidaudioplugin.soundpack.testkit

import android.content.Context
import android.net.Uri
import org.androidaudioplugin.soundpack.*
import org.androidaudioplugin.soundpack.SoundpackV2 as V2
import org.json.JSONArray
import org.json.JSONObject

/** Read-only checks for any V2 implementation. Supply a known ready pack and a path outside its scope. */
class UniversalConformance(context: Context, authority: String) {
    private val resolver = context.contentResolver
    private val root = Uri.Builder().scheme("content").authority(authority).build()

    fun assertConforms(id: String, deniedPath: String) {
        val info = resolver.call(root, SoundpackContract.METHOD_INFO, null, null)
        check(info?.getInt(SoundpackContract.KEY_PROTOCOL_VERSION) == V2.VERSION)
        fun rows(uri: Uri, columns: Array<String>, read: (android.database.Cursor) -> Unit) {
            requireNotNull(resolver.query(uri, null, null, null, null)).use { c ->
                columns.forEach { c.getColumnIndexOrThrow(it) }
                while (c.moveToNext()) read(c)
            }
        }
        val packs = Uri.withAppendedPath(root, V2.PACKS)
        val pack = Uri.withAppendedPath(packs, id)
        rows(Uri.withAppendedPath(root, V2.TYPES), V2.typeColumns) {}
        var revision: String? = null
        rows(packs, V2.packColumns) { c ->
            if (c.getString(c.getColumnIndexOrThrow("pack_id")) == id) {
                check(c.getString(c.getColumnIndexOrThrow("catalog_state")) == V2.READY)
                revision = c.getString(c.getColumnIndexOrThrow("revision"))
            }
        }
        val rev = requireNotNull(revision)
        val names = mutableSetOf<String>()
        var fast = false
        rows(Uri.withAppendedPath(pack, V2.PROVIDERS), V2.providerColumns) { c ->
            val name = c.getString(c.getColumnIndexOrThrow("name"))
            check(name.isNotBlank() && names.add(name))
            when (c.getString(c.getColumnIndexOrThrow("speed"))) {
                V2.FAST -> fast = true
                V2.SLOW -> Unit
                else -> error("Invalid reader speed")
            }
        }
        check(fast)
        val entries = Uri.withAppendedPath(pack, V2.ENTRIES)
        var path: String? = null
        rows(entries.buildUpon().appendQueryParameter("limit", "1").build(), V2.entryColumns) { c ->
            check(path == null)
            path = V2.path(c.getString(c.getColumnIndexOrThrow("entry_path")))
            check(JSONArray(c.getString(c.getColumnIndexOrThrow("identity_kinds"))).length() > 0)
            JSONObject(c.getString(c.getColumnIndexOrThrow("metadata")))
        }
        val first = requireNotNull(path)
        var count = 0
        rows(entries.buildUpon().appendQueryParameter("path", first).build(), V2.entryColumns) { c ->
            check(c.getString(c.getColumnIndexOrThrow("entry_path")) == first)
            count++
        }
        check(count == 1)
        fun file(name: String) = root.buildUpon().apply {
            SoundpackContract.fileSegments(id, rev, name).forEach(::appendPath)
        }.build()
        requireNotNull(resolver.openAssetFileDescriptor(file(first), "r")).use { check(it.declaredLength >= 0) }
        for (name in listOf(deniedPath, ".hidden", "../escape"))
            check(runCatching { resolver.openAssetFileDescriptor(file(name), "r")?.use { true } }.getOrNull() != true)
    }
}
