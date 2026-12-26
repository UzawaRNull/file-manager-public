package dev.filemanager.downloadprobe.ui

import dev.filemanager.downloadprobe.DeliveryEntry
import dev.filemanager.downloadprobe.Discovery
import dev.filemanager.downloadprobe.FileEntry

/** The pinned workspace never enters the list of movable tabs. Only folders may have duplicates. */
internal enum class TabKind { FOLDER, RECENT, CATEGORY, PICKER }

internal data class Tab(val file: FileEntry, val key: String = java.util.UUID.randomUUID().toString()) {
    val id get() = file.id
    val name get() = file.name
    val kind get() = when {
        id == RECENT -> TabKind.RECENT
        id == PICKER -> TabKind.PICKER
        id.startsWith("category:") -> TabKind.CATEGORY
        else -> TabKind.FOLDER
    }

    companion object {
        const val RECENT = "recent"
        const val PICKER = "landing"
        fun recent() = FileEntry(RECENT, "最近文件", null, "", 0, 0, false, false)
        fun picker() = Tab(FileEntry(PICKER, "选择位置", null, "", 0, 0, false, false))

        fun restore(saved: List<String>, folder: (String) -> FileEntry?): List<Tab> {
            val functions = mutableSetOf<String>()
            return saved.mapNotNull { id ->
                when {
                    id == RECENT -> if (functions.add(id)) Tab(recent()) else null
                    id.startsWith("category:") -> {
                        val label = id.substringAfter(':')
                        if (label in Discovery.categories && functions.add(id))
                            Tab(FileEntry(id, label, null, "", 0, 0, false, false))
                        else null
                    }
                    id.startsWith("file:") || id.startsWith("content:") ->
                        folder(id)?.takeIf { it.isDirectory }?.let { Tab(it) }
                    else -> null
                }
            }
        }
    }
}

internal fun List<Tab>.insertAfter(active: String?, tab: Tab): List<Tab> =
    toMutableList().apply { add(indexOfFirst { it.key == active } + 1, tab) }

internal fun List<Tab>.reorder(key: String, displacement: Int): List<Tab> {
    val from = indexOfFirst { it.key == key }
    if (from < 0) return this
    val to = (from + displacement).coerceIn(indices)
    if (to == from) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}

internal fun List<Tab>.replacement(active: String?, removed: Set<String>): Tab? {
    val index = indexOfFirst { it.key == active }
    if (index < 0) return null
    return drop(index).firstOrNull { it.key !in removed } ?: take(index).lastOrNull { it.key !in removed }
}

// RC2 used these settings only for location history and dismissing the floating entry.
// In particular, edge, height, lastRecent and search queries are independent state.
internal val retiredNavigationKeys = setOf("visited", "visits", "float", "closedTip")

internal fun stageBadge(entries: List<DeliveryEntry>): String? {
    if (entries.isEmpty()) return null
    val count = entries.count { it.available }
    return if (count == 0) "!" else count.toString()
}

/** Preview the crossed range without mutating tab identity, focus or saved order. */
internal fun previewTabSlot(index: Int, from: Int, to: Int): Int = when {
    index == from -> to
    index > from && index <= to -> index - 1
    index < from && index >= to -> index + 1
    else -> index
}
