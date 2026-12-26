package dev.filemanager.downloadprobe

import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID

/** T-09 real service/background check. The host runner controls and records offline networking.
 * No mock Context or service: this uses the application's actual OperationEngine and TaskService.
 */
@RunWith(AndroidJUnit4::class)
class BackgroundTaskDeviceTest : IsolatedDeviceTest() {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun realServiceCompletesOfflineCopyWhileActivityIsBackgrounded() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as FmApplication
        val settings = app.getSharedPreferences("settings", 0)
        val hadSetup = settings.contains("setup_done")
        val originalMonitoring = settings.all["monitoring"] as? Boolean
        val originalSetup = settings.getBoolean("setup_done", false)
        val runId = UUID.randomUUID().toString()
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile
        val root = File(downloads, "FileManager-qa-background-$runId")
        val source = File(root, "source.bin")
        val destination = File(root, "target")
        val manager = app.getSystemService(NotificationManager::class.java)
        // On API 37 a system Aggregate_SilentSection summary (id 1) may
        // inherit file_tasks long after the service is gone. Check the exact
        // untagged TaskService progress id on both sides of the transfer.
        fun hasProgress()=manager.activeNotifications.any {
            it.id==2001 && it.tag==null && it.notification.channelId=="file_tasks"
        }
        var ownTask: String? = null
        var scenario: ActivityScenario<MainActivity>? = null
        var foregroundActivity: MainActivity? = null
        try {
            assertTrue("Do not interfere with another running file task", app.operations.tasks.value.none { it.status in ACTIVE })
            check(root.mkdirs()) { "Dedicated QA root could not be created" }
            check(destination.mkdir())
            // A large sparse sample keeps memory bounded while exercising real streaming copy and verification.
            RandomAccessFile(source, "rw").use { file ->
                file.setLength(192L * 1024 * 1024)
                file.seek(0); file.write("FM-T09-$runId".toByteArray())
                val tail = "end-of-dedicated-background-sample".toByteArray()
                file.seek(file.length() - tail.size); file.write(tail)
            }
            assertNotNull("All-files access must be granted by the test setup", app.repo.stat(Uri.fromFile(source).toString()))
            // Test the real copy service without leaving a download monitor watching the
            // next test's 100-file discovery fixture (Android caps notifications per UID).
            settings.edit().putBoolean("setup_done", true).putBoolean("monitoring", false).commit()
            scenario = ActivityScenario.launch(Intent(app, MainActivity::class.java).putExtra("open_tasks", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            scenario.onActivity { foregroundActivity = it }
            await(20_000, "Activity foreground") { foregroundActivity?.hasWindowFocus() == true }
            val startedAt = SystemClock.elapsedRealtime()
            val taskId = app.operations.submit(TaskKind.COPY, listOf(Uri.fromFile(source).toString()), Uri.fromFile(destination).toString())
            ownTask = taskId
            await(15_000, "Actual TaskService notification") {
                hasProgress() &&
                    app.operations.tasks.value.first { it.id == taskId }.status in ACTIVE
            }
            instrumentation.runOnMainSync {
                assertTrue("Task must really leave the foreground", foregroundActivity!!.moveTaskToBack(true))
            }
            await(10_000, "Activity background") { foregroundActivity?.hasWindowFocus() == false }
            await(180_000, "Background copy completion") { app.operations.tasks.value.first { it.id == taskId }.status !in ACTIVE }
            val completed = app.operations.tasks.value.first { it.id == taskId }
            assertEquals(completed.message, TaskStatus.COMPLETED, completed.status)
            assertEquals(1, completed.completed)
            assertFalse("Completion must occur before bringing the Activity back", foregroundActivity!!.hasWindowFocus())
            val copied = File(destination, source.name)
            assertEquals(source.length(), copied.length())
            val expectedHash = hash(source)
            val actualHash = hash(copied)
            assertArrayEquals(expectedHash, actualHash)
            await(10_000, "Completed task service notification removed") {
                !hasProgress()
            }
            // FILE-05 reports background completion silently. TASK-04 excludes completed history.
            await(10000,"Silent completion with a destination shortcut"){
                manager.activeNotifications.any{it.tag==taskId && it.notification.channelId=="task_results" &&
                    it.notification.contentIntent!=null && it.notification.extras.getString("android.title")=="复制已完成"}
            }
            manager.cancel(taskId,2002)
            val returning = Intent(app, MainActivity::class.java).putExtra("open_tasks", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            // singleTop reuses the Activity through onNewIntent; startActivitySync waits for a
            // newly created Activity and can time out even when the existing window is visible.
            instrumentation.runOnMainSync { app.startActivity(returning) }
            await(20_000, "Activity returns to foreground") { foregroundActivity?.hasWindowFocus() == true }
            compose.waitUntil(20_000) { compose.onAllNodesWithText("后台任务").fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasTestTag("task-$taskId")).assertDoesNotExist()
            Log.i("V1BackgroundQA", "task=$taskId service=real background=true completed=1 bytes=${source.length()} sha256=${expectedHash.joinToString("") { "%02x".format(it) }} elapsed_ms=${SystemClock.elapsedRealtime() - startedAt} returned_status=COMPLETED")
        } finally {
            ownTask?.let { taskId ->
                if (app.operations.tasks.value.firstOrNull { it.id == taskId }?.status in ACTIVE) app.operations.cancel(taskId)
                await(30_000, "Own task cleanup") { app.operations.tasks.value.firstOrNull { it.id == taskId }?.status !in ACTIVE }
            }
            scenario?.close()
            val edit = settings.edit()
            if (hadSetup) edit.putBoolean("setup_done", originalSetup) else edit.remove("setup_done")
            if (originalMonitoring == null) edit.remove("monitoring") else edit.putBoolean("monitoring", originalMonitoring)
            edit.commit()
            require(root.canonicalPath.startsWith(downloads.canonicalPath + File.separator))
            require(root.name == "FileManager-qa-background-$runId")
            root.deleteRecursively()
        }
    }

    private fun await(timeoutMs: Long, label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            if (SystemClock.elapsedRealtime() >= deadline) fail("Timed out waiting for $label")
            SystemClock.sleep(20)
        }
    }
    private fun hash(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
        }
        return digest.digest()
    }
    companion object { private val ACTIVE = setOf(TaskStatus.QUEUED, TaskStatus.RUNNING, TaskStatus.WAITING_CONFLICT) }
}
