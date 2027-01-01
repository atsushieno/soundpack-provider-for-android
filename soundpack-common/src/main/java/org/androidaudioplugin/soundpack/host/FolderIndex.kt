package org.androidaudioplugin.soundpack.host

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDoneException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.concurrent.atomic.AtomicLong
import org.androidaudioplugin.soundpack.SoundpackIdentity
import org.json.JSONArray

/** The index of linked folders: what each folder holds, as of its last scan. Providers answer
 * from here, so a folder is walked once per scan, not on every request (docs/PLAN.md §3.9).
 * The platform's SQLite only, so embedding apps pay no extra dependency. */
internal class FolderIndex private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "soundpack-folders.db", null, VERSION) {

    // A long replacement transaction must not stall a client reading the last published scan.
    init { setWriteAheadLoggingEnabled(true) }

    class FolderRow(
        val id: String,
        val treeUri: String,
        val displayName: String,
        val kinds: List<String>,
        val revision: Long,
        val scannedAt: Long,
        val scanError: String?,
        val fileCount: Int,
        val totalBytes: Long,
        /** Served from a copy in app storage, not from the folder itself. */
        val imported: Boolean,
        /** Why the last copy of an imported folder is incomplete; null when it is complete. */
        val importError: String?,
    )

    class FileRow(val path: String, val documentId: String, val size: Long, val lastModified: Long)

