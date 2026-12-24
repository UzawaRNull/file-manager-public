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
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.junit.After
import org.junit.runner.RunWith
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Controlled emulator evidence for T-01/02 only; this does not verify QQ's completion signal. */
@RunWith(AndroidJUnit4::class)
class MonitorControlledDeviceTest : IsolatedDeviceTest() {
    @Test fun testBaselinePartialPdfAndIndependentSameNameNotificationTargets() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as FmApplication
        val runId = UUID.randomUUID().toString()
        val directory = File(app.filesDir, "trash/qa-monitor-$runId").apply { mkdirs() }
        val a = File(directory, "a").apply { mkdirs() }
        val b = File(directory, "b").apply { mkdirs() }
        listOf(a, b).forEach { folder -> repeat(60) { File(folder, "a-%02d.txt".format(it)).writeText("Dedicated scroll fixture $it") } }
        val settings = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val saved = listOf("settings", "monitor_state", "delivery_catalog").associateWith { name -> app.getSharedPreferences(name, Context.MODE_PRIVATE).all.toMap() }
        val manager = app.getSystemService(NotificationManager::class.java)
        val tokens = mutableListOf<String>()
        var activity: MainActivity? = null
        try {
            if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.executeShellCommand("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS").close()
            val bytes = pdf()
            File(directory, "old.pdf").writeBytes(bytes)
            val rootId = Uri.fromFile(directory).toString()
            settings.edit().putBoolean("setup_done",true).putStringSet("monitor_ids", setOf(rootId))
                .putBoolean("monitoring", true).putBoolean("light", false).commit()
            activity = instrumentation.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            instrumentation.runOnMainSync { MonitorService.start(app) }
            await(15_000) { app.getSharedPreferences("monitor_state", Context.MODE_PRIVATE).getStringSet("initialized", emptySet())!!.contains(rootId) }
            assertTrue(app.catalog.recent().none { it.id == Uri.fromFile(File(directory, "old.pdf")).toString() })
            val first = File(a, "same.pdf")
            first.writeBytes(bytes.copyOfRange(0, bytes.size / 2))
            SystemClock.sleep(12_000)
            val status = manager.activeNotifications.single { it.notification.channelId == MonitorService.MONITOR_CHANNEL }
            assertEquals("FileDock · 下载监测中", status.notification.extras.getString(android.app.Notification.EXTRA_TITLE))
            assertTrue("Partial PDF must not be offered", app.catalog.recent().none { it.id == Uri.fromFile(first).toString() })
            first.appendBytes(bytes.copyOfRange(bytes.size / 2, bytes.size))
            val second = File(b, "same.pdf")
            val temporary = File(b, "same.pdf.part").apply { writeBytes(bytes) }
            SystemClock.sleep(12_000)
            assertTrue("Temporary suffix must not be offered", app.catalog.recent().none { it.id == Uri.fromFile(temporary).toString() })
            assertTrue(temporary.renameTo(second))
            val expected = setOf(Uri.fromFile(first).toString(), Uri.fromFile(second).toString())
            await(30_000) { app.catalog.recent().map { it.id }.containsAll(expected) }
            expected.forEach { tokens.add(app.catalog.documentId(it)) }
            await(5_000) { manager.activeNotifications.count { it.tag in tokens } == 2 }
            val notifications = manager.activeNotifications.filter { it.tag in tokens }
            assertTrue(manager.activeNotifications.any { it.id == 1003 })
            notifications.forEach { assertEquals(listOf("暂存", "分享"), it.notification.actions.map { action -> action.title.toString() }) }
            assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(DownloadAlerts.CHANNEL).importance)
            assertFalse(notifications[0].notification.contentIntent == notifications[1].notification.contentIntent)
            notifications.forEach { notification ->
                val expectedId = app.catalog.resolve(notification.tag)
                notification.notification.contentIntent.send()
                await(5_000) { requireNotNull(activity).intent.getStringExtra("locate_id") == expectedId }
                val expectedFolder = File(Uri.parse(requireNotNull(expectedId)).path!!).parentFile!!.name
                await(10_000) {
                    // Android caches virtual descendants across two same-layout Compose folders.
                    if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
                    val texts = visibleTexts(instrumentation.uiAutomation.rootInActiveWindow)
                    texts.containsAll(listOf("已定位", "same.pdf", expectedFolder))
                }
                await(3000) { manager.activeNotifications.none { it.tag == notification.tag } }
                captureEvidence(instrumentation, app, "located-$expectedFolder-$runId", activity)
            }
        } catch (error: Throwable) {
            captureEvidence(instrumentation, app, "failure-$runId", activity)
            throw error
        } finally {
            instrumentation.runOnMainSync { MonitorService.stop(app); activity?.finish() }
            SystemClock.sleep(1_000)
            tokens.forEach { manager.cancel(it, 1002) }
            saved.forEach { (name, values) -> restore(app.getSharedPreferences(name, Context.MODE_PRIVATE), values) }
            require(directory.canonicalPath.startsWith(File(app.filesDir, "trash").canonicalPath + File.separator))
            require(directory.name == "qa-monitor-$runId")
            directory.deleteRecursively()
        }
    }
    private fun visibleTexts(node: AccessibilityNodeInfo?): Set<String> {
        if (node == null) return emptySet()
        // Compose virtual descendants are traversable even when the platform text-search API returns no matches.
        val result = mutableSetOf<String>()
        val bounds = Rect(); node.getBoundsInScreen(bounds)
        if (node.isVisibleToUser && !bounds.isEmpty) { node.text?.toString()?.let(result::add); node.contentDescription?.toString()?.let(result::add) }
        repeat(node.childCount) { index ->
            val child = node.getChild(index)
            try { result.addAll(visibleTexts(child)) } finally { child?.recycle() }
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
    @Suppress("UNCHECKED_CAST")
    private fun restore(prefs: SharedPreferences, values: Map<String, *>) {
        val editor = prefs.edit().clear()
        values.forEach { (key, value) -> when (value) {
            is String -> editor.putString(key, value); is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value); is Float -> editor.putFloat(key, value)
            is Set<*> -> editor.putStringSet(key, value as Set<String>)
        } }
        editor.commit()
    }
}
