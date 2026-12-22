package dev.filemanager.downloadprobe

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class WorkspaceStorageDeviceTest : IsolatedDeviceTest() {
    private val token = "qa-workspace-" + UUID.randomUUID()
    private lateinit var privateArea: File
    private lateinit var publicArea: File
    private lateinit var repo: FileRepository
    private lateinit var catalog: DeliveryCatalog
    private lateinit var engine: OperationEngine
    private lateinit var isolated: Context
    private var readGrant: Uri? = null
    private var failStart = false
    private val active = setOf(TaskStatus.RUNNING, TaskStatus.WAITING_CONFLICT, TaskStatus.QUEUED)
    private fun id(file: File) = Uri.fromFile(file).toString()

    @Before fun setup() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        privateArea = File(base.filesDir, token).apply { check(mkdir()) }
        publicArea = File(Environment.getExternalStorageDirectory(), "Download/$token").apply { check(mkdirs()) }
        isolated = object : ContextWrapper(base) {
            override fun getFilesDir() = privateArea
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                base.getSharedPreferences("$token-$name", mode)
            override fun startForegroundService(service: Intent): ComponentName {
                check(!failStart) { "测试用后台启动失败" }
                return ComponentName(base, TaskService::class.java)
            }
            // Exercise revocation with exactly one simulated picker grant; reads use the real provider.
            override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int): Int =
                if (uri == readGrant && modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION) PackageManager.PERMISSION_GRANTED
                else PackageManager.PERMISSION_DENIED
        }
        repo = FileRepository(isolated)
        catalog = DeliveryCatalog(isolated, repo)
        engine = OperationEngine(isolated, repo, catalog)
    }

    private fun await(block: () -> Boolean) {
        val end = android.os.SystemClock.elapsedRealtime() + 10000
        while (!block()) {
            check(android.os.SystemClock.elapsedRealtime() < end) { engine.tasks.value.toString() }
            Thread.sleep(20)
        }
    }

    private fun complete(task: String): FileTask {
        await { engine.tasks.value.any { it.id == task && it.status !in active } }
        return engine.tasks.value.single { it.id == task }.also { assertEquals(it.message, TaskStatus.COMPLETED, it.status) }
    }

    @After fun cleanup() {
        if (::engine.isInitialized) {
            engine.tasks.value.filter { it.status in active }.forEach { engine.cancel(it.id) }
            await { engine.tasks.value.none { it.status in active } }
        }
        if (::publicArea.isInitialized && publicArea.canonicalFile.name == token && publicArea.parentFile?.name == "Download")
            publicArea.deleteRecursively()
        if (::privateArea.isInitialized && privateArea.canonicalFile.name == token) privateArea.deleteRecursively()
    }

    @Test fun privateDirectoryIsolatedFromDiscoveryAndProtectedFromRootMutation() {
        val workspace = repo.workspaceRoot()
        assertEquals("工作区", workspace.name)
        assertEquals(repo.workspaceId, workspace.id)
        assertNull(repo.stat(workspace.id)?.parentId)
        assertTrue(repo.roots().none { repo.isWorkspace(it.id) })
        assertFalse(repo.isWorkspace(workspace.id + "-sibling"))
        assertNull(repo.stat(id(File(privateArea, "operations.json"))))
        assertTrue(runCatching { repo.rename(workspace.id, "moved") }.isFailure)
        assertTrue(runCatching { repo.delete(workspace.id) }.isFailure)
        assertTrue(runCatching { repo.deleteEmpty(workspace.id) }.isFailure)
        val original = File(publicArea, "report.txt").apply { writeText("private") }
        catalog.recordDownload(id(original))
        val oldGrant = catalog.documentId(id(original))
        complete(engine.submit(TaskKind.MOVE, listOf(id(original)), workspace.id))
        val moved = repo.list(workspace.id).single()
        assertTrue(repo.isWorkspace(moved.id))
        assertFalse(repo.removable(moved.id))
        assertTrue(catalog.recent().isEmpty())
        assertTrue(catalog.discover().none { repo.isWorkspace(it.id) })
        assertTrue(repo.allFiles(search = true).none { repo.isWorkspace(it.id) })
        assertEquals(moved, repo.allFiles(workspace.id, search = true).single())
        assertTrue(runCatching { catalog.resolve(oldGrant) }.isFailure)
        assertTrue(runCatching { catalog.documentIdFor("recent", moved.id) }.isFailure)
        catalog.enqueue(listOf(moved.id))
        assertTrue(catalog.queue().single().available)
        complete(engine.submit(TaskKind.TRASH, listOf(moved.id)))
        assertFalse(catalog.queue().single().available)
        complete(engine.submit(TaskKind.RESTORE, listOf(engine.trash().single().id)))
        assertTrue(catalog.queue().single().available)
        assertEquals("private", repo.openRead(moved.id).bufferedReader().use { it.readText() })
    }

    @Test fun importsCopyOriginalsToCurrentDirectoryAndHonorConflictsAndTemporaryReads() {
        val root = repo.workspaceRoot()
        val folder = repo.create(root.id, "资料", DocumentsContract.Document.MIME_TYPE_DIR)
        val fileA = File(publicArea, "A.txt").apply { writeText("alpha") }
        val fileB = File(publicArea, "B.txt").apply { writeText("beta") }
        val both = listOf(id(fileA), id(fileB))
        complete(engine.submit(TaskKind.COPY, both, folder.id))
        val again = engine.submit(TaskKind.COPY, both, folder.id)
        await { engine.conflict.value?.taskId == again }
        engine.resolveConflict(again, ConflictChoice.KEEP_BOTH, true)
        complete(again)
        assertEquals(setOf("A.txt", "B.txt", "A (1).txt", "B (1).txt"), repo.list(folder.id).map { it.name }.toSet())
        assertEquals("alpha", fileA.readText())
        assertEquals("beta", fileB.readText())
        val uri = DeliveryDocumentsProvider.uriFor(id(fileA))
        val picked = repo.pickedId(uri)
        assertNull(repo.stat(picked))
        readGrant = uri
        assertFalse(requireNotNull(repo.stat(picked)).canWrite)
        assertTrue(runCatching { engine.submit(TaskKind.MOVE, listOf(picked), root.id) }.isFailure)
        assertTrue(runCatching { engine.submit(TaskKind.COPY, listOf(picked), id(publicArea)) }.isFailure)
        complete(engine.submit(TaskKind.COPY, listOf(picked), root.id))
        readGrant = null
        assertNull(repo.stat(picked))
        assertTrue(runCatching { repo.openRead(picked).close() }.isFailure)
        fileA.writeText("new")
        val imported = repo.list(root.id).single { it.name == "A.txt" }
        assertEquals("alpha", repo.openRead(imported.id).bufferedReader().use { it.readText() })
    }

    @Test fun fullExportIncludesHiddenSubtreesAndEmptyDirectoriesAndSeparatesBackups() {
        val root = repo.workspaceRoot()
        val dir = File(requireNotNull(Uri.parse(root.id).path))
        check(File(dir, ".secret/empty").mkdirs())
        File(dir, ".secret/.note").writeText("abc")
        File(dir, "visible").writeText("data")
        assertEquals(WorkspaceStats(2, 2, 7L), repo.workspaceStats())
        val name = "工作区备份_20261222_160000"
        val names = mapOf(root.id to name)
        assertTrue(runCatching { engine.submit(TaskKind.COPY, listOf(root.id), root.id, names) }.isFailure)
        repeat(2) { i ->
            val task = complete(engine.submit(TaskKind.COPY, listOf(root.id), id(publicArea), names))
            assertTrue(task.isWorkspaceExport)
            val expected = File(publicArea, if (i == 0) name else "$name (1)")
            assertEquals(id(expected), engine.latestOutput(task.id))
            assertTrue(File(expected, ".secret/empty").isDirectory)
            assertEquals("abc", File(expected, ".secret/.note").readText())
            assertEquals("data", File(expected, "visible").readText())
            assertEquals(7L, task.bytesDone)
        }
        assertEquals(WorkspaceStats(2, 2, 7L), repo.workspaceStats())
    }

    @Test fun backupRetryAfterRestartReusesTheExactDirectoryAndRechecksIdentity() {
        val root = repo.workspaceRoot()
        val dir = File(requireNotNull(Uri.parse(root.id).path))
        File(dir, ".first").writeText("one")
        File(dir, "second").writeText("two")
        val name = "工作区备份_20261222_160000"
        failStart = true
        val task = engine.submit(TaskKind.COPY, listOf(root.id), id(publicArea), mapOf(root.id to name))
        assertEquals(TaskStatus.FAILED, engine.tasks.value.single().status)
        val backup = File(publicArea, name)
        assertTrue(backup.isDirectory)
        val conflict = File(backup, ".first").apply { writeText("changed") }
        failStart = false
        engine = OperationEngine(isolated, repo, catalog)
        assertTrue(engine.tasks.value.single().isWorkspaceExport)
        engine.retry(task)
        await { engine.conflict.value?.taskId == task }
        engine.resolveConflict(task, ConflictChoice.KEEP_BOTH, false)
        complete(task)
        assertEquals("changed", conflict.readText())
        assertEquals("one", File(backup, ".first (1)").readText())
        assertEquals("two", File(backup, "second").readText())
        assertEquals(id(backup), engine.latestOutput(task))
        assertEquals(1, publicArea.listFiles()!!.size)
    }
}
