package dev.filemanager.downloadprobe

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Paint
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import android.app.Instrumentation
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Environment
import android.util.Base64
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** T-01/02, T-20–22, T-65–70. The shell writes real MediaStore rows under its own UID.
 * The synthetic transfer marker exercises the public provider, not a QQ or browser adaptation. */
@RunWith(AndroidJUnit4::class)
class MonitorControlledDeviceTest : IsolatedDeviceTest() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as FmApplication
    private val base = "content://media/external_primary/downloads"
    private val runId = UUID.randomUUID().toString()
    private val root = "Download/qa-monitor-$runId"
    private val rows = mutableListOf<Long>()

    private fun shell(command: String): String {
        // UiAutomation tokenizes command arguments. Pipe the script over stdin to preserve quoting and PDF bytes.
        val pipes = instrumentation.uiAutomation.executeShellCommandRw("sh")
        ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use {
            it.write(("exec 2>&1\n$command\nexit\n").toByteArray())
        }
        val response = ParcelFileDescriptor.AutoCloseInputStream(pipes[0])
            .bufferedReader().use { it.readText() }
        check("Error" !in response && "Exception" !in response && "[ERROR]" !in response) { response }
        return response
    }

    private fun insert(folder: String, name: String, remote: Boolean = true, pending: Boolean = false): Long {
        val relative = "$root/$folder/"
        val marker = if (remote) " --bind 'download_uri:s:https\\://example.invalid/sample'" else ""
        shell("content insert --uri $base --bind _display_name:s:$name --bind relative_path:s:$relative " +
            "--bind mime_type:s:application/pdf --bind is_pending:i:${if (pending) 1 else 0}$marker")
        val result = shell("content query --uri $base?includePending=1 --projection _id " +
            "--where \"relative_path='$relative' AND _display_name='$name'\"")
        val id = Regex("_id=([0-9]+)").findAll(result).single().groupValues[1].toLong()
        rows.add(id)
        return id
    }

    private fun write(id: Long, bytes: ByteArray, publish: Boolean = true) {
        val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
        shell("echo $encoded | base64 -d | content write --uri $base/$id")
        if (publish) shell("content update --uri $base/$id --bind is_pending:i:0")
    }

    @Test fun testBaselinePartialPdfAndIndependentSameNameNotificationTargets() {
        check(Environment.isExternalStorageManager())
        val directory = File(Environment.getExternalStorageDirectory(), root)
        check(!directory.exists())
        val settings = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val saved = listOf("settings", "delivery_catalog").associateWith { app.getSharedPreferences(it, 0).all.toMap() }
        val manager = app.getSystemService(NotificationManager::class.java)
        check(manager.areNotificationsEnabled())
        val tokens = mutableListOf<String>()
        var activity: MainActivity? = null
        fun id(path: String) = Uri.fromFile(File(directory, path)).toString()
        fun notices() = manager.activeNotifications.filter {
            it.notification.extras.getString("path")?.startsWith(id("").trimEnd('/') + "/") == true
        }
        try {
            instrumentation.runOnMainSync { MonitorService.stop(app) }
            val bytes = pdf()
            val old = insert("before", "old.pdf")
            write(old, bytes)
            val media = MonitorMedia(app)
            await(5000) { media.current(old)?.size == bytes.size.toLong() }
            for (folder in listOf("a", "b")) {
                val parent = File(directory, folder).apply { mkdirs() }
                repeat(60) { File(parent, "a-%02d.txt".format(it)).writeText("Dedicated scroll fixture $it") }
            }
            check(settings.edit().putBoolean("setup_done",true).putBoolean("monitoring", true)
                .putBoolean("light", false).remove("muted_types").commit())
            activity = instrumentation.startActivitySync(Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            instrumentation.runOnMainSync { MonitorService.start(app) }
            await(15_000) { MonitorService.readyGeneration >= 0 }
            val start = MonitorService.readyGeneration
            val first = insert("a", "same.pdf")
            write(first, bytes.copyOf(bytes.size / 2))
            val second = insert("b", "same.pdf", pending = true)
            write(second, bytes, publish = false)
            val copy = insert("negative", "copy.pdf", remote = false)
            write(copy, bytes)
            val capture = insert("negative", "Screenshot_1.pdf")
            write(capture, bytes)
            val own = insert("nested/archive/data", "extracted.pdf")
            write(own, bytes)
            OwnWrites.published(checkNotNull(app.repo.stat(id("nested/archive"))))
            assertTrue(OwnWrites.contains(checkNotNull(app.repo.stat(id("nested/archive/data/extracted.pdf")))))
            val indexed = checkNotNull(media.current(first))
            assertTrue(indexed.added > start)
            assertEquals(TransferEvidence.NETWORK, indexed.evidence)
            assertTrue(media.current(second)?.pending == true)
            assertEquals(TransferEvidence.NONE, media.current(copy)?.evidence)
            val status = manager.activeNotifications.single { it.notification.channelId == MonitorService.MONITOR_CHANNEL }
            assertEquals("FileDock · 下载监测中", status.notification.extras.getString(android.app.Notification.EXTRA_TITLE))
            SystemClock.sleep(12_000)
            assertTrue("No historical, partial, pending, copied or capture alert", notices().isEmpty())
            write(first, bytes)
            shell("content update --uri $base/$second --bind is_pending:i:0")
            await(5_000) { media.current(second)?.pending == false && media.current(first)?.size == bytes.size.toLong() }
            val completed = System.currentTimeMillis()
            val expected = setOf(id("a/same.pdf"), id("b/same.pdf"))
            await(30_000) { notices().size == 2 }
            val notifications = notices()
            android.util.Log.i("MonitorControlledQA", "bothPublished=$completed bothActive=${System.currentTimeMillis()}")
            assertEquals(expected, notifications.map { it.notification.extras.getString("path") }.toSet())
            assertEquals(expected, app.catalog.recent().map { it.id }.filter { it.contains(runId) }.toSet())
            tokens += notifications.map { requireNotNull(it.tag) }
            val group = manager.activeNotifications.single { it.id == 1003 }
            assertEquals(listOf("全部暂存", "全部分享"), group.notification.actions.map { it.title.toString() })
            notifications.forEach { assertEquals(listOf("暂存", "分享"), it.notification.actions.map { action -> action.title.toString() }) }
            assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(DownloadAlerts.CHANNEL).importance)
            assertNotEquals(notifications[0].notification.contentIntent, notifications[1].notification.contentIntent)
            notifications.forEach { notification ->
                val expectedId = app.catalog.resolve(notification.tag)
                notification.notification.contentIntent.send()
                await(5_000) { requireNotNull(activity).intent.getStringExtra("locate_id") == expectedId }
                val expectedFolder = File(Uri.parse(expectedId).path!!).parentFile!!.name
                await(10_000) {
                    if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
                    visibleTexts(instrumentation.uiAutomation.rootInActiveWindow)
                        .containsAll(listOf("已定位", "same.pdf", expectedFolder))
                }
                await(3000) { notices().none { it.tag == notification.tag } }
                captureEvidence(instrumentation, app, "located-$expectedFolder-$runId", activity)
            }
            // An ordinary edit must not revive a dismissed alert. A fresh transfer at the same
            // path with identical bytes has its own identity and must alert again.
            write(second, bytes)
            shell("content delete --uri $base/$first")
            rows.remove(first)
            val again = insert("a", "same.pdf", pending = true)
            assertNotEquals(first, again)
            write(again, bytes)
            await(30_000) { notices().isNotEmpty() }
            assertEquals(id("a/same.pdf"), notices().single().notification.extras.getString("path"))
            assertNull(notices().single().notification.group)
            val retained = checkNotNull(notices().single().tag)
            val stopped = insert("off", "stopped.pdf")
            write(stopped, bytes)
            SystemClock.sleep(900)
            instrumentation.runOnMainSync { MonitorService.stop(app) }
            await(5000) { manager.activeNotifications.none { it.id == 1001 } }
            assertEquals(retained, notices().single().tag)
            settings.edit().putBoolean("monitoring",true).putBoolean("light",true)
                .putStringSet("muted_types", setOf("文档")).commit()
            instrumentation.runOnMainSync { MonitorService.start(app) }
            await(5000) { MonitorService.readyGeneration >= media.current(stopped)!!.modified }
            val muted = insert("off", "filtered.pdf")
            write(muted, bytes)
            SystemClock.sleep(11_000)
            assertEquals(retained, notices().single().tag)
            assertNotNull(app.repo.stat(id("off/filtered.pdf")))
            assertTrue(manager.activeNotifications.none { it.id == 1001 })
        } catch (error: Throwable) {
            captureEvidence(instrumentation, app, "failure-$runId", activity)
            throw error
        } finally {
            instrumentation.runOnMainSync { MonitorService.stop(app); activity?.finish() }
            SystemClock.sleep(500)
            DownloadAlerts(app).dismiss(tokens + notices().mapNotNull { it.tag })
            saved.forEach { (name, values) -> restoreMonitorPrefs(app.getSharedPreferences(name, Context.MODE_PRIVATE), values) }
            require(directory.canonicalFile.parentFile == Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile)
            require(directory.name == "qa-monitor-$runId")
            for (row in rows) shell("content delete --uri $base/$row")
            directory.deleteRecursively()
        }
    }
    @Suppress("DEPRECATION")
    private fun visibleTexts(node: AccessibilityNodeInfo?): Set<String> {
        if (node == null) return emptySet()
        // Compose virtual descendants are traversable even when the platform text-search API returns no matches.
        val result = mutableSetOf<String>()
        val bounds = Rect(); node.getBoundsInScreen(bounds)
        if (node.isVisibleToUser && !bounds.isEmpty) { node.text?.toString()?.let(result::add); node.contentDescription?.toString()?.let(result::add) }
        repeat(node.childCount) { index ->
            val child = node.getChild(index)
            try { result.addAll(visibleTexts(child)) } finally { if (Build.VERSION.SDK_INT < 33) child?.recycle() }
        }
        return result
    }
    private fun captureEvidence(instrumentation: Instrumentation, app: FmApplication, label: String, activity: MainActivity?) {
        val directory = File(app.getExternalFilesDir(null), "qa-monitor-evidence").apply { mkdirs() }
        runCatching {
            instrumentation.uiAutomation.takeScreenshot()?.let { screenshot ->
                File(directory, "$label.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                screenshot.recycle()
            }
        }
        val tree = StringBuilder("label=$label\nsetup_done=${app.getSharedPreferences("settings", 0).getBoolean("setup_done", false)}\nintent=${activity?.intent?.getStringExtra("locate_id")}\n")
        fun append(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40) return
            val bounds = Rect(); node.getBoundsInScreen(bounds)
            tree.append(" ".repeat(depth)).append("class=${node.className} text=${node.text} description=${node.contentDescription} visible=${node.isVisibleToUser} bounds=$bounds\n")
            repeat(node.childCount) { append(node.getChild(it), depth + 1) }
        }
        runCatching { append(instrumentation.uiAutomation.rootInActiveWindow, 0) }
        File(directory, "$label-tree.txt").writeText(tree.toString())
        runCatching {
            val command = "logcat -d -v threadtime --pid=${android.os.Process.myPid()} -t 1000"
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { input ->
                File(directory, "$label-logcat.txt").outputStream().use { output -> input.copyTo(output) }
            }
        }
        android.util.Log.i("MonitorControlledQA", "evidence=${directory.absolutePath}/$label")
    }
    private fun await(timeout: Long, predicate: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < end) { if (predicate()) return; SystemClock.sleep(200) }
        assertTrue("Timed out after ${timeout}ms", predicate())
    }
    private fun pdf(): ByteArray {
        val document = PdfDocument()
        return try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(320, 480, 1).create())
            page.canvas.drawText("Controlled test PDF", 24f, 40f, Paint().apply { textSize = 16f })
            document.finishPage(page)
            ByteArrayOutputStream().use { output -> document.writeTo(output); output.toByteArray() }
        } finally { document.close() }
    }
}

@Suppress("UNCHECKED_CAST")
internal fun restoreMonitorPrefs(prefs: SharedPreferences, values: Map<String, *>) {
    val editor = prefs.edit().clear()
    values.forEach { (key, value) -> when (value) {
        is String -> editor.putString(key, value); is Boolean -> editor.putBoolean(key, value)
        is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value); is Float -> editor.putFloat(key, value)
        is Set<*> -> editor.putStringSet(key, value as Set<String>)
    } }
    editor.commit()
}
