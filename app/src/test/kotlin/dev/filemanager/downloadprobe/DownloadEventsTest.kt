package dev.filemanager.downloadprobe

import org.junit.Assert.*
import org.junit.Test

/** T-20/21, T-65–67. These are provider facts, not synthetic proof of real OEM downloads. */
class DownloadEventsTest {
    private val app = "dev.filemanager.downloadprobe"
    private val chrome = "com.android.chrome"
    private val qq = "com.tencent.mobileqq"
    private val wechat = "com.tencent.mm"
    private val row = DownloadRow(1, 11, 11, "Download/example.pdf", 10L, chrome, false, false, true)
    private val remote = TransferEvidence.NETWORK

    @Test fun corroboratesSourceAndEventWithoutAssumingAllImagesAreCaptures() {
        for ((owner, path) in listOf(
            qq to "Android/media/com.tencent.mobileqq/Tencent/QQfile_recv/文档.pdf",
            qq to "Tencent/QQfile_recv/文件.pdf", wechat to "Tencent/MicroMsg/Download/报告.docx",
            chrome to "Download/app.apk", chrome to "Download/export.zip", chrome to "Download/picture.jpg"
        )) assertTrue(path, row.copy(path = path, owner = owner, download = false).supported(app))
        assertTrue(row.copy(owner = "another.app", evidence = remote).supported(app))
        assertTrue(row.copy(owner = null, evidence = remote).supported(app))
        assertTrue(row.copy(owner = null, path = "Documents/book.pdf", download = false, evidence = remote).supported(app))
    }

    @Test fun singleOrContradictorySignalsStaySilent() {
        for (owner in listOf(null, "other.app", "cn.wps.moffice_eng", "com.google.android.apps.nbu.files", app))
            assertFalse(row.copy(owner = owner).supported(app))
        assertFalse(row.copy(path = "Music/book.pdf", download = false).supported(app))
        assertFalse(row.copy(owner = app, evidence = remote).supported(app))
        assertFalse(row.copy(owner = wechat, path = "Tencent/MicroMsg/files/a.docx").supported(app))
        assertFalse(row.copy(owner = chrome, path = "Tencent/QQfile_recv/other.pdf").supported(app))
        assertFalse(row.copy(pending = true).supported(app))
        assertFalse(row.copy(trashed = true).supported(app))
        assertFalse(row.copy(size = 0).supported(app))
        for (bad in listOf("DCIM/Camera/a.jpg", "Pictures/Screenshots/1.png", "Movies/Screen recordings/x.mp4",
            "Download/ScreenRecord_1.mp4", "Download/截屏001.png", "Download/thumbNails/x.jpg",
            "Download/.dir/a.txt", "Download/a.log", "Download/a.tmp", "Download/z.crdownload",
            "Download/../a", "Download/cache/a.apk", "Download/Trash/z", "Android/data/a/z", "/Download/a",
            "Tencent/MicroMsg/Download/image2/a.jpg"))
            assertFalse(bad, row.copy(path = bad, evidence = remote).supported(app))
    }

    @Test fun localExportNeedsExplicitProviderAndMatchingOrigin() {
        val copy = TransferEvidence.from("content://$qq.fileprovider/files/book", qq)
        assertEquals(TransferEvidence.SAVED_COPY, copy)
        assertTrue(row.copy(owner = qq, evidence = copy).supported(app))
        assertEquals(TransferEvidence.NONE, TransferEvidence.from(null, qq))
        assertEquals(remote, TransferEvidence.from("https://example.invalid/path?opaque=value", null))
        for (value in listOf("https:", "file:///Download/file", "content://another.app/file", "bad url"))
            assertEquals(TransferEvidence.CONFLICT, TransferEvidence.from(value, qq))
    }

