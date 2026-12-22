package dev.filemanager.downloadprobe

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class IndexStorageDeviceTest : IsolatedDeviceTest() {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FmApplication
    private fun id(file: File) = Uri.fromFile(file).toString()

    @Test fun interruptedEnumerationCannotPruneExistingRowsAndNextLoadRetries() {
        val token = UUID.randomUUID().toString()
        val name = "interrupted-$token.db"
        val path = "Download/IndexQA-$token.txt"
        val marker = IndexRow(path, FileEntry(id(File(Environment.getExternalStorageDirectory(), path)),
            "IndexQA-$token.txt", null, "text/plain", 0L, 123L, false, true))
        try {
            IndexDatabase(app, name).use { db ->
                db.enter("primary")
                db.store(listOf(marker))
                val request = IndexRequest("primary", emptySet(), emptyMap(), true, true, 1L)
                val scanner = IndexScanner(app, db)
                try {
                    scanner.sync(request, IndexSnapshot(scope = "primary"), { true }, { 2L }, {})
                    fail("An obsolete grant generation cannot commit a completed scan")
                } catch (_: java.util.concurrent.CancellationException) {
                    assertEquals(marker, db.read()[path])
                    assertEquals("0", db.metadata("verified"))
                }
            }
            IndexDatabase(app, name).use { db ->
                val scanner = IndexScanner(app, db)
                val request = IndexRequest("primary", emptySet(), emptyMap(), false, true, 2L)
                scanner.sync(request, IndexSnapshot(scope = "primary"), { true }, { 2L }, {})
                assertEquals(1, scanner.fullScans)
                assertFalse(db.read().containsKey(path))
                assertTrue(db.metadata("verified")!!.toLong() > 0L)
            }
        } finally {
            app.deleteDatabase(name)
        }
    }

    @Test fun reopenInterruptedBatchAndInvalidateOnlyDerivedRows() {
        val token = UUID.randomUUID().toString()
        val name = "index-qa-$token.db"
        val original = File(app.filesDir, token)
        check(original.createNewFile())
        try {
            original.writeText("untouched")
            val row = IndexRow("A/item.txt", FileEntry("file:///A/item.txt", "item.txt", "file:///A",
                "text/plain", 8, 100L, false, true, 120L, "QQ"), 120L, 24L)
            IndexDatabase(app, name).use { db ->
                db.enter("first")
                db.store(listOf(row), metadata = mapOf("verified" to "0"))
            }
            IndexDatabase(app, name).use { db ->
                db.enter("first")
                assertEquals("0", db.metadata("verified"))
                assertEquals(row, db.read(first = true)[row.path])
                db.store(listOf(row.copy(added = 140L)))
                assertEquals(140L, db.read().getValue(row.path).added)
                db.store(emptyList(), setOf(row.path))
                assertTrue(db.read().isEmpty())
                db.store(listOf(row))
                db.enter("second")
                assertTrue(db.read().isEmpty())
                db.store(listOf(row))
                db.writableDatabase.version = IndexDatabase.VERSION + 1
            }
            IndexDatabase(app, name).use { db ->
                assertTrue(db.read().isEmpty())
                assertEquals(IndexDatabase.VERSION, db.readableDatabase.version)
            }
            assertEquals("untouched", original.readText())
        } finally {
            original.delete()
            app.deleteDatabase(name)
        }
    }

    @Test fun incrementalLoopObservesEditsMovesAndDeletedSubtreesWithoutRescanning() {
        val root = File(Environment.getExternalStorageDirectory(), "Download/IndexQA-" + UUID.randomUUID())
        check(root.mkdir())
        val index = app.index
        try {
            val dir = File(root, "A").apply { check(mkdir()) }
            val first = File(dir, "one.txt").apply { writeText("a") }
            File(dir, ".hidden").writeText("excluded")
            File(dir, "old.log").writeText("excluded")
            File(dir, "cache").apply { check(mkdir()) }.resolve("item.txt").writeText("excluded")
            fun inTest() = index.read().filter { it.id.startsWith(id(root) + "/") }
            index.changed(id(root))
            assertEquals(id(first), inTest().single().id)
            val scans = index.fullScans
            val edited = first.apply { writeText("updated") }
            index.changed(id(edited))
            val before = inTest().single()
            assertEquals(7L, before.size)
            val renamed = app.repo.rename(before.id, "renamed.txt")
            assertEquals(renamed.id, inTest().single().id)
            val moved = File(root, "B")
            check(dir.renameTo(moved))
            index.changed(id(dir), id(moved))
            val after = inTest().single()
            assertEquals(id(File(moved, "renamed.txt")), after.id)
            assertTrue(index.state.value.categories.getValue("文档").any { it.id == after.id })
            assertTrue(index.contains(after.id))
            val token = app.catalog.documentIdFor("recent", after.id)
            val document = DocumentsContract.buildDocumentUri(DeliveryDocumentsProvider.AUTHORITY, token)
            app.contentResolver.openInputStream(document)!!.bufferedReader().use { assertEquals("updated", it.readText()) }
            check(moved.deleteRecursively())
            index.changed(id(moved))
            assertTrue(inTest().isEmpty())
            assertFalse(index.contains(after.id))
            assertEquals(scans, index.fullScans)
        } finally {
            root.deleteRecursively()
            index.changed(id(root))
        }
    }
}
