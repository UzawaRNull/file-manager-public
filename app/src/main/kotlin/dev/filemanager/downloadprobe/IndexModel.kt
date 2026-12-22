package dev.filemanager.downloadprobe

/** One immutable generation. Lists share entries, and the six counters are O(1) after publication. */
internal data class IndexSnapshot(
    val scope: String = "",
    val files: List<FileEntry> = emptyList(),
    val categories: Map<String, List<FileEntry>> = emptyMap(),
    val counts: Map<String, Int> = emptyMap(),
    val ready: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null
)

internal data class IndexRow(
    val path: String,
    val file: FileEntry,
    val added: Long = 0,
    val mediaId: Long = 0,
    val kind: String = Discovery.kind(file)
)

internal object IndexPolicy {
    // Keys are relative to external_primary. SAF and file URIs can cover the same subtree.
    fun allowed(path: String): Boolean {
        if (path.isEmpty()) return true
        if (path == "Android/data" || path.startsWith("Android/data/") ||
            path == "Android/obb" || path.startsWith("Android/obb/")) return false
        return path.split('/').none { it.isEmpty() || Discovery.excluded(it) }
    }

    fun entry(path: String, item: FileEntry, previous: IndexRow?, observation: DeliveryEntry?,
              dateAdded: Long?, mediaId: Long?, moved: IndexRow?): IndexRow {
        if (item.isDirectory) return IndexRow(path, item)
        // An operation may copy then delete, making MediaStore report a new addition for old bytes.
        val replaced = mediaId != null && previous != null && previous.mediaId != 0L && mediaId != previous.mediaId
        val retained = previous?.takeUnless { replaced }
        // Carry the original fallback through a later MediaStore insert for a copied move.
        val added = observation?.time ?: moved?.let { it.added.takeIf { time -> time > 0 } ?: it.file.arrival }
            ?: retained?.added?.takeIf { it > 0 }
            ?: dateAdded?.takeIf { it > 0 } ?: 0L
        // Some SAF providers cannot preserve the last-modified field on a physical move.
        val unchanged = retained?.file?.takeIf { it.modified == item.modified && it.size == item.size }
        val arrival = when {
            moved != null -> moved.file.arrival
            unchanged != null && retained.added == added -> unchanged.arrival
            else -> maxOf(added, item.modified)
        }
        val source = observation?.source ?: moved?.file?.source ?: unchanged?.source.orEmpty()
        return IndexRow(path, item.copy(arrival = arrival, source = source), added,
            mediaId ?: previous?.mediaId ?: 0L)
    }

    fun snapshot(scope: String, rows: Collection<IndexRow>, ready: Boolean,
                 loading: Boolean, error: String? = null): IndexSnapshot {
        val files = ArrayList<FileEntry>(rows.size)
        val categories = linkedMapOf<String, MutableList<FileEntry>>()
        for (row in rows) {
            if (row.file.isDirectory) continue
            files.add(row.file)
            if (row.kind in Discovery.categories) categories.getOrPut(row.kind) { arrayListOf() }.add(row.file)
        }
        files.sortWith(compareByDescending<FileEntry> { it.arrival }.thenBy { it.id })
        categories.values.forEach { items ->
            items.sortWith(compareByDescending<FileEntry> { it.modified }.thenBy { it.id })
        }
        return IndexSnapshot(scope, files, categories, categories.mapValues { it.value.size }, ready, loading, error)
    }

    fun rebuild(old: String?, current: String, version: Int, target: Int) =
        old != current || version != target

    fun removals(known: Set<String>, seen: Set<String>, roots: Set<String>, parents: Set<String>,
                 complete: Boolean, full: Boolean, started: Long, current: Long): Set<String> {
        if (!complete || started != current || (!full && parents.isEmpty())) return emptySet()
        val absent = hashSetOf<String>()
        for (path in known) {
            if (path in seen || path in roots) continue
            if (full || path.substringBeforeLast('/', "") in parents) absent.add(path)
        }
        if (!full && absent.isNotEmpty()) {
            for (path in known) {
                var ancestor = path
                while ('/' in ancestor) {
                    ancestor = ancestor.substringBeforeLast('/')
                    if (ancestor in absent) { absent.add(path); break }
                }
            }
        }
        return absent
    }
}