    private val events = DownloadEvents()
    private var stamp = MediaStamp("primary-1", 10, "all")
    private fun collect(vararg rows: DownloadRow) {
        val lower = events.checkpoint?.generation
        events.read({ stamp }) { from, to ->
            assertEquals(lower, from)
            assertEquals(stamp.generation, to)
            rows.toList()
        }
    }
    private fun delta(generation: Long, vararg rows: DownloadRow) {
        stamp = stamp.copy(generation = generation)
        collect(*rows)
    }

    @Test fun firstStartAndResetsNeverBackfillOrKeepOldCandidates() {
        collect(row)
        assertTrue(events.candidates.isEmpty())
        delta(11, row)
        assertEquals(listOf(row), events.candidates.toList())
        stamp = stamp.copy(access = "limited", generation = 12)
        collect(row)
        assertTrue(events.candidates.isEmpty())
        delta(13, row.copy(modified = 13))
        assertTrue(events.candidates.isEmpty())
        stamp = stamp.copy(version = "rebuilt")
        collect(row)
        delta(2, row)
        assertEquals(2L, events.checkpoint!!.generation)
        assertTrue(events.candidates.isEmpty())
    }

    @Test fun failureAndInFlightResetDoNotConsumeDelta() {
        collect()
        val original = stamp
        stamp = stamp.copy(generation = 11)
        assertThrows(IllegalStateException::class.java) { events.read({ stamp }) { _, _ -> error("null cursor") } }
        assertEquals(original, events.checkpoint)
        events.read({ stamp }) { _, _ -> stamp = stamp.copy(access = "revoked"); listOf(row) }
        assertTrue(events.candidates.isEmpty())
        assertEquals(stamp, events.checkpoint)
    }

    @Test fun pendingTemporaryAndPartialWritesCompleteOnlyOnceAndNeverFollowAnOrdinaryMove() {
        collect()
        delta(11, row.copy(path = "Download/.pending-x", pending = true))
        delta(12, row.copy(modified = 12, path = "Download/example.pdf.part"))
        assertTrue(events.candidates.isEmpty())
        delta(13, row.copy(modified = 13))
        assertEquals(1, events.candidates.size)
        delta(14, row.copy(modified = 14, size = 20))
        assertEquals(20L, events.candidates.single().size)
        delta(15, row.copy(modified = 15, path = "Download/renamed.pdf"))
        assertTrue(events.candidates.isEmpty())
    }

    @Test fun firstVisiblePublicationAfterSkippedGenerationDoesNotReplayOnEditOrTrashRestore() {
        collect()
        delta(12)
        delta(13, row.copy(modified = 13))
        assertEquals(1L, events.candidates.single().id)
        events.finish(1)
        delta(14, row.copy(modified = 14))
        delta(15, row.copy(id = 2, added = 15, modified = 15, trashed = true))
        delta(16, row.copy(id = 2, added = 15, modified = 16))
        assertTrue(events.candidates.isEmpty())
    }

    @Test fun coalescingOverwritesAndIndependentSameNames() {
        collect()
        val other = row.copy(id = 2, path = "Download/sub/example.pdf")
        val next = row.copy(id = 3, added = 12, modified = 12)
        delta(11, row, row, other, next)
        assertEquals(setOf(1L, 2L), events.candidates.map { it.id }.toSet())
        events.finish(1)
        events.finish(2)
        delta(12, next)
        assertEquals(next, events.candidates.single())
        events.finish(3)
        delta(13, next.copy(modified = 13, evidence = remote))
        assertTrue(events.candidates.isEmpty())
        delta(14, next.copy(modified = 14, pending = true))
        delta(15, next.copy(modified = 15))
        assertTrue(events.candidates.isEmpty())
        delta(16, next.copy(modified = 16, pending = true))
        delta(17, next.copy(modified = 17, evidence = remote))
        assertEquals(3L, events.candidates.single().id)
        events.finish(3)
        delta(17, next)
        delta(18, next.copy(modified = 18, evidence = remote))
        assertTrue(events.candidates.isEmpty())
    }
}
