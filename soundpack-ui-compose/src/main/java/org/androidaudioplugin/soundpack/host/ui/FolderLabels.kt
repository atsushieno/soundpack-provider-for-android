package org.androidaudioplugin.soundpack.host.ui

/** Where a folder is, as the system file manager shows it. Document ids are opaque except those of
 * the system's own storage provider, `<volume>:<path>`. Null when nothing useful is known. */
internal fun folderLocation(authority: String?, documentId: String): String? {
    if (authority != "com.android.externalstorage.documents") return null
    val volume = documentId.substringBefore(':', "")
    val path = documentId.substringAfter(':').split('/').filter { it.isNotEmpty() }
    val root = when (volume) {
        "" -> return null
        "primary" -> "Internal storage"
        "home" -> "Documents"
        else -> "Storage $volume"
    }
    return (listOf(root) + path).joinToString(" › ")
}

/** What a scan found: "578 SFZ · 3 SF2", or what is missing. */
internal fun contentSummary(counts: List<Pair<String, Int>>): String {
    val found = counts.filter { it.second > 0 }
    return if (found.isEmpty()) "No ${counts.joinToString(" or ") { it.first }} files found here"
        else found.joinToString(" · ") { (label, count) -> "%,d %s".format(count, label) }
}
