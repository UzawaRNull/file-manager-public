package dev.filemanager.downloadprobe

import org.junit.Assert.*
import org.junit.Test

class ArchivePathsTest {
    @Test fun nestedUnicodeAndDirectoryEntriesKeepTheirNames() {
        assertEquals(listOf("资料", "报名.pdf"), ArchivePaths.segments("资料/报名.pdf"))
        assertEquals(listOf("one", "two"), ArchivePaths.segments("one/two/"))
    }
    @Test fun traversalAbsoluteDriveAndAmbiguousPathsAreRejected() {
        val unsafe = listOf("../outside.pdf", "a/../../outside", "/outside", "C:/outside", "a\\..\\outside", ".", "..", "a/./b", "a//b", "a/../b", "a\u0000b", "", "/", "a/:b")
        unsafe.forEach { path ->
            try { ArchivePaths.segments(path); fail("Accepted unsafe path: $path") }
            catch (_: IllegalArgumentException) { /* expected */ }
        }
    }
    @Test fun localNamesCannotEscapeParent() {
        listOf("../escape", "a/b", "a\\b", ".", "..", "", " ", "nul\u0000name").forEach { name ->
            try { FileRepository.validateName(name); fail("Accepted unsafe name") }
            catch (_: IllegalArgumentException) { /* expected */ }
        }
        FileRepository.validateName("报名表 (1).pdf")
    }
}