    class EntryRow(val kind: String, val path: String, val label: String, val groupPath: String, val metadata: String?)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE folders (
            id TEXT PRIMARY KEY,
            tree_uri TEXT NOT NULL UNIQUE,
            display_name TEXT NOT NULL,
            kinds TEXT NOT NULL,
            revision INTEGER NOT NULL DEFAULT 0,
            content_hash TEXT,
            scanned_at INTEGER NOT NULL DEFAULT 0,
            scan_error TEXT,
            file_count INTEGER NOT NULL DEFAULT 0,
            total_bytes INTEGER NOT NULL DEFAULT 0,
            imported INTEGER NOT NULL DEFAULT 0,
            import_error TEXT)""")
        db.execSQL("""CREATE TABLE files (
            folder_id TEXT NOT NULL,
            path TEXT NOT NULL,
            document_id TEXT NOT NULL,
            size INTEGER NOT NULL,
            last_modified INTEGER NOT NULL,
            PRIMARY KEY (folder_id, path))""")
        db.execSQL("""CREATE TABLE entries (
            folder_id TEXT NOT NULL,
            kind TEXT NOT NULL,
            path TEXT NOT NULL,
            label TEXT NOT NULL,
            group_path TEXT NOT NULL,
            metadata TEXT,
            PRIMARY KEY (folder_id, kind, path))""")
        db.execSQL(ENTRY_INDEX)
        db.execSQL(ENTRY_TAGS)
        db.execSQL(URI_MAPPINGS)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // The index can always be rebuilt by a rescan, but the folder list (and its grants)
        // must survive.
        if (oldVersion < 5) db.execSQL(URI_MAPPINGS)
        if (oldVersion < 4) db.execSQL(ENTRY_TAGS)
        if (oldVersion < 3) db.execSQL(ENTRY_INDEX)
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE folders ADD COLUMN imported INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE folders ADD COLUMN import_error TEXT")
        }
    }

    fun folders(): List<FolderRow> = readableDatabase.query("folders", null, null, null, null, null, "display_name, id")
        .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toFolder()) } }

    private val writeCount = AtomicLong()

    /** Moves after every write from this process, so that a reader can tell that it changed
     * without a query; writes from other processes show in [stamp]. */
    val writes: Long get() = writeCount.get()

    fun folder(id: String): FolderRow? = readableDatabase.query("folders", null, "id = ?", arrayOf(id), null, null, null)
        .use { if (it.moveToFirst()) it.toFolder() else null }

    fun insertFolder(id: String, treeUri: String, displayName: String, kinds: Collection<String>, imported: Boolean) {
        writableDatabase.insertWithOnConflict("folders", null, ContentValues().apply {
            put("id", id)
            put("tree_uri", treeUri)
            put("display_name", displayName)
            put("kinds", kinds.distinct().joinToString(" "))
            put("imported", if (imported) 1 else 0)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        writeCount.incrementAndGet()
    }

    fun setImported(id: String, imported: Boolean) {
        writableDatabase.update("folders", ContentValues().apply {
            put("imported", if (imported) 1 else 0)
            putNull("import_error")
        }, "id = ?", arrayOf(id))
        writeCount.incrementAndGet()
    }

    fun setImportError(id: String, error: String?) {
        writableDatabase.update("folders", ContentValues().apply { if (error == null) putNull("import_error") else put("import_error", error) },
            "id = ?", arrayOf(id))
    }

    fun setKinds(id: String, kinds: Collection<String>) {
        writableDatabase.update("folders", ContentValues().apply { put("kinds", kinds.distinct().joinToString(" ")) }, "id = ?", arrayOf(id))
        writeCount.incrementAndGet()
    }

    fun deleteFolder(id: String) {
        writableDatabase.transaction {
            delete("entries", "folder_id = ?", arrayOf(id))
            delete("files", "folder_id = ?", arrayOf(id))
            delete("entry_tags", "folder_id = ?", arrayOf(id))
            delete("folders", "id = ?", arrayOf(id))
        }
        writeCount.incrementAndGet()
    }

    fun contentHash(id: String): String? =
        readableDatabase.rawQuery("SELECT content_hash FROM folders WHERE id = ?", arrayOf(id))
            .use { if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null }

    /** Replaces a folder's files and entries with a new scan, in one transaction, so readers
     * never see half a scan. The revision moves only when the content changed. */
    fun replaceContent(id: String, displayName: String, files: List<FileRow>, entries: List<EntryRow>, contentHash: String, scannedAt: Long) =
        writableDatabase.transaction {
            // Removed while it was being scanned: write nothing.
            if (folder(id) == null)
                return@transaction false
            val changed = contentHash(id) != contentHash
            delete("entries", "folder_id = ?", arrayOf(id))
            delete("files", "folder_id = ?", arrayOf(id))
            val fileStatement = compileStatement("INSERT INTO files (folder_id, path, document_id, size, last_modified) VALUES (?, ?, ?, ?, ?)")
            for (file in files) {
                fileStatement.clearBindings()
                fileStatement.bindString(1, id)
                fileStatement.bindString(2, file.path)
                fileStatement.bindString(3, file.documentId)
                fileStatement.bindLong(4, file.size)
                fileStatement.bindLong(5, file.lastModified)
                fileStatement.executeInsert()
            }
            val entryStatement = compileStatement("INSERT INTO entries (folder_id, kind, path, label, group_path, metadata) VALUES (?, ?, ?, ?, ?, ?)")
            for (entry in entries) {
                entryStatement.clearBindings()
                entryStatement.bindString(1, id)
                entryStatement.bindString(2, entry.kind)
                entryStatement.bindString(3, entry.path)
                entryStatement.bindString(4, entry.label)
                entryStatement.bindString(5, entry.groupPath)
                if (entry.metadata == null) entryStatement.bindNull(6) else entryStatement.bindString(6, entry.metadata)
                entryStatement.executeInsert()
            }
            execSQL("UPDATE folders SET display_name = ?, content_hash = ?, scanned_at = ?, scan_error = NULL, " +
                "file_count = ?, total_bytes = ?, revision = revision + ? WHERE id = ?",
                arrayOf<Any>(displayName, contentHash, scannedAt, files.size, files.sumOf { it.size }, if (changed) 1 else 0, id))
            changed
        }.also { writeCount.incrementAndGet() }

    fun setScanError(id: String, error: String, scannedAt: Long) {
        writableDatabase.update("folders", ContentValues().apply {
            put("scan_error", error)
            put("scanned_at", scannedAt)
        }, "id = ?", arrayOf(id))
        writeCount.incrementAndGet()
    }

    fun files(folderId: String): List<FileRow> =
        readableDatabase.query("files", null, "folder_id = ?", arrayOf(folderId), null, null, "path").use { cursor ->
            buildList { while (cursor.moveToNext()) add(FileRow(cursor.getString(1), cursor.getString(2), cursor.getLong(3), cursor.getLong(4))) }
        }

    fun file(folderId: String, path: String): FileRow? =
        readableDatabase.query("files", null, "folder_id = ? AND path = ?", arrayOf(folderId, path), null, null, null).use {
            if (it.moveToFirst()) FileRow(it.getString(1), it.getString(2), it.getLong(3), it.getLong(4)) else null
        }

    fun entries(folderId: String, kind: String): List<EntryRow> =
        readableDatabase.query("entries", null, "folder_id = ? AND kind = ?", arrayOf(folderId, kind), null, null, "path").use { cursor ->
            buildList {
                while (cursor.moveToNext())
                    add(EntryRow(cursor.getString(1), cursor.getString(2), cursor.getString(3), cursor.getString(4),
                        if (cursor.isNull(5)) null else cursor.getString(5)))
            }
        }

    /** Changes whenever what a provider serves from the folder changes: its content (the
     * revision, which also moves with its kinds), import mode or availability. Null when the
     * folder is gone. Read without a cursor, so it is cheap on the file-open path. */
    fun stamp(folderId: String): Long? = try {
        DatabaseUtils.longForQuery(readableDatabase,
            "SELECT revision * 4 + imported * 2 + (scan_error IS NULL) FROM folders WHERE id = ?", arrayOf(folderId))
    } catch (_: SQLiteDoneException) {
        null
    }

    // Overrides belong to the registration, not the scan that last populated entries.
    class PathRow(val path: String, val kinds: Set<String>,
                  val added: Set<String> = emptySet(), val removed: Set<String> = emptySet()) {
        fun usage(inherited: Set<String>) =
            if (added.isEmpty() && removed.isEmpty()) inherited else (inherited - removed) + added
    }

    fun setTags(id: String, path: String, added: Set<String>, removed: Set<String>) {
        writableDatabase.transaction {
            check(DatabaseUtils.longForQuery(this,
                "SELECT EXISTS(SELECT 1 FROM entries WHERE folder_id=? AND path=?)", arrayOf(id, path)) == 1L) {
                "This entry is no longer available."
            }
            if (added.isEmpty() && removed.isEmpty()) {
                delete("entry_tags", "folder_id=? AND path=?", arrayOf(id, path))
            } else {
                replaceOrThrow("entry_tags", null, ContentValues().apply {
                    put("folder_id", id)
                    put("path", path)
                    put("added", JSONArray(added).toString())
                    put("removed", JSONArray(removed).toString())
                })
            }
        }
    }

    fun mappings(): List<UriMapping> = readableDatabase.query("uri_mappings",
        arrayOf("kind", "pack_id", "entry_path", "source_id", "path", "size"), null, null, null, null, "pack_id, entry_path").use { c ->
        buildList {
            while (c.moveToNext()) add(UriMapping(SoundpackIdentity(c.getString(0), c.getString(1), c.getString(2)),
                c.getString(3), c.getString(4), if (c.isNull(5)) null else c.getLong(5)))
        }
    }

    fun updateMappings(put: Collection<UriMapping>, remove: Collection<UriMapping>) = writableDatabase.transaction {
        for (mapping in remove)
            delete("uri_mappings", "pack_id=? AND entry_path=?", arrayOf(mapping.uri.packId, mapping.uri.entryPath))
        for (mapping in put) replaceOrThrow("uri_mappings", null, ContentValues().apply {
            put("pack_id", mapping.uri.packId)
            put("entry_path", mapping.uri.entryPath)
            put("kind", mapping.uri.kind)
            put("source_id", mapping.sourceId)
            put("path", mapping.path)
            put("size", mapping.size)
        })
    }

    private fun Cursor.tags(column: Int): Set<String> {
        if (isNull(column)) return emptySet()
        val tags = JSONArray(getString(column))
        return buildSet { for (i in 0 until tags.length()) add(tags.getString(i)) }
    }

    // Close each cursor before yielding. A client may stop consuming at any row.
    fun paths(id: String, exact: String? = null): Sequence<PathRow> = sequence {
        var last = ""
        do {
            val comparison = if (exact == null) ">" else "="
            val rows = readableDatabase.rawQuery(
                "SELECT e.path, group_concat(e.kind, ' '), t.added, t.removed FROM entries e " +
                    "LEFT JOIN entry_tags t ON t.folder_id=e.folder_id AND t.path=e.path " +
                    "WHERE e.folder_id=? AND e.path $comparison ? GROUP BY e.path ORDER BY e.path LIMIT 128",
                arrayOf(id, exact ?: last)
            ).use { c -> buildList {
                while (c.moveToNext()) add(PathRow(c.getString(0), c.getString(1).split(' ').toSet(), c.tags(2), c.tags(3)))
            } }
            yieldAll(rows)
            if (rows.isEmpty()) break
            last = rows.last().path
        } while (exact == null && rows.size == 128)
    }

    /** Total size of the files a provider of [kind] serves from [folderId]: all files, or only
     * the entries for an entries-only kind. */
    fun entryStats(folderId: String, kind: String): Pair<Int, Long> =
        readableDatabase.rawQuery("SELECT COUNT(*), COALESCE(SUM(f.size), 0) FROM entries e JOIN files f " +
            "ON f.folder_id = e.folder_id AND f.path = e.path WHERE e.folder_id = ? AND e.kind = ?", arrayOf(folderId, kind))
            .use { it.moveToFirst(); it.getInt(0) to it.getLong(1) }

    private fun Cursor.toFolder() = FolderRow(
        id = getString(getColumnIndexOrThrow("id")),
        treeUri = getString(getColumnIndexOrThrow("tree_uri")),
        displayName = getString(getColumnIndexOrThrow("display_name")),
        kinds = getString(getColumnIndexOrThrow("kinds")).split(' ').filter { it.isNotEmpty() },
        revision = getLong(getColumnIndexOrThrow("revision")),
        scannedAt = getLong(getColumnIndexOrThrow("scanned_at")),
        scanError = getColumnIndexOrThrow("scan_error").let { if (isNull(it)) null else getString(it) },
        fileCount = getInt(getColumnIndexOrThrow("file_count")),
        totalBytes = getLong(getColumnIndexOrThrow("total_bytes")),
        imported = getInt(getColumnIndexOrThrow("imported")) != 0,
        importError = getColumnIndexOrThrow("import_error").let { if (isNull(it)) null else getString(it) },
    )

    private inline fun <T> SQLiteDatabase.transaction(block: SQLiteDatabase.() -> T): T {
        beginTransaction()
        try {
            return block().also { setTransactionSuccessful() }
        } finally {
            endTransaction()
        }
    }

    companion object {
        private const val ENTRY_INDEX = "CREATE INDEX entries_by_path ON entries(folder_id, path, kind)"
        private const val ENTRY_TAGS = """CREATE TABLE entry_tags (
            folder_id TEXT NOT NULL, path TEXT NOT NULL, added TEXT NOT NULL, removed TEXT NOT NULL,
            PRIMARY KEY (folder_id, path))"""
        // Not tied to the folders table: a URI outlives the folder, until the user removes it.
        private const val URI_MAPPINGS = """CREATE TABLE uri_mappings (
            pack_id TEXT NOT NULL, entry_path TEXT NOT NULL, kind TEXT NOT NULL,
            source_id TEXT NOT NULL, path TEXT NOT NULL, size INTEGER,
            PRIMARY KEY (pack_id, entry_path))"""
        private const val VERSION = 5

        @Volatile
        private var instance: FolderIndex? = null

        fun get(context: Context): FolderIndex =
            instance ?: synchronized(this) { instance ?: FolderIndex(context).also { instance = it } }
    }
}
