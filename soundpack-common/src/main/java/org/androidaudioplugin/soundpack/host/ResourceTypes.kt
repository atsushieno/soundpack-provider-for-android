package org.androidaudioplugin.soundpack.host

import android.content.Context
import android.content.SharedPreferences
import org.androidaudioplugin.soundpack.FilePatterns
import org.androidaudioplugin.soundpack.SoundpackContract
import org.androidaudioplugin.soundpack.SoundpackKind
import org.androidaudioplugin.soundpack.ResourceType
import org.json.JSONArray
import org.json.JSONObject

/** The resource types an app offers for folders, kept in its settings: the default types
 * ([SoundpackKind.BUILT_IN]), as the user edited them, and the types the user added. Each has
 * a label, a description and file types ([FilePatterns]). The Soundpack Manager lets users edit
 * them; an app that never does gets the defaults.
 *
 * A type's id is part of every saved identity, so it never changes: an added type gets one
 * from its label when it is created. Added types are served by a [TypesFolderProvider]. */
class ResourceTypes private constructor(context: Context) {
    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences("soundpack-resource-types", Context.MODE_PRIVATE)
    private val listeners = mutableListOf<() -> Unit>()

    /** The default types first, then the added ones, in the order they were added. */
    fun all(): List<SoundpackKind> = SoundpackKind.BUILT_IN.map { kind(it.id)!! } + added()

    /** The types the user added. One whose id became a default type since then is that type now. */
    fun added(): List<SoundpackKind> = read(KEY_ADDED).filter { !it.isBuiltIn }.toList()

    /** A type as the user sees it now, or null when there is no such type. */
    fun kind(id: String): SoundpackKind? {
        val builtIn = SoundpackKind.builtIn(id) ?: return added().firstOrNull { it.id == id }
        return read(KEY_EDITED).firstOrNull { it.id == id }?.let { builtIn.withPresentation(it.label, it.filePatterns, it.description) } ?: builtIn
    }

    fun definition(kind: SoundpackKind): ResourceType = ResourceType.from(kind).copy(
        usage = preferences.getStringSet("tags." + kind.id, emptySet())!!.toSet(),
        mimeTypes = preferences.getStringSet("mime." + kind.id, emptySet())!!.toSet())

    fun setFilters(id: String, usage: Set<String>, mime: Set<String>) {
        require(kind(id) != null && (usage + mime).none { it.isBlank() })
        preferences.edit().putStringSet("tags.$id", usage).putStringSet("mime.$id", mime).commit()
        synchronized(listeners) { listeners.toList() }.forEach { it() }
    }

    // A saved filter can change without changing any existing grant or assignment.
    internal fun assign(folder: String, kind: SoundpackKind) {
        val rule = definition(kind)
        preferences.edit().putString("rule.$folder.${kind.id}", JSONObject()
            .put("patterns", JSONArray(rule.patterns)).put("mime", JSONArray(rule.mimeTypes))
            .put("tags", JSONArray(rule.usage)).toString()).commit()
    }

    internal fun assignment(folder: String, kind: SoundpackKind): ResourceType {
        val raw = preferences.getString("rule.$folder.${kind.id}", null) ?: return ResourceType.from(kind)
        val obj = JSONObject(raw)
        fun list(key: String) = obj.getJSONArray(key).let { a -> List(a.length()) { a.getString(it) } }
        return ResourceType.from(kind).copy(patterns = list("patterns"), mimeTypes = list("mime").toSet(),
            usage = list("tags").toSet())
    }

    internal fun migrate(rows: List<FolderIndex.FolderRow>) {
        val migrateTags = !preferences.getBoolean("explicitUsage", false)
        val editor = preferences.edit()
        for (row in rows) for (id in row.kinds) {
            val key = "rule.${row.id}.$id"
            val raw = preferences.getString(key, null)
            if (raw == null) {
                kind(id)?.let { assign(row.id, it) }
            } else if (migrateTags && SoundpackKind.builtIn(id) != null && !preferences.contains("tags.$id")) {
                // Previous versions inserted the built-in ID even when no tags were configured.
                // Do not rewrite explicit settings or custom types with ambiguous provenance.
                val rule = JSONObject(raw)
                val tags = rule.getJSONArray("tags")
                if (tags.length() == 1 && tags.getString(0) == id)
                    editor.putString(key, rule.put("tags", JSONArray()).toString())
            }
        }
        if (migrateTags) editor.putBoolean("explicitUsage", true).apply()
    }

    /** Whether a default type differs from how it ships. */
    fun isEdited(id: String): Boolean {
        val type = kind(id) ?: return false
        return definition(type) != ResourceType.from(type) || read(KEY_EDITED).any { it.id == id }
    }

    /** Original API for instruments with dependencies. V2 callers should specify scope. */
    fun add(label: String, description: String, filePatterns: List<String>) =
        add(label, description, filePatterns, SoundpackKind.ReadScope.WHOLE_TREE)

