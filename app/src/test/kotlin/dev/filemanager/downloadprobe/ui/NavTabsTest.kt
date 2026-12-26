package dev.filemanager.downloadprobe.ui

import dev.filemanager.downloadprobe.DeliveryEntry
import dev.filemanager.downloadprobe.FileEntry
import org.junit.Assert.*
import org.junit.Test

/** T-17, T-19, T-26, T-44 and T-53. Android storage validation is covered on device. */
class NavTabsTest {
    private fun directory(id: String) = FileEntry(id, id.substringAfterLast('/'), null, "", 0, 0, true, true)

    @Test fun restoreDoesNotInventRecentOrReviveThePicker() {
        val saved = listOf(Tab.PICKER, "file:///A", "file:///A", "content://removed", "unknown")
        val restored = Tab.restore(saved) { id -> directory(id).takeUnless { id == "content://removed" } }
        assertEquals(listOf("file:///A", "file:///A"), restored.map { it.id })
        assertNotEquals(restored.first().key, restored.last().key)
        assertTrue(Tab.restore(emptyList(), ::directory).isEmpty())
    }

    @Test fun functionalTabsAreUniqueAndNeverBecomeFilePaths() {
        val saved = listOf("category:视频", Tab.RECENT, "file:///B", "category:视频", Tab.RECENT, "category:invalid")
        val restored = Tab.restore(saved) { id ->
            assertEquals("file:///B", id)
            directory(id)
        }
        assertEquals(listOf(TabKind.CATEGORY, TabKind.RECENT, TabKind.FOLDER), restored.map { it.kind })
        assertFalse(restored[1].file.isDirectory)
    }

    @Test fun insertBesideActiveAndDragNeverTouchesWorkspace() {
        val folder = Tab(directory("file:///A"))
        val recent = Tab(Tab.recent())
        val picker = Tab.picker()
        val tabs = listOf(folder).insertAfter(null, recent).insertAfter(recent.key, picker)
        assertEquals(listOf(recent, picker, folder), tabs)
        assertSame(tabs, tabs.reorder("retiring", 1))
        assertSame(tabs, tabs.reorder(recent.key, 0))
        assertSame(tabs, tabs.reorder(recent.key, -1))
        assertEquals(listOf(picker, folder, recent), tabs.reorder(recent.key, 12))
        assertEquals(listOf(folder, recent, picker), tabs.reorder(folder.key, -2))
    }

    @Test fun previewMovesOnlyCrossedNeighborsAndMatchesTheCommittedOrder() {
        val tabs = List(7) { Tab(directory("file:///$it")) }
        for (from in tabs.indices) for (to in tabs.indices) {
            val final = tabs.reorder(tabs[from].key, to - from)
            val slots = tabs.indices.map { previewTabSlot(it, from, to) }
            assertEquals(tabs.indices.toList(), slots.sorted())
            for (i in tabs.indices) {
                assertEquals(tabs[i], final[slots[i]])
                if (i !in minOf(from, to)..maxOf(from, to)) assertEquals(i, slots[i])
            }
        }
    }

    @Test fun closeAndDisconnectPreserveFocusOrChooseRightThenLeft() {
        val tabs = Tab.restore(listOf("file:///A", Tab.RECENT, "file:///B", "file:///C"), ::directory)
        val (left, recent, right, farRight) = tabs
        assertEquals(recent, tabs.replacement(recent.key, setOf(left.key)))
        assertEquals(right, tabs.replacement(recent.key, setOf(recent.key)))
        assertEquals(farRight, tabs.replacement(recent.key, setOf(recent.key, right.key)))
        assertEquals(left, tabs.replacement(recent.key, setOf(recent.key, right.key, farRight.key)))
        assertNull(tabs.replacement(left.key, tabs.map { it.key }.toSet()))
        assertNull(tabs.replacement(null, setOf(right.key)))
    }

    @Test fun discardOnlyLegacyVisitAndDismissalFlags() {
        val retained = setOf("lastRecent", "lastWorkspace", "history", "queries", "tabs", "favorites",
            "alias:file:///A", "monitoring", "light", "muted_types", "stageNotifications", "edge", "height")
        val prior = retained + setOf("visits", "visited", "closedTip", "float")
        assertEquals(retained, prior - retiredNavigationKeys)
    }

    @Test fun badgeReflectsLiveReferencesIncludingAllUnavailable() {
        val item = DeliveryEntry("id", "entry", 0, true)
        val unavailable = item.copy(id = "lost", available = false)
        assertNull(stageBadge(emptyList()))
        assertEquals("!", stageBadge(listOf(unavailable)))
        assertEquals("1", stageBadge(listOf(item, unavailable)))
        assertEquals("20", stageBadge(List(20) { item.copy(id = "$it") }))
    }
}
