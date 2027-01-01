package org.androidaudioplugin.soundpack.host

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.util.Log
import org.androidaudioplugin.soundpack.SoundpackContract
import org.androidaudioplugin.soundpack.SoundpackKind
import org.androidaudioplugin.soundpack.SoundpackIdentity
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.Executors
import org.androidaudioplugin.soundpack.PackPath
import org.androidaudioplugin.soundpack.SoundpackV2 as V2
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Manages the folders this app links and serves through [UniversalFolderProvider].
 * The Manager and apps with their own UI use the same registry.
 *
 * Methods that scan are blocking: call them off the main thread. */
class FolderRegistry private constructor(context: Context) {
    private val context: Context = context.applicationContext
    private val index = FolderIndex.get(this.context)
    private val scanner = FolderScanner(this.context.contentResolver)
    private val imports = FolderImports(this.context)
    /** The resource types, as this app's user edited them. */
    val types = ResourceTypes.get(this.context)
    private val scanLock = Any()
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "soundpack-folder-scan").apply { isDaemon = true } }
    private val startupScanDone = AtomicBoolean(false)
    /** Folders already walked in this process; the startup rescan skips them. */
    private val scannedInProcess = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    private val walks = AtomicInteger()

    data class Folder(
        /** The folder's pack id: `saf-<hash>`, derived from the folder itself (§3.7). */
        val id: String,
        val treeUri: Uri,
        val displayName: String,
        val kinds: Set<SoundpackKind>,
        val revision: Long,
        val scannedAt: Long,
        /** Why the last scan failed (grant revoked, folder gone); null when it is available. */
        val scanError: String?,
        val fileCount: Int,
        val totalBytes: Long,
        /** Imported: served from a copy in this app's storage, which follows the folder on each
         * scan. Otherwise the folder is used in place, through SAF. */
        val imported: Boolean,
        /** Why the copy of an imported folder is incomplete; its missing files are served from
         * the folder meanwhile. */
        val importError: String?,
    ) {
        /** An imported folder stays available from its copy when the folder itself is gone. */
        val available: Boolean get() = scanError == null || imported
    }

    /** How many times a folder has been walked in this process; for diagnostics and tests. */
    val walkCount: Int get() = walks.get()

    /** The built-in kinds this app declares a [FolderProvider] for, with its authority. */
    private val served: List<Pair<SoundpackKind, String>> by lazy {
        declaredProviders().mapNotNull { (authority, type) ->
            val kind = SoundpackKind.BUILT_IN.firstOrNull { it.matchesAuthority(authority) } ?: return@mapNotNull null
            if (FolderProvider::class.java.isAssignableFrom(type)) kind to authority else null
        }
    }

    /** The authority of this app's [TypesFolderProvider], which serves the types users added. */
    private val typesAuthority: String? by lazy {
        declaredProviders().firstOrNull { (authority, type) ->
            SoundpackContract.Types.matchesAuthority(authority) && TypesFolderProvider::class.java.isAssignableFrom(type)
        }?.first
    }

    private fun declaredProviders(): List<Pair<String, Class<*>>> {
        @Suppress("DEPRECATION")
        val providers = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS).providers.orEmpty()
        return providers.mapNotNull { info ->
            val authority = info.authority?.substringBefore(';') ?: return@mapNotNull null
            runCatching { Class.forName(info.name, false, context.classLoader) }.getOrNull()?.let { authority to it }
        }
    }

    private val universal by lazy {
        declaredProviders().firstOrNull { (_, type) -> UniversalFolderProvider::class.java.isAssignableFrom(type) }?.first
    }
    val shared get() = universal?.endsWith(".local") == false || served.any { !it.second.contains(".soundpack.local.") }
    internal class Partial {
        val files = ConcurrentSkipListMap<String, FolderIndex.FileRow>()
        val entries = ConcurrentSkipListMap<String, Set<String>>()
    }
    internal val partial = ConcurrentHashMap<String, Partial>()
    private val progress = ConcurrentHashMap<String, String>()
    fun progress(id: String): String? = progress[id]
    internal fun stale(id: String) = progress.containsKey(id) || id !in scannedInProcess
    private val queued = ConcurrentHashMap.newKeySet<String>()

    init {
        if (universal != null) {
            types.migrate(index.folders())
            types.observe {
                context.contentResolver.notifyChange(Uri.parse("content://$universal/types"), null)
                notifyChanged()
            }
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = rescanInBackground()
            }
            val filter = android.content.IntentFilter().apply {
                addDataScheme("file")
                addAction(Intent.ACTION_MEDIA_MOUNTED)
                addAction(Intent.ACTION_MEDIA_UNMOUNTED)
                addAction(Intent.ACTION_MEDIA_REMOVED)
            }
            if (android.os.Build.VERSION.SDK_INT >= 33)
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else context.registerReceiver(receiver, filter)
        }
    }

    /** The kinds this app serves from linked folders, as its user sees them ([types]): one per
     * declared [FolderProvider], and with a [TypesFolderProvider], every type the user added. */
    fun servedKinds(): List<SoundpackKind> =
        if (universal != null) types.all() else served.map { types.kind(it.first.id) ?: it.first }.distinct() + if (typesAuthority != null) types.added() else emptyList()

    /** A kind this app serves, by id; null for any other. */
    fun kind(id: String): SoundpackKind? = servedKinds().firstOrNull { it.id == id }

    /** After a type changed: folders linked as it are scanned again, since its file types decide
     * the entries. Blocking; call it off the main thread. */
    fun typeChanged(id: String) {
        val affected = index.folders().filter { id in it.kinds }
        affected.forEach { types.assign(it.id, requireNotNull(kind(id))) }
        rescan(affected.map { it.id })
    }

    /** Removes an added type, and stops using every folder as it. */
    fun removeType(id: String) {
        require(SoundpackKind.builtIn(id) == null) { "Cannot remove a built-in type" }
        index.folders().filter { id in it.kinds }.forEach { removeKind(it.id, types.kind(id) ?: SoundpackKind.forId(id)) }
        types.remove(id)
        notifyChanged()
    }

    fun folders(): List<Folder> = index.folders().map { it.toFolder() }

    fun folder(id: String): Folder? = index.folder(id)?.toFolder()

    /** How many entries [kind] has in the folder, as of its last scan. */
    fun entryCount(id: String, kind: SoundpackKind): Int = index.entryStats(id, kind.id).first

    /** Links [tree] for [kinds] and scans it, and with [import], copies what those kinds serve
     * into this app's storage. The user chooses the kinds first and then picks the folder (D6):
     * nothing is guessed from the folder's content. The app must hold a grant from the system
     * folder picker; it is made persistent here. Adding a folder again adds kinds to it, and
     * [import] then applies to the whole folder. */
    fun add(tree: Uri, kinds: Set<SoundpackKind>, import: Boolean = false): Folder =
        register(tree, kinds, import, false)

    fun link(tree: Uri, kinds: Set<SoundpackKind>, import: Boolean = false): Folder =
        register(tree, kinds, import, true)

    private fun register(tree: Uri, kinds: Set<SoundpackKind>, import: Boolean, background: Boolean): Folder {
        require(DocumentsContract.isTreeUri(tree)) { "Not a folder (tree) URI: $tree" }
        val served = servedKinds()
        require(kinds.isNotEmpty() && served.containsAll(kinds)) { "This app serves $served from folders; asked for $kinds" }
        context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val id = packIdFor(tree)
        val existing = index.folder(id)
        kinds.forEach { types.assign(id, requireNotNull(kind(it.id))) }
        if (existing == null)
            index.insertFolder(id, tree.toString(), DocumentsContract.getTreeDocumentId(tree).substringAfterLast('/'), kinds.map { it.id }, import)
        else {
            index.setKinds(id, existing.kinds.toSet() + kinds.map { it.id })
            if (existing.imported != import)
                setImportedRow(id, import)
        }
        if (background) rescanInBackground(id) else scan(id, legacyLink = true)
        notifyChanged()
        return requireNotNull(folder(id))
    }

    /** Changes which kinds the folder is shared as, and rescans it. */
    fun setKinds(id: String, kinds: Set<SoundpackKind>): Folder {
        require(kinds.isNotEmpty() && servedKinds().containsAll(kinds)) { "Unsupported kinds $kinds" }
        val existing = requireNotNull(index.folder(id)) { "No folder $id" }.kinds
        kinds.filter { it.id !in existing }.forEach { types.assign(id, requireNotNull(kind(it.id))) }
        index.setKinds(id, existing.filter { old -> kinds.any { it.id == old } } + kinds.map { it.id }.filter { it !in existing })
        scan(id)
        notifyChanged()
        return requireNotNull(folder(id))
    }

    fun applyRules(id: String, kinds: Set<SoundpackKind>): Folder {
        require(kinds.isNotEmpty() && servedKinds().containsAll(kinds))
        kinds.forEach { types.assign(id, requireNotNull(kind(it.id))) }
        return setKinds(id, kinds)
    }

    /** Whether a type was edited after this folder was linked as it. The folder keeps the rules it
     * was given until [applyRules]. */
    fun rulesOutdated(id: String): Boolean = universal != null && index.folder(id)?.kinds.orEmpty().any { kindId ->
        val kind = kind(kindId) ?: return@any false
        val current = types.definition(kind)
        val assigned = types.assignment(id, kind)
        assigned.patterns != current.patterns || assigned.mimeTypes != current.mimeTypes || assigned.usage != current.usage
    }

    /** Effective V2 usage tags and the defaults contributed by matching folder rules. */
    data class EntryTags(val inherited: Set<String>, val usage: Set<String>)

    /** Use the actual source of a picker selection. Another hub may publish the same pack ID. */
    fun ownsEntry(selection: SoundpackIdentity): Boolean =
        selection.via != null && selection.via == universal &&
            local(selection.packId, selection.entryPath).let { (id, path) -> index.paths(id, path).any() }

    private class Mappings(val all: List<UriMapping>) {
        val byPack = all.groupBy { it.uri.packId }
        val bySource = all.groupBy { it.sourceId }
    }
    private val mappingLock = Any()
    // Each file open looks here, so keep them in memory. Only this process edits them.
    @Volatile private var mappingCache: Mappings? = null
    private fun cachedMappings() = mappingCache ?: synchronized(mappingLock) {
        mappingCache ?: Mappings(index.mappings()).also { mappingCache = it }
    }

    /** The URIs the user gave to files, ordered by pack id and path. Blocking. */
    fun uriMappings(): List<UriMapping> = cachedMappings().all
    /** Mappings whose URIs name the pack [id]. */
    internal fun mappingsOfPack(id: String): List<UriMapping> = cachedMappings().byPack[id].orEmpty()
    /** Mappings that point into the pack [id]. */
    internal fun mappingsInto(id: String): List<UriMapping> = cachedMappings().bySource[id].orEmpty()
    internal fun mappedPackIds(): Set<String> = cachedMappings().byPack.keys

    /** The mapping a URI from this app stands for; null when the user gave it none. */
    fun uriMapping(uri: SoundpackIdentity): UriMapping? =
        if (index.folder(uri.packId) != null) null else mappingsOfPack(uri.packId).firstOrNull { it.uri.entryPath == uri.entryPath }

    /** Removes [remove], then adds [put], replacing mappings of the same URIs, all or nothing.
     * A mapping may point to a file that is not here (yet). Blocking. */
    fun updateUriMappings(put: Collection<UriMapping>, remove: Collection<UriMapping> = emptyList()) {
        for (id in put.map { it.uri.packId }.distinct())
            index.folder(id)?.let { throw IllegalArgumentException("$id already is the folder ${it.displayName}. Use another pack ID.") }
        synchronized(mappingLock) {
            index.updateMappings(put, remove)
            mappingCache = null
        }
        notifyChanged()
    }

    /** The folder and path behind an entry, which the user may have given another URI. */
    private fun local(id: String, path: String): Pair<String, String> =
        uriMapping(SoundpackIdentity(SoundpackKind.SFZ.id, id, path))?.let { it.sourceId to it.path } ?: (id to path)

    /** Read one indexed entry without touching the source file. Call off the UI thread. */
    fun entryTags(id: String, path: String): EntryTags {
        val (folder, file) = local(id, V2.path(path))
        val entry = requireNotNull(index.paths(folder, file).firstOrNull()) {
            "This entry is not available in the folder index."
        }
        val inherited = entry.kinds.mapNotNull(::kind).flatMap { types.assignment(folder, it).usage }.toSet()
        return EntryTags(inherited, entry.usage(inherited))
    }

    /** Save only additions and exclusions. Null restores inheritance, an empty set clears
     * all current tags. The entry's identity, access scope and content revision stay unchanged. */
    fun setEntryTags(id: String, path: String, usage: Set<String>?) {
        require(usage.orEmpty().none { it.isBlank() }) { "A usage tag cannot be blank." }
        val inherited = entryTags(id, path).inherited
        val desired = usage ?: inherited
        val (folder, file) = local(id, path)
        index.setTags(folder, file, desired - inherited, inherited - desired)
        notifyChanged()
    }

    /** Stops using the folder as [kind]; the folder is removed when no kind is left. */
    fun removeKind(id: String, kind: SoundpackKind) {
        val row = index.folder(id) ?: return
        val kinds = row.kinds.map { SoundpackKind.forId(it) }.toSet() - kind
        if (kinds.isEmpty())
            remove(id)
        else
            setKinds(id, kinds)
    }

    /** Switches the folder between imported (copied into this app's storage) and in place.
     * Importing copies it now, which can take long for a large folder. */
    fun setImported(id: String, imported: Boolean): Folder {
        requireNotNull(index.folder(id)) { "No folder $id" }
        setImportedRow(id, imported)
        scan(id)
        notifyChanged()
        return requireNotNull(folder(id))
    }

    private fun setImportedRow(id: String, imported: Boolean) = synchronized(scanLock) {
        index.setImported(id, imported)
        if (!imported)
            imports.delete(id)
    }

    /** Unlinks the folder, deletes its imported copy and gives its grant back. Saved
     * identities pointing into it become unavailable (or resolve through the hub, if the hub
     * has the same folder). URIs the user gave to its files are kept: they work again once the
     * folder is back, or point to another copy. */
    fun remove(id: String) {
        // Wait for a running scan, so that it cannot write files into a removed folder.
        val row = synchronized(scanLock) {
            val row = index.folder(id) ?: return
            index.deleteFolder(id)
            imports.delete(id)
            row
        }
        runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(row.treeUri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        notifyChanged()
    }

    /** Rescans one folder, or every folder. Returns the folders whose content changed. */
    fun rescan(id: String? = null): List<Folder> = rescan(if (id != null) listOf(id) else index.folders().map { it.id })

    private fun rescan(ids: List<String>): List<Folder> {
        val changed = ids.filter { scan(it) }
        notifyChanged()
        return changed.mapNotNull { folder(it) }
    }

    fun rescanInBackground(id: String? = null) {
        if (!queued.add(id.orEmpty())) return
        executor.execute {
            try { runRescan(id) } finally { queued.remove(id.orEmpty()) }
        }
    }

    private fun runRescan(id: String?) {
        try {
            rescan(id)
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Rescan failed: ${e.message}")
        }
    }

    /** The first provider query in a process rescans every folder in the background ("when the
     * host starts", §3.9); queries meanwhile answer from the existing index. */
    internal fun ensureScannedOnce() {
        if (startupScanDone.compareAndSet(false, true))
            executor.execute {
                index.folders().map { it.id }.filter { it !in scannedInProcess }.forEach {
                    try {
                        if (scan(it)) notifyChanged()
                    } catch (e: Exception) {
                        Log.w(LOG_TAG, "Startup rescan failed: ${e.message}")
                    }
                }
            }
    }

    /** Blocks until scans queued in the background so far have finished; for tests and for
     * callers that want fresh results right after linking. */
    fun awaitBackgroundScans(timeoutMillis: Long = 60_000) {
        executor.submit { }.get(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /** Calls [listener] on the main thread whenever folders or their content change, in any
     * process of this app. Close the result to stop. */
    fun observe(listener: () -> Unit): AutoCloseable {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = listener()
        }
        universal?.let { context.contentResolver.registerContentObserver(packsUri(it), true, observer) }
        served.forEach { (_, authority) -> context.contentResolver.registerContentObserver(packsUri(authority), true, observer) }
        typesAuthority?.let { authority ->
            context.contentResolver.registerContentObserver(
                Uri.Builder().scheme("content").authority(authority).appendPath(SoundpackContract.Types.PATH).build(), true, observer)
        }
        val types = types.observe { Handler(Looper.getMainLooper()).post(listener) }
        return AutoCloseable {
            context.contentResolver.unregisterContentObserver(observer)
            types.close()
        }
    }

    /** An intent for [SoundpackFolderPickerActivity]: the system picker, then linking for
     * [kinds], imported or in place. Launch on user request from a foreground activity
     * or a bound service whose visible host allows activity starts. The activity is
     * private to the folder owner. */
    fun pickFolderIntent(kinds: Set<SoundpackKind>, import: Boolean = false, initialUri: Uri? = null): Intent =
        Intent(context, SoundpackFolderPickerActivity::class.java).apply {
            putExtra(EXTRA_KINDS, kinds.map(SoundpackKind::id).toTypedArray())
            putExtra(EXTRA_IMPORT, import)
            initialUri?.let { putExtra(EXTRA_INITIAL_URI, it) }
        }

    /** Reauthorize only this tree. Preserve the original assignments and storage mode. */
    fun restoreAccessIntent(folder: Folder): Intent {
        val initial = DocumentsContract.buildDocumentUri(requireNotNull(folder.treeUri.authority),
            DocumentsContract.getTreeDocumentId(folder.treeUri))
        return pickFolderIntent(folder.kinds, folder.imported, initial).putExtra(EXTRA_RESTORE, folder.id)
    }

    fun restoreAccess(id: String, tree: Uri): Folder {
        val current = synchronized(scanLock) {
            val original = requireNotNull(folder(id)) { "This folder was unlinked." }
            require(tree == original.treeUri) { "Choose the original folder to restore access." }
            context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            original
        }
        rescanInBackground(id)
        return current
    }

    /** Offer an explicit receiver or chooser. Only the selected hub gets the tree grant. */
    fun shareWithHubIntent(id: String): Intent? {
        val folder = folder(id) ?: return null
        val intent = Intent(SoundpackContract.Hub.ACTION_SHARE_FOLDER).apply {
            // In the ClipData rather than the data, so the intent matches the hub's filter
            // without a MIME type; grants cover ClipData URIs too. PREFIX is needed (S6).
            clipData = ClipData.newRawUri(folder.displayName, folder.treeUri)
            putExtra(SoundpackContract.Hub.EXTRA_KINDS, folder.kinds.map { it.id }.toTypedArray())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        }
        @Suppress("DEPRECATION")
        val choices = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo }.filter { it.exported && it.packageName != context.packageName }
            .map { Intent(intent).setClassName(it.packageName, it.name) }
        return when (choices.size) {
            0 -> null
            1 -> choices.first()
            else -> Intent.createChooser(choices.first(), "Share folder with").apply {
                putExtra(Intent.EXTRA_INITIAL_INTENTS, choices.drop(1).toTypedArray())
            }
        }
    }

    /** Returns true when the folder's content or availability changed. */
    private fun scan(id: String, legacyLink: Boolean = false): Boolean = synchronized(scanLock) {
        val row = index.folder(id) ?: return false
        val tree = Uri.parse(row.treeUri)
        val now = System.currentTimeMillis()
        try {
            progress[id] = "Scanning…"
            val rules = row.kinds.mapNotNull { kind(it) }.associateWith {
                if (universal != null) types.assignment(id, it) else org.androidaudioplugin.soundpack.ResourceType.from(it)
            }
            val kinds = rules.map { (k, rule) -> k.withPresentation(filePatterns = rule.patterns) }
            val first = if (universal != null && row.revision == 0L) Partial().also { partial[id] = it } else null
            fun matches(k: SoundpackKind, file: FolderIndex.FileRow): Boolean {
                val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(PackPath.extension(file.path))
                return rules.getValue(k).formatMatches(file.path, mime)
            }
            notifyChanged()
            var count = 0
            val scan = scanner.scan(tree) { batch ->
                count += batch.size
                progress[id] = "Scanning · $count files"
                if (first != null) for (file in batch) {
                    first.files[file.path] = file
                    val ids = kinds.filter { matches(it, file) }.map { it.id }.toSet()
                    if (ids.isNotEmpty()) first.entries[file.path] = ids
                }
                if (first != null && (count == 1 || count % 1024 < 128)) notifyChanged()
            }.also { walks.incrementAndGet() }
            scannedInProcess += id
            val previousFiles by lazy { index.files(id).associateBy { it.path } }
            // The stored hash ends with the kinds that scan covered, with their file types.
            val previouslyScanned = index.contentHash(id)?.substringAfter('|', "")?.split(' ')?.toSet().orEmpty()
            val entries = kinds.flatMap { kind ->
                // V1's synchronous link API promised preset rows. Never invoke that reader
                // from a V2 link or refresh. Keep old rows solely for unchanged V1 files.
                if (universal != null && !(legacyLink && kind == SoundpackKind.SF2)) {
                    val old = if (kind == SoundpackKind.SF2) index.entries(id, kind.id)
                        .filter { it.metadata != null }.associateBy { it.path } else emptyMap()
                    return@flatMap scan.files.filter { matches(kind, it) }.map { file ->
                        val cached = old[file.path]?.takeIf {
                            previousFiles[file.path]?.let { it.size == file.size && it.lastModified == file.lastModified } == true
                        }
                        cached ?: FolderIndex.EntryRow(kind.id, file.path, PackPath.stem(file.path), PackPath.parent(file.path), null)
                    }
                }
                if (scanToken(kind) !in previouslyScanned)
                    return@flatMap scanner.entries(tree, kind, scan.files)
                val previous = index.entries(id, kind.id).associateBy { it.path }
                // Unchanged files keep their entry decision and metadata (SF2 presets are not reread).
                val (unchanged, changed) = scan.files.partition { file ->
                    previousFiles[file.path]?.let { it.size == file.size && it.lastModified == file.lastModified } == true
                }
                unchanged.mapNotNull { previous[it.path] } + scanner.entries(tree, kind, changed)
            }
            val mime = rules.filterValues { it.mimeTypes.isNotEmpty() }.map { (k, v) ->
                k.id + ":" + v.mimeTypes.sorted().joinToString(",")
            }.sorted().joinToString(";")
            val hash = scan.contentHash + mime + "|" + kinds.map { scanToken(it) }.sorted().joinToString(" ")
            val changed = index.replaceContent(id, scan.displayName, scan.files, entries, hash, now) || row.scanError != null
            if (row.imported && index.folder(id) != null) {
                progress[id] = "Copying · $count files"
                notifyChanged()
                val result = imports.sync(id, tree, servedFiles(kinds, scan.files, entries))
                index.setImportError(id, result.error)
                if (result.copied > 0)
                    Log.i(LOG_TAG, "Imported ${result.copied} files of ${scan.displayName}")
            }
            changed
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Cannot scan ${row.displayName}: ${e.message}")
            index.setScanError(id, e.message ?: e.javaClass.simpleName, now)
            row.scanError == null
        } finally {
            scannedInProcess += id
            partial.remove(id)
            progress.remove(id)
            notifyChanged()
        }
    }

    /** What the folder's providers serve, so what an import copies: every file when a kind
     * reads the whole tree (SFZ samples, JSFX imports), else only the entries. */
    private fun servedFiles(kinds: List<SoundpackKind>, files: List<FolderIndex.FileRow>, entries: List<FolderIndex.EntryRow>) =
        if (kinds.any { it.readScope == SoundpackKind.ReadScope.WHOLE_TREE }) files
        else entries.mapTo(HashSet()) { it.path }.let { paths -> files.filter { it.path in paths } }

    /** A kind's id with its file types and read scope: a scan with other ones decides entries
     * anew. */
    private fun scanToken(kind: SoundpackKind) =
        kind.id + ":" + Integer.toHexString((kind.filePatterns.joinToString("\n") + kind.readScope).hashCode())

    private fun notifyChanged() {
        universal?.let { context.contentResolver.notifyChange(packsUri(it), null) }
        served.forEach { (_, authority) -> context.contentResolver.notifyChange(packsUri(authority), null) }
        typesAuthority?.let { authority ->
            val root = Uri.Builder().scheme("content").authority(authority).appendPath(SoundpackContract.Types.PATH).build()
            context.contentResolver.notifyChange(root, null)
            types.added().forEach { kind ->
                context.contentResolver.notifyChange(root.buildUpon().appendPath(kind.id).appendPath(SoundpackContract.PATH_PACKS).build(), null)
            }
        }
    }

    private fun packsUri(authority: String) =
        Uri.Builder().scheme("content").authority(authority).appendPath(SoundpackContract.PATH_PACKS).build()

    private fun FolderIndex.FolderRow.toFolder() = Folder(id, Uri.parse(treeUri), displayName,
        kinds.map { kind(it) ?: SoundpackKind.forId(it) }.toSet(), revision, scannedAt, scanError, fileCount, totalBytes,
        imported, importError)

    companion object {
        internal const val EXTRA_RESTORE = "org.androidaudioplugin.soundpack.host.extra.RESTORE"
        const val EXTRA_KINDS = "org.androidaudioplugin.soundpack.host.extra.KINDS"
        const val EXTRA_INITIAL_URI = "org.androidaudioplugin.soundpack.host.extra.INITIAL_URI"
        /** Boolean: import (copy) the folder rather than use it in place. */
        const val EXTRA_IMPORT = "org.androidaudioplugin.soundpack.host.extra.IMPORT"
        /** In the picker's result: the registered folder's id. */
        const val EXTRA_FOLDER_ID = "org.androidaudioplugin.soundpack.host.extra.FOLDER_ID"
        /** In the picker's result: a Bundle of kind id -> entry count, so the caller can warn
         * when the folder has none for its kind ("No .sfz files found"). */
        const val EXTRA_ENTRY_COUNTS = "org.androidaudioplugin.soundpack.host.extra.ENTRY_COUNTS"
        const val EXTRA_ERROR = "org.androidaudioplugin.soundpack.host.extra.ERROR"

        private const val LOG_TAG = "SoundpackHost"

        @Volatile
        private var instance: FolderRegistry? = null

        fun get(context: Context): FolderRegistry =
            instance ?: synchronized(this) { instance ?: FolderRegistry(context).also { instance = it } }

        /** `saf-<hash of provider authority and tree document id>`: the same folder gets the
         * same id in every app and in the hub, so it can move between them (§3.7). */
        fun packIdFor(tree: Uri): String {
            val key = "${tree.authority}\n${DocumentsContract.getTreeDocumentId(tree)}"
            val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            return "saf-" + digest.take(16).joinToString("") { "%02x".format(it) }
        }
    }
}
