package org.androidaudioplugin.soundpack.ui

import org.androidaudioplugin.soundpack.PackPath
import org.androidaudioplugin.soundpack.SoundpackContract
import org.androidaudioplugin.soundpack.client.SoundpackBrowser.Item
import org.androidaudioplugin.soundpack.client.SoundpackClient

/** Presentation paths belong to a pack. They need not match the paths used to open files. */
internal sealed class PickerNode<T>(val key: String, val title: String) {
    class Leaf<T>(key: String, title: String, val value: T, val detail: String) : PickerNode<T>(key, title)

    class Folder<T>(key: String, title: String) : PickerNode<T>(key, title) {
        private val folders = mutableMapOf<String, Folder<T>>()
        val children = mutableListOf<PickerNode<T>>()
        var count = 0
            private set

        fun add(entry: SoundpackClient.Entry, value: T, detail: String = "", copy: String = "") {
            var parent = this
            parent.count++
            for (name in entry.groupPath.splitToSequence('/').filter { it.isNotEmpty() }.take(PackPath.MAX_DEPTH)) {
                parent = parent.folders.getOrPut(name) {
                    Folder<T>("${parent.key}/$name", name).also { parent.children += it }
                }
                parent.count++
            }
            parent.children += Leaf("entry:$key:$copy:${entry.path}", entry.label, value, detail)
        }

        // Sort once on the loading worker. Expanding a folder only visits visible rows.
        fun sort() {
            children.sortWith(compareBy<PickerNode<T>> { it is Leaf }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title })
            folders.values.forEach { it.sort() }
        }
    }
}

internal fun <T> packFolder(pack: SoundpackClient.Pack): PickerNode.Folder<T> {
    val source = if (pack.source == SoundpackContract.SOURCE_FOLDER) "folder" else "app"
    return PickerNode.Folder(pack.id, "${pack.label} ($source)")
}

internal class PickerResults(
    val roots: List<PickerNode.Folder<Item>> = emptyList(),
    val tags: List<String> = emptyList(),
)

internal fun pickerResults(items: List<Item>, usageFilter: Set<String>, reportTags: Boolean): PickerResults {
    val tags = if (reportTags) items.flatMapTo(mutableSetOf()) { it.usage }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        else emptyList()
    val matches = if (usageFilter.isEmpty()) items else items.filter { it.usage.containsAll(usageFilter) }
    return PickerResults(browserTree(matches), tags)
}

internal fun browserTree(items: List<Item>): List<PickerNode.Folder<Item>> {
    val roots = linkedMapOf<String, PickerNode.Folder<Item>>()
    for (alternatives in items.groupBy { it.entry.pack.id to it.entry.path }.values) {
        // Prefer the universal view of a mirror, but keep distinct immutable publications selectable.
        val ordered = alternatives.sortedBy { it.collection.source.legacy != null }
        val pack = ordered.first().entry.pack
        val root = roots.getOrPut(pack.id) { packFolder(pack) }
        val copies = if (pack.live) ordered.take(1)
            else ordered.distinctBy { it.collection.source.endpoint.packageName to it.entry.pack.revision }
        for (item in copies) {
            val source = item.collection.source
            val revision = item.entry.pack.revision
            val detail = listOfNotNull(item.usage.joinToString().ifEmpty { null },
                if (copies.size > 1) "${source.authority} · $revision" else null).joinToString(" · ")
            root.add(item.entry, item, detail, if (pack.live) "" else "${source.endpoint.packageName}:$revision")
        }
    }
    roots.values.forEach { it.sort() }
    return roots.values.toList()
}

internal class PickerRow<T>(val node: PickerNode<T>, val depth: Int, val expanded: Boolean)

internal fun <T> visibleRows(roots: List<PickerNode.Folder<T>>, toggled: Set<String>): List<PickerRow<T>> = buildList {
    fun visit(node: PickerNode<T>, depth: Int) {
        // Packs start open and subfolders start closed, including after a catalog refresh.
        val expanded = if (depth == 0) node.key !in toggled else node.key in toggled
        add(PickerRow(node, depth, expanded))
        if (expanded && node is PickerNode.Folder) node.children.forEach { visit(it, depth + 1) }
    }
    roots.forEach { visit(it, 0) }
}
