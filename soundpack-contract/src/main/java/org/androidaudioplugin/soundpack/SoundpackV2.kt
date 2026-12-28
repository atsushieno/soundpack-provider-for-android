package org.androidaudioplugin.soundpack

/** Wire names for the universal endpoint. Saved projects still use [SoundpackIdentity]. */
object SoundpackV2 {
    const val VERSION = 2
    const val ACTION = "org.androidaudioplugin.soundpack.V2"
    const val REPLACES = "org.androidaudioplugin.soundpack#Replaces"
    const val TYPES = "types"
    const val PACKS = "packs"
    const val ENTRIES = "entries"
    const val FILES = "files"
    const val PROVIDERS = "metadata-providers"
    const val METADATA = "metadata"
    const val LOADING = "loading"
    const val STALE = "stale"
    const val UNAVAILABLE = "unavailable"
    const val READY = "ready"
    const val PENDING = "pending"
    const val FILENAME = "filename"
    const val PRESETS = "sf2.presets"
    const val FAST = "fast"
    const val SLOW = "slow"
    val typeColumns = arrayOf("type_id", "label", "description", "file_patterns", "mime_types", "usage_tags")
    val packColumns = SoundpackContract.Packs.COLUMNS + arrayOf("namespace", "catalog_state")
    val entryColumns = SoundpackContract.Entries.COLUMNS + arrayOf("identity_kinds", "extension", "mime_type", "usage_tags")
    val providerColumns = arrayOf("name", "speed")
    val metadataColumns = arrayOf("details_state", "metadata")

    fun authority(pkg: String, local: Boolean = false) = pkg + if (local) ".soundpack.local" else ".soundpack"
    fun validNamespace(namespace: String, packId: String) =
        Regex("[a-z0-9]+(?:[.-][a-z0-9]+)*").matches(namespace) &&
            packId.startsWith("$namespace.") && SoundpackContract.isValidPackId(packId.removePrefix("$namespace.")) &&
            SoundpackContract.isValidPackId(packId)

    fun path(value: String): String {
        require(PackPath.normalize(value) == value && !PackPath.isHidden(value)) { "Invalid pack path" }
        return value
    }

    /** Optional management components are flattened ComponentNames returned by info. */
    object Panel {
        const val SERVICE = "managementService"
        const val ACTIVITY = "managementActivity"
        const val CONNECT = 1
        const val ATTACHED = 2
        const val RESIZE = 3
        const val CLOSE = 4
        const val FOREGROUND = 5
        const val FOCUS = 6
        const val SESSION = "session"
        const val TOKEN = "hostToken"
        const val INPUT = "inputTransferToken"
        const val DISPLAY = "display"
        const val WIDTH = "width"
        const val HEIGHT = "height"
        const val SURFACE = "surfacePackage"
        const val REQUEST = "request"
    }
}

/** A reusable selection. File access is a separate decision made at publication. */
data class ResourceType(
    val id: String, val label: String, val description: String = "",
    val patterns: List<String> = emptyList(), val mimeTypes: Set<String> = emptySet(),
    val usage: Set<String> = emptySet()
) {
    init {
        require(SoundpackKind.isValidId(id) && label.isNotBlank())
        require(patterns.all(FilePatterns::isValid))
        require((usage + mimeTypes).none { it.isBlank() })
    }
    fun formatMatches(path: String, mime: String?) =
        patterns.isEmpty() && mimeTypes.isEmpty() || FilePatterns.matchesAny(patterns, path) ||
            mime != null && mimeTypes.any { it.equals(mime, true) }

    fun matches(path: String, mime: String?, tags: Set<String>) = formatMatches(path, mime) && tags.containsAll(usage)

    companion object {
        /** Format and identity alone imply no usage tags. */
        fun from(kind: SoundpackKind) = ResourceType(kind.id, kind.label, kind.description, kind.filePatterns)
    }
}

data class EntryQuery(
    val type: String? = null,
    val usage: Set<String> = emptySet(),
    val extensions: Set<String> = emptySet(),
    val mimeTypes: Set<String> = emptySet(),
    val path: String? = null,
    val limit: Int = 100, val offset: Int = 0
) {
    init {
        require(limit in 1..1000 && offset >= 0)
        if (path != null) SoundpackV2.path(path)
    }

    fun matches(candidate: String, mime: String?, tags: Set<String>, selection: ResourceType? = null): Boolean {
        if (path != null && path != candidate || !tags.containsAll(usage)) return false
        if (type != null && (type != selection?.id || !selection.matches(candidate, mime, tags))) return false
        return extensions.isEmpty() && mimeTypes.isEmpty() ||
            extensions.any { it.removePrefix(".").equals(PackPath.extension(candidate), true) } ||
            mime != null && mimeTypes.any { it.equals(mime, true) }
    }
}
