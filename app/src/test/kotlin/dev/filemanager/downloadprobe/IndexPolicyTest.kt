package dev.filemanager.downloadprobe

import org.junit.Assert.*
import org.junit.Test

class IndexPolicyTest {
    private fun text(path: String, time: Long) =
        FileEntry("file:///$path", path.substringAfterLast('/'), path.substringBeforeLast('/'),
            "text/plain", 12, time, false, true)

    @Test fun exclusionAppliesToEverySegmentRegardlessOfGrant() {
        for (path in listOf(".hidden/file.txt", "folder/.file.txt", "cache/log.txt", "logs/trace",
            "file.log", "a/file.part", "file.crdownload", "Thumbnails/a", "Android/obb/item",
            "Android/data/private", "../private", "Trash/subtree/item", "a/.fm-1.partial")) {
            assertFalse(path, IndexPolicy.allowed(path))
        }
        assertTrue(IndexPolicy.allowed("Android/media/app/Download/document.pdf"))
    }

    @Test fun mergeKeepsAdditionAndVerifiedMoveButPromotesAnEdit() {
        val old = text("A/file.txt", 100)
        val observed = DeliveryEntry(old.id, old.name, 150, true, "QQ")
        val first = IndexPolicy.entry("A/file.txt", old, null, observed, 120, 45, null)
        assertEquals(150L, first.file.arrival)
        val next = IndexPolicy.entry("B/file.txt", text("B/file.txt", 100), null, null, 250, 47, first)
        assertEquals(150L, next.file.arrival)
        assertEquals("QQ", next.file.source)
        val edited = IndexPolicy.entry(next.path, next.file.copy(modified = 280), next, null, null, null, null)
        assertEquals(280L, edited.file.arrival)
        val replacement = IndexPolicy.entry(next.path, text(next.path, 100), next, null, 270, 100, null)
        assertEquals(270L, replacement.file.arrival)
        assertEquals("", replacement.file.source)
    }

    @Test fun fullAndDeltaCannotDeleteOnIncompleteOrObsoleteGeneration() {
        val known = setOf("", "A", "A/one", "A/sub", "A/sub/two", "B", "B/file")
        fun deleted(ok: Boolean, epoch: Long, full: Boolean = false) = IndexPolicy.removals(
            known, setOf("A", "A/one"), setOf(""), setOf("A"), ok, full, 3, epoch)
        assertTrue(deleted(false, 3, true).isEmpty())
        assertTrue(deleted(true, 4).isEmpty())
        assertEquals(setOf("A/sub", "A/sub/two"), deleted(true, 3))
        assertEquals(setOf("A/sub", "A/sub/two", "B", "B/file"), deleted(true, 3, true))
    }

    @Test fun deduplicateAliasesSeparateSameNamesAndOrderByEachView() {
        val rows = mutableMapOf<String, IndexRow>()
        val a = text("A/file.txt", 5)
        val b = text("B/file.txt", 9)
        rows["A/file.txt"] = IndexRow("A/file.txt", a.copy(id = "content://alias"))
        rows["A/file.txt"] = IndexRow("A/file.txt", a.copy(arrival = 20))
        rows["B/file.txt"] = IndexRow("B/file.txt", b)
        rows["A"] = IndexRow("A", a.copy(isDirectory = true))
        val value = IndexPolicy.snapshot("primary", rows.values, true, false)
        assertEquals(listOf(a.id, b.id), value.files.map { it.id })
        assertEquals(listOf(b.id, a.id), value.categories.getValue("文档").map { it.id })
        assertEquals(2, value.counts["文档"])
        assertFalse(IndexPolicy.rebuild("primary", "primary", 1, 1))
        assertTrue(IndexPolicy.rebuild("primary", "tree", 1, 1))
        assertTrue(IndexPolicy.rebuild("primary", "primary", 1, 2))
    }
}