    fun add(label: String, description: String, filePatterns: List<String>, scope: SoundpackKind.ReadScope) =
        save(null, label, description, filePatterns, emptySet(), emptySet(), scope)

    /** Save a V2 selection, preserving the ID and read scope of an existing type. */
    @Synchronized
    fun save(id: String?, label: String, description: String, patterns: List<String>,
             usage: Set<String>, mime: Set<String>, scope: SoundpackKind.ReadScope): SoundpackKind {
        val existing = id?.let { requireNotNull(kind(it)) }
        val key = id ?: newId(label)
        val rule = ResourceType(key, label.trim(), description.trim(),
            if (patterns.isEmpty() && mime.isNotEmpty()) emptyList() else checked(patterns),
            mime, usage)
        val result = SoundpackKind(key, existing?.readScope ?: scope, rule.label, rule.patterns, rule.description)
        val store = if (result.isBuiltIn) KEY_EDITED else KEY_ADDED
        val list = read(store).toMutableList()
        val position = list.indexOf(result)
        if (position < 0) list.add(result) else list[position] = result
        write(store, list, preferences.edit().putStringSet("tags.$key", rule.usage).putStringSet("mime.$key", mime))
        return result
    }

    /** Stores [kind]'s label, description and file types; how much of a folder it serves stays. */
    fun update(kind: SoundpackKind) {
        val current = requireNotNull(kind(kind.id)) { "No type ${kind.id}" }
        val edited = current.withPresentation(kind.label.trim(), checked(kind.filePatterns), kind.description.trim())
        if (SoundpackKind.builtIn(kind.id) != null)
            write(KEY_EDITED, read(KEY_EDITED).filter { it.id != kind.id }.toList() + edited)
        else
            write(KEY_ADDED, added().map { if (it.id == kind.id) edited else it })
    }

    /** A default type as it ships. */
    fun reset(id: String) {
        preferences.edit().remove("tags.$id").remove("mime.$id").commit()
        write(KEY_EDITED, read(KEY_EDITED).filter { it.id != id }.toList())
    }

    /** Removes an added type; default types cannot be removed. */
    fun remove(id: String) {
        require(SoundpackKind.builtIn(id) == null) { "$id is a default type: reset it instead" }
        preferences.edit().remove("tags.$id").remove("mime.$id").commit()
        write(KEY_ADDED, added().filter { it.id != id })
    }

    /** Calls [listener] whenever a type changes in this process. */
    fun observe(listener: () -> Unit): AutoCloseable {
        synchronized(listeners) { listeners += listener }
        return AutoCloseable { synchronized(listeners) { listeners -= listener } }
    }

    private fun checked(filePatterns: List<String>): List<String> {
        val patterns = filePatterns.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        require(patterns.isNotEmpty()) { "A type needs at least one file type, such as *.wav" }
        patterns.firstOrNull { !FilePatterns.isValid(it) }?.let { throw IllegalArgumentException("Not a file type: $it") }
        return patterns
    }

    /** From the label: "My Sampler" becomes `my.sampler`, unless that is taken. */
    private fun newId(label: String): String {
        val words = label.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        val base = words.joinToString(".").take(100).ifEmpty { "type" }
        val taken = all().map { it.id }.toSet()
        return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base.$it" }
            .first { SoundpackKind.isValidId(it) && it !in taken }
    }

    private fun read(key: String): Sequence<SoundpackKind> {
        val array = runCatching { JSONArray(preferences.getString(key, "[]")) }.getOrElse { JSONArray() }
        return (0 until array.length()).asSequence().mapNotNull { index ->
            runCatching {
                val json = array.getJSONObject(index)
                SoundpackKind(json.getString("id"), SoundpackContract.Types.readScopeOf(json.optString("readScope")),
                    json.getString("label"), FilePatterns.parse(json.getString("filePatterns")), json.optString("description"))
            }.getOrNull()
        }
    }

    private fun write(key: String, kinds: List<SoundpackKind>, editor: SharedPreferences.Editor = preferences.edit()) {
        val array = JSONArray()
        kinds.forEach {
            array.put(JSONObject().put("id", it.id).put("label", it.label).put("description", it.description)
                .put("filePatterns", it.filePatterns.joinToString(" "))
                .put("readScope", SoundpackContract.Types.readScopeValue(it.readScope)))
        }
        editor.putString(key, array.toString()).commit()
        synchronized(listeners) { listeners.toList() }.forEach { it() }
    }

    companion object {
        private const val KEY_ADDED = "added"
        private const val KEY_EDITED = "edited"

        @Volatile
        private var instance: ResourceTypes? = null

        fun get(context: Context): ResourceTypes =
            instance ?: synchronized(this) { instance ?: ResourceTypes(context).also { instance = it } }
    }
}
