package dev.filemanager.downloadprobe.ui

import dev.filemanager.downloadprobe.FileEntry
import java.time.LocalDate

/** One lazy-list interval even when adjacent file origins alternate thousands of times. */
internal sealed interface PageRow {
    val key: String
    class Period(val text: String) : PageRow { override val key = "period:$text" }
    class Header(val group: List<FileEntry>, val id: String, val open: Boolean) : PageRow {
        override val key = "header:$id"
    }
    class Toggle(val header: Header, val remaining: Int) : PageRow { override val key = "toggle:${header.id}" }
    class Files(val group: List<FileEntry>, val start: Int) : PageRow {
        override val key get() = group[start].id
        fun grid() = group.subList(start, minOf(start + 3, group.size))
    }
}

// Ordinary directories have no group controls. Retain direct indexing and allocate visible rows only.
internal class FolderRows(private val files: List<FileEntry>, grid: Boolean) : AbstractList<PageRow>() {
    private val step = if (grid) 3 else 1
    override val size = (files.size + step - 1) / step
    override fun get(index: Int) = PageRow.Files(files, index * step)
}

internal class GroupRows(
    groups: List<List<FileEntry>>,
    recent: Boolean,
    grid: Boolean,
    expanded: Map<String, Boolean> = emptyMap(),
    groupKeys: Map<String,String> = emptyMap()
) {
    val items = buildList<PageRow> {
        val today = LocalDate.now()
        val limit = if (grid) 6 else 5
        var last = ""
        for (group in groups) {
            val first = group.first()
            if (recent) {
                val date = period(first.arrival, today)
                if (last != date) add(PageRow.Period(date))
                last = date
            }
            val id = if (recent) groupKeys[first.id] ?: first.id else first.parentId.orEmpty()
            val open = expanded[id] ?: (group.size <= limit)
            val header = PageRow.Header(group, id, open)
            add(header)
            val shown = if (open) group.size else if (group.size > limit) limit else 0
            for (i in 0 until shown step (if (grid) 3 else 1)) add(PageRow.Files(group, i))
            if (group.size > limit) add(PageRow.Toggle(header, group.size - limit))
        }
    }
    val drag = DragRows(items.mapNotNull { row ->
        if (row !is PageRow.Files) null else if (grid) row.grid().map { it.id } else listOf(row.key)
    })
}
