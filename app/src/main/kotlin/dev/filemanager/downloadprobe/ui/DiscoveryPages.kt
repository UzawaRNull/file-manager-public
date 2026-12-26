package dev.filemanager.downloadprobe.ui

import dev.filemanager.downloadprobe.FileEntry
import dev.filemanager.downloadprobe.IndexSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import java.time.ZoneId

/** Prepared once per snapshot, never on a tab change or scroll. Each page shares the index entries. */
internal class DiscoveryPage(
    val files: List<FileEntry> = emptyList(),
    val recent: Boolean = false,
    previous: DiscoveryPage? = null,
    initialExpansion: Map<String, Boolean> = emptyMap(),
    initialGrid: Boolean = false
) {
    val groups = if (recent) modules(files) else files.groupBy { it.parentId }.values.toList()
    val ambiguous = groups.map { it.first().parentId }.distinct()
        .groupingBy { shortPath(it).substringAfterLast(" / ") }
        .eachCount().filterValues { it > 1 }.keys
    val byId = files.associateBy { it.id }
    val order = files.withIndex().associate { it.value.id to it.index }
    // A new download can prepend to an expanded module. Inherit its key by shared
    // membership, never by source alone (one source can occur many times a day).
    private val groupKeys: Map<String,String> = if (!recent || previous == null) emptyMap() else buildMap {
        val prior = HashMap<String, String>()
        for (group in previous.groups) {
            val head = group.first().id
            val key = previous.groupKeys[head] ?: head
            for (file in group) prior[file.id] = key
        }
        val claimed = HashSet<String>()
        for (group in groups) {
            val head = group.first().id
            val inherited = group.firstNotNullOfOrNull { prior[it.id]?.takeUnless(claimed::contains) }
            var key = inherited ?: head
            // Repeated splits can leave the previous head key on another live module.
            var split = 0
            while (!claimed.add(key)) key = "split:${++split}:$head"
            if (key != head) put(head, key)
        }
    }
    fun rows(grid:Boolean, expanded:Map<String,Boolean>) = GroupRows(groups, recent, grid, expanded, groupKeys)
    val defaults = rows(false, emptyMap())
    val gridDefaults = if (recent) defaults else GroupRows(groups, false, true)
    // One alternate layout per live page retains expansion on a hot return.
    // A single frame of collapsed rows clamps LazyListState to a shorter list.
    // Prepare the open groups on the worker before publishing a replacement snapshot.
    var layout: GroupRows? = if (initialExpansion.isEmpty()) null else rows(initialGrid, initialExpansion)
    var expansion: Map<String, Boolean> = initialExpansion
    var grid = initialGrid

    fun selection(ids: Set<String>) = ids.mapNotNull(byId::get).sortedBy { order[it.id] }

    fun hasNewerHead(previous: DiscoveryPage): Boolean {
        val head = files.firstOrNull() ?: return false
        return head.id !in previous.byId || head.arrival > (previous.files.firstOrNull()?.arrival ?: 0)
    }

    companion object { val Empty = DiscoveryPage() }
}

internal class DiscoveryPages {
    private var recent = DiscoveryPage.Empty
    private var categories = emptyMap<String, DiscoveryPage>()
    private var zone = ZoneId.systemDefault()
    var snapshot = IndexSnapshot()
        private set

    fun page(category: String?) = if (category == null) recent else categories[category] ?: DiscoveryPage.Empty

    // Scope changes invalidate even deferred selections before expensive grouping begins.
    suspend fun observe(state: StateFlow<IndexSnapshot>, update: (Boolean) -> Unit) {
        state.collectLatest { next ->
            if (snapshot.scope != next.scope) {
                recent = DiscoveryPage.Empty
                categories = emptyMap()
                snapshot = IndexSnapshot(scope = next.scope, loading = true)
                update(true)
            }
            val currentZone = ZoneId.systemDefault()
            if (next.files !== snapshot.files || currentZone != zone) {
                // Capture the immutable expansion map and its layout mode on the UI thread.
                val expansion = recent.expansion
                val grid = recent.grid
                val prepared = withContext(Dispatchers.Default) {
                    DiscoveryPage(next.files, true, recent, expansion, grid) to
                        next.categories.mapValues { DiscoveryPage(it.value) }
                }
                if (state.value !== next) return@collectLatest
                recent = prepared.first
                categories = prepared.second
                zone = currentZone
            }
            snapshot = next
            update(false)
        }
    }
}
