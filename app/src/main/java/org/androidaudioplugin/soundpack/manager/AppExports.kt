package org.androidaudioplugin.soundpack.manager

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.ParcelFileDescriptor
import org.androidaudioplugin.soundpack.*
import org.androidaudioplugin.soundpack.host.UniversalFolderProvider
import org.androidaudioplugin.soundpack.sdk.*
import org.androidaudioplugin.soundpack.sdk.SoundpackProvider.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** Prototype access handler for an app exporting a standalone document via SAF.
 * The grant authorizes one copy. Neither the URI nor a remote account is part of the catalog. */
internal class AppExports(private val context: Context) {
    private val prefs = context.getSharedPreferences("app-exports", Context.MODE_PRIVATE)
    private val root get() = File(context.noBackupFilesDir, "app-exports")
    private val namespace = "org.androidaudioplugin.exports"

    fun import(name: String, type: ResourceType, open: () -> InputStream, progress: (Long) -> Unit): String {
        require(PackPath.isValidName(name) && SoundpackV2.path(name) == name && '?' !in name && '#' !in name)
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(PackPath.extension(name))
        require(type.formatMatches(name, mime)) { "Choose a file matching " + type.label }
        val digest = MessageDigest.getInstance("SHA-256")
        val header = JSONObject().put("name", name).put("kind", type.id).put("tags", JSONArray(type.usage.sorted()))
        digest.update(header.toString().toByteArray())
        root.mkdirs()
        val temp = File.createTempFile(".import", ".part", root)
        try {
            var total = 0L
            open().use { source ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        total += count
                        progress(total)
                    }
                }
            }
            require(total > 0) { "Empty export" }
            val id = namespace + "." + digest.digest().joinToString("") { "%02x".format(it) }
            val file = File(root, id)
            synchronized(lock) {
                check(temp.renameTo(file)) { "Cannot store export" }
                check(prefs.edit().putString(id, header.put("size", total).toString()).commit())
            }
            notifyChanged()
            return id
        } finally { temp.delete() }
    }

    fun remove(id: String) {
        synchronized(lock) {
            if (!prefs.contains(id)) return
            check(prefs.edit().remove(id).commit())
            File(root, id).delete()
        }
        notifyChanged()
    }

    private fun notifyChanged() {
        val authority = SoundpackV2.authority(context.packageName)
        context.contentResolver.notifyChange(Uri.parse("content://$authority/packs"), null)
    }

    fun all() = prefs.all.keys.mapNotNull(::pack)
    fun pack(id: String): PublishedPack? {
        val json = JSONObject(prefs.getString(id, null) ?: return null)
        val name = json.getString("name")
        val tags = json.getJSONArray("tags")
        val entry = PublishedEntry(name, listOf(json.getString("kind")), List(tags.length()) { tags.getString(it) }.toSet())
        val file = FileRecord(name, json.getLong("size"), 0)
        val record = PackRecord(id, name, "1", "app-export", false, fileCount = 1, totalBytes = file.size)
        return object : PublishedPack(record, namespace, readers = listOf(MetadataProvider.filename, MetadataProvider.sf2Presets)) {
            override fun entries() = sequenceOf(entry)
            override fun entry(path: String) = entry.takeIf { name == path }
            override fun files() = sequenceOf(file)
            override fun file(path: String) = file.takeIf { name == path }
            override fun openFile(path: String) = AssetFileDescriptor(
                ParcelFileDescriptor.open(File(root, id), ParcelFileDescriptor.MODE_READ_ONLY), 0, file.size)
        }
    }

    private companion object { val lock = Any() }
}

class ManagerProvider : UniversalFolderProvider() {
    private val exports by lazy { AppExports(requireNotNull(context)) }
    override fun collections() = super.collections() + exports.all()
    override fun collection(id: String) = exports.pack(id) ?: super.collection(id)
}
