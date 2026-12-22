package dev.filemanager.downloadprobe

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Environment
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Real device filesystem tests, exclusively under uniquely named dedicated QA directories.
 * Foreground service lifecycle is deliberately tested separately from this isolated engine instance.
 */
class OperationEngineDeviceTest : IsolatedDeviceTest() {
    private lateinit var fixture: File
    private lateinit var privateFixture: File
    private lateinit var repo: FileRepository
    private lateinit var catalog: DeliveryCatalog
    private lateinit var engine: OperationEngine

    @Before fun setup() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val token = "qa-" + UUID.randomUUID()
        fixture = File(Environment.getExternalStorageDirectory(), "Download/FileManager-$token")
        check(fixture.mkdirs()) { "测试需要已授权的所有文件访问；没有修改用户文件" }
        privateFixture = File(base.filesDir, token).apply { mkdirs() }
        val isolated = object : ContextWrapper(base) {
            override fun getFilesDir(): File = privateFixture
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = base.getSharedPreferences("$token-$name", mode)
            override fun startForegroundService(service: Intent): ComponentName = ComponentName(base, TaskService::class.java)
        }
        repo = FileRepository(isolated)
        catalog = DeliveryCatalog(isolated, repo)
        engine = OperationEngine(isolated, repo, catalog)
        assertNotNull("Repo must have actual storage access", repo.stat(uri(fixture)))
    }

    @After fun cleanup() {
        if (::engine.isInitialized) {
            engine.tasks.value.filter { it.status in active }.forEach { engine.cancel(it.id) }
            waitFor { engine.tasks.value.none { it.status in active } }
        }
        // Both resolved paths are dedicated test directories, created by this test instance.
        if (::fixture.isInitialized && fixture.name.startsWith("FileManager-qa-") && fixture.canonicalPath.contains("/Download/")) fixture.deleteRecursively()
        if (::privateFixture.isInitialized && privateFixture.name.startsWith("qa-")) privateFixture.deleteRecursively()
    }

    @Test fun copyMoveAndRenamePreserveBytesAndUpdateQueueReferences() {
        val source = file("source/original.pdf", "PDF test payload\n".repeat(3000).toByteArray())
        val destination = directory("destination")
        catalog.enqueue(listOf(uri(source)))
        completed(engine.submit(TaskKind.COPY, listOf(uri(source)), uri(destination)))
        val copied = File(destination, source.name)
        assertArrayEquals(source.readBytes(), copied.readBytes())
        val movedDirectory = directory("moved")
        completed(engine.submit(TaskKind.MOVE, listOf(uri(source)), uri(movedDirectory)))
        val moved = File(movedDirectory, source.name)
        assertFalse(source.exists())
        assertArrayEquals(copied.readBytes(), moved.readBytes())
        assertEquals(uri(moved), catalog.queue().single().id)
        completed(engine.submit(TaskKind.RENAME_BATCH, listOf(uri(moved)), names = mapOf(uri(moved) to "renamed.pdf")))
        val renamed = File(movedDirectory, "renamed.pdf")
        assertFalse(moved.exists())
        assertEquals(uri(renamed), catalog.queue().single().id)
        assertTrue(catalog.queue().single().available)
    }

    @Test fun folderConflictsApplyRemainingWithoutReplacingExistingContents() {
        val one = file("source/alpha/a.txt", "alpha-new".toByteArray()).parentFile!!
        val two = file("source/beta/b.txt", "beta-new".toByteArray()).parentFile!!
        file("target/alpha/a.txt", "alpha-old".toByteArray())
        file("target/beta/b.txt", "beta-old".toByteArray())
        val task = engine.submit(TaskKind.COPY, listOf(uri(one), uri(two)), uri(File(fixture, "target")))
        waitFor { engine.conflict.value?.taskId == task }
        engine.resolveConflict(task, ConflictChoice.KEEP_BOTH, true)
        completed(task)
        assertEquals("alpha-old", File(fixture, "target/alpha/a.txt").readText())
        assertEquals("beta-old", File(fixture, "target/beta/b.txt").readText())
        assertEquals("alpha-new", File(fixture, "target/alpha (1)/a.txt").readText())
        assertEquals("beta-new", File(fixture, "target/beta (1)/b.txt").readText())
        assertNull(engine.conflict.value)
    }

    @Test fun normalDeleteRestoresAndPermanentDeletionOnlyAcceptsTrashEntries() {
        val source = file("original/report.pdf", "restore me".toByteArray())
        catalog.enqueue(listOf(uri(source)))
        completed(engine.submit(TaskKind.TRASH, listOf(uri(source))))
        assertFalse(source.exists())
        val trash = engine.trash().single()
        assertEquals(uri(source), trash.originalId)
        assertFalse("Trashed files must be unavailable to receiving apps", catalog.queue().single().available)
        assertEquals("restore me", repo.openRead(trash.id).bufferedReader().use { it.readText() })
        completed(engine.submit(TaskKind.RESTORE, listOf(trash.id)))
        assertEquals("restore me", source.readText())
        assertTrue("Restoration must reconnect the verified original reference", catalog.queue().single().available)
        assertTrue(engine.trash().isEmpty())
        try { engine.submit(TaskKind.DELETE, listOf(uri(source))); fail("Permanent delete accepted an ordinary file") }
        catch (_: IllegalArgumentException) { }
        completed(engine.submit(TaskKind.TRASH, listOf(uri(source))))
        val second = engine.trash().single()
        completed(engine.submit(TaskKind.DELETE, listOf(second.id)))
        assertNull(repo.stat(second.id))
        assertTrue(engine.trash().isEmpty())
    }

    @Test fun restoringAConflictKeepsBothAndReplacePreservesPreviousFileInTrash() {
        val source = file("original/report.txt", "original".toByteArray())
        completed(engine.submit(TaskKind.TRASH, listOf(uri(source))))
        file("original/report.txt", "new owner".toByteArray())
        val restore = engine.submit(TaskKind.RESTORE, listOf(engine.trash().single().id))
        waitFor { engine.conflict.value?.taskId == restore }
        engine.resolveConflict(restore, ConflictChoice.KEEP_BOTH, false)
        completed(restore)
        assertEquals("new owner", source.readText())
        assertEquals("original", File(source.parentFile, "report (1).txt").readText())
        val replacement = file("replacement/report.txt", "replacement".toByteArray())
        val copy = engine.submit(TaskKind.COPY, listOf(uri(replacement)), uri(source.parentFile!!))
        waitFor { engine.conflict.value?.taskId == copy }
        engine.resolveConflict(copy, ConflictChoice.REPLACE, false)
        completed(copy)
        assertEquals("replacement", source.readText())
        assertEquals("new owner", repo.openRead(engine.trash().single().id).bufferedReader().use { it.readText() })
    }

    @Test fun mergingKeepsUnrelatedChildrenAndRejectsConcurrentSubmission(){
        val fresh=file("source/group/new.txt","new".toByteArray())
        val old=file("destination/group/existing.txt","old".toByteArray())
        val id=engine.submit(TaskKind.COPY,listOf(uri(fresh.parentFile!!)),uri(old.parentFile!!.parentFile!!))
        waitFor {engine.conflict.value?.taskId==id}
        assertEquals("folders",engine.conflict.value?.kind)
        assertFalse(engine.conflict.value!!.canReplace)
        try {engine.submit(TaskKind.TRASH,listOf(uri(fresh)));fail("second operation")}catch(_:IllegalArgumentException){}
        engine.resolveConflict(id,ConflictChoice.MERGE,true)
        completed(id)
        assertEquals("old",old.readText())
        assertEquals("new",File(old.parentFile,"new.txt").readText())
        assertTrue(fresh.exists())
        try {engine.submit(TaskKind.TRASH,listOf(uri(fresh.parentFile!!),uri(fresh)));fail("overlap")}catch(_:IllegalArgumentException){}
    }

    @Test fun nativeArchiveListingAndExtraction() {
        val assets=InstrumentationRegistry.getInstrumentation().context.assets
        val output=directory("output")
        for(ext in listOf("rar","7z")){
            val source=file("bundle/sample.$ext",assets.open("controlled.$ext").use{it.readBytes()})
            val member=if(ext=="rar")"sample.txt" else "qq-dl-20261209-02.pdf"
            val data=if(ext=="rar")"controlled archive sample".toByteArray() else assets.open(member).use{it.readBytes()}
            val listed=mutableListOf<String>()
            repo.visitArchive(requireNotNull(repo.stat(uri(source)))){item,_->listed.add(item.path)}
            assertEquals(listOf(member),listed)
            completed(engine.submit(TaskKind.UNZIP,listOf(uri(source)),uri(output),mapOf(member to "")))
            assertArrayEquals(data,File(output,(if(ext=="rar")"sample" else "sample (1)")+"/$member").readBytes())
        }
    }

    @Test fun zipRoundTripRejectsTraversalAndLeavesNoPartialExtraction() {
        val document = file("bundle/资料/report.pdf", ByteArray(8192) { (it % 251).toByte() })
        file("bundle/note.txt", "offline roundtrip".toByteArray())
        val archiveDir = directory("archives")
        completed(engine.submit(TaskKind.ZIP, listOf(uri(File(fixture, "bundle"))), uri(archiveDir), mapOf("archive" to "sample.zip")))
        val archive = File(archiveDir, "sample.zip")
        val output = directory("output")
        completed(engine.submit(TaskKind.UNZIP, listOf(uri(archive)), uri(output)))
        assertArrayEquals(document.readBytes(), File(output, "sample/bundle/资料/report.pdf").readBytes())
        assertEquals("offline roundtrip", File(output, "sample/bundle/note.txt").readText())
        completed(engine.submit(TaskKind.UNZIP, listOf(uri(archive)), uri(output), mapOf("bundle/资料/report.pdf" to "")))
        assertArrayEquals(document.readBytes(), File(output, "sample (1)/bundle/资料/report.pdf").readBytes())
        assertFalse(File(output,"sample (1)/bundle/note.txt").exists())
        val malicious = File(archiveDir, "escape.zip")
        ZipOutputStream(malicious.outputStream()).use { zip -> zip.putNextEntry(ZipEntry("../escaped.txt")); zip.write("bad".toByteArray()); zip.closeEntry() }
        val rejected = finished(engine.submit(TaskKind.UNZIP, listOf(uri(malicious)), uri(output)))
        assertEquals(TaskStatus.FAILED, rejected.status)
        assertFalse(File(output, "escape").exists())
        assertFalse(File(output, "escaped.txt").exists())
        assertFalse(File(fixture, "escaped.txt").exists())
        assertTrue(output.listFiles()!!.none { it.name.startsWith(".fm-") })
        val truncated = File(archiveDir, "truncated.zip")
        val archiveBytes = archive.readBytes()
        truncated.writeBytes(archiveBytes.copyOf(archiveBytes.size - 22))
        assertEquals(TaskStatus.FAILED, finished(engine.submit(TaskKind.UNZIP, listOf(uri(truncated)), uri(output))).status)
        assertFalse(File(output, "truncated").exists())
    }

    @Test fun cancellationCleansStagingAndRetryProducesTheWholeFile() {
        val source = file("large/large.bin", byteArrayOf())
        RandomAccessFile(source, "rw").use { it.setLength(64L * 1024 * 1024) }
        val target = directory("cancel-target")
        val task = engine.submit(TaskKind.COPY, listOf(uri(source)), uri(target))
        waitFor { engine.tasks.value.first { it.id == task }.bytesDone > 0 }
        engine.cancel(task)
        assertEquals(TaskStatus.CANCELLED, finished(task).status)
        waitFor { target.listFiles()!!.none { it.name.startsWith(".fm-") } }
        assertFalse(File(target, source.name).exists())
        assertTrue(source.exists())
        engine.retry(task)
        completed(task)
        assertEquals(source.length(), File(target, source.name).length())
        assertArrayEquals(hash(source), hash(File(target, source.name)))
    }

    @Test fun interactiveFailureWaitsForSkipThenRetriesOnlyUnfinished(){
        val source=file("source/item.txt","test".toByteArray())
        val dest=File(fixture,"absent")
        val id=engine.submit(TaskKind.COPY,listOf(uri(source)),uri(dest),interactive=true)
        val until=System.currentTimeMillis()+10000
        while(engine.problem.value==null && System.currentTimeMillis()<until)Thread.sleep(20)
        assertEquals(id,engine.problem.value?.id)
        assertEquals(TaskStatus.RUNNING,engine.tasks.value.first{it.id==id}.status)
        engine.resolveError(id,OperationEngine.Resolution.SKIP,true)
        assertEquals(TaskStatus.FAILED,finished(id).status)
        assertTrue(source.exists())
        dest.mkdir()
        engine.retry(id)
        completed(id)
        assertEquals("test",File(dest,source.name).readText())
        engine.abandon(id)
        assertTrue(engine.tasks.value.none{it.id==id})
    }

    @Test fun invalidDestinationFailsWithoutDeletingSourceAndCanRetry() {
        val source = file("source/safe.txt", "keep safe".toByteArray())
        val missing = File(fixture, "will-exist")
        val task = engine.submit(TaskKind.MOVE, listOf(uri(source)), uri(missing))
        assertEquals(TaskStatus.FAILED, finished(task).status)
        assertEquals("keep safe", source.readText())
        missing.mkdir()
        engine.retry(task)
        completed(task)
        assertFalse(source.exists())
        assertEquals("keep safe", File(missing, source.name).readText())
    }

    @Test fun selfDescendantAndProtectedPathsAreRejectedWithoutSourceLoss() {
        val source = file("folder/document.txt", "preserve".toByteArray()).parentFile!!
        val child = File(source, "child").apply { mkdir() }
        val task = finished(engine.submit(TaskKind.MOVE, listOf(uri(source)), uri(child)))
        assertEquals(TaskStatus.FAILED, task.status)
        assertEquals("preserve", File(source, "document.txt").readText())
        assertNull(repo.stat("file:///storage/emulated/0/Download/../Android/data"))
        val root = repo.roots().first()
        try { repo.rename(root.id, "renamed-root"); fail("Storage root rename must be rejected") }
        catch (_: IllegalArgumentException) { }
        val trashRoot = File(Uri.parse(repo.trashRoot().id).path!!)
        val link = File(trashRoot, "unsafe-link")
        android.system.Os.symlink(source.absolutePath, link.absolutePath)
        assertNull("Symbolic links must not be followed", repo.stat(uri(link)))
        link.delete()
    }

    private fun directory(path: String) = File(fixture, path).apply { mkdirs() }
    private fun file(path: String, bytes: ByteArray) = File(fixture, path).apply { parentFile!!.mkdirs(); writeBytes(bytes) }
    private fun uri(file: File) = Uri.fromFile(file).toString()
    @Test fun independentTrashChildrenAndParentRecreation(){
        val parent=File(fixture,"parent").apply{mkdir()}
        val dir=File(parent,"tree").apply{mkdir()}
        val nested=File(dir,"nested").apply{mkdir()}
        val first=File(nested,"one.txt").apply{writeText("keep")}
        val second=File(nested,"two.txt").apply{writeText("discard")}
        val third=File(dir,"three.txt").apply{writeText("untouched")}
        completed(engine.submit(TaskKind.TRASH,listOf(Uri.fromFile(dir).toString())))
        check(parent.delete())
        val root=engine.trash().single()
        val child=engine.trashChildren(root.id).first{it.name=="nested"}
        val files=engine.trashChildren(child.id)
        completed(engine.submit(TaskKind.RESTORE,listOf(files.first{it.name==first.name}.id)))
        assertEquals("keep",first.readText())
        completed(engine.submit(TaskKind.DELETE,listOf(files.first{it.name==second.name}.id)))
        assertFalse(second.exists())
        assertTrue(engine.trashChildren(child.id).isEmpty())
        assertEquals(9L,engine.trash().single().size)
        val other=engine.trashChildren(root.id).first{it.name==third.name}
        completed(engine.submit(TaskKind.RESTORE,listOf(other.id)))
        assertEquals("untouched",third.readText())
        completed(engine.submit(TaskKind.DELETE,listOf(root.id)))
        assertTrue(engine.trash().isEmpty())
        assertTrue(first.exists())
    }

    private fun completed(id: String) { val result = finished(id); assertEquals(result.message, TaskStatus.COMPLETED, result.status) }
    private fun finished(id: String): FileTask {
        waitFor { engine.tasks.value.firstOrNull { it.id == id }?.status !in active }
        return engine.tasks.value.first { it.id == id }
    }
    private fun waitFor(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + 90_000_000_000L
        while (!predicate()) { if (System.nanoTime() > deadline) fail("Timed out. Tasks: ${if (::engine.isInitialized) engine.tasks.value else "not initialized"}"); Thread.sleep(10) }
    }
    private fun hash(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val buffer = ByteArray(128 * 1024); while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) } }
        return digest.digest()
    }
    companion object { private val active = setOf(TaskStatus.QUEUED, TaskStatus.RUNNING, TaskStatus.WAITING_CONFLICT) }
}
