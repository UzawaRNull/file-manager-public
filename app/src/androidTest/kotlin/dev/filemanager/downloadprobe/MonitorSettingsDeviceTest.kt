package dev.filemanager.downloadprobe

import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.Environment
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** T-19/20/40–42/54/68/70. Exercise actual screens and the foreground notification. */
class MonitorSettingsDeviceTest : IsolatedDeviceTest() {
    @get:Rule val rule = createEmptyComposeRule()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext.applicationContext as FmApplication
    private val prefs get() = app.getSharedPreferences("settings", 0)
    private val manager get() = app.getSystemService(NotificationManager::class.java)

    private fun status() = manager.activeNotifications.singleOrNull { it.id == 1001 }
    private fun waitFor(text: String) = rule.waitUntil(15_000) {
        rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
    private fun click(text: String) {
        waitFor(text)
        rule.onNodeWithText(text).performScrollTo().performClick()
        rule.waitForIdle()
    }
    private fun capture(label: String) {
        rule.waitForIdle()
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        File(app.cacheDir, "qa-monitor-$label.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun statusModesFiltersChannelsAndReset() {
        check(Environment.isExternalStorageManager() && manager.areNotificationsEnabled())
        val saved = listOf("settings", "delivery_catalog").associateWith { app.getSharedPreferences(it, 0).all.toMap() }
        var activity: MainActivity? = null
        try {
            check(prefs.edit().putBoolean("setup_done", true).putBoolean("monitoring", true)
                .putBoolean("light", false).putInt("theme", 1).remove("muted_types").commit())
            // The status PendingIntent replaces MainActivity.intent. Finish the original instance
            // directly because ActivityScenario matches lifecycle callbacks by launch intent.
            activity = inst.startActivitySync(Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            fun back() {
                rule.onNodeWithContentDescription("返回").performClick()
                rule.waitForIdle()
            }
            rule.waitUntil(15_000) { status() != null }
            checkNotNull(status()).notification.contentIntent.send()
            waitFor("自动识别内部存储中的下载")
            capture("realtime")
            click("轻量监测")
            rule.waitUntil(5000) { status() == null }
            assertTrue(prefs.getBoolean("light", false))
            capture("light")
            click("通知类型")
            capture("filters")
            for (type in Discovery.categories + "其他文件") rule.onNode(hasText(type) and isToggleable()).assertIsOn()
            rule.onNode(hasText("图片") and isToggleable()).performClick()
            rule.waitForIdle()
            assertEquals(setOf("图片"), prefs.getStringSet("muted_types", null))
            back()
            click("通知渠道")
            waitFor("监测状态")
            rule.onNodeWithText("下载完成").assertExists()
            rule.onNodeWithText("文件暂存区").assertExists()
            capture("channels")
            back()
            click("实时监测")
            rule.waitUntil(5000) { status() != null }
            assertEquals(setOf("图片"), prefs.getStringSet("muted_types", null))
            click("轻量监测")
            rule.onNodeWithTag("monitor-switch").performClick()
            waitFor("已关闭，保留已有通知和暂存")
            capture("off")
            back()
            waitFor("权限管理")
            capture("settings")
            click("权限管理")
            click("指定文件夹")
            waitFor("授权新文件夹")
            back()
            waitFor("所有文件访问")
            back()
            click("恢复默认设置")
            rule.onNodeWithText("取消").performClick()
            rule.waitForIdle()
            assertTrue(prefs.getBoolean("light", false))
            assertFalse(prefs.getBoolean("monitoring", true))
            click("恢复默认设置")
            rule.onNodeWithText("恢复默认").performClick()
            waitFor("当前暂存期不变，清空后新暂存的文件将使用 10 分钟有效期。")
            assertFalse(prefs.getBoolean("monitoring", true))
            assertFalse(prefs.getBoolean("light", false))
            assertTrue(prefs.getStringSet("muted_types", emptySet()).orEmpty().isEmpty())
            assertEquals(600_000L, app.catalog.duration)
            back()
            click("下载监测")
            rule.onNodeWithTag("monitor-switch").performClick()
            rule.waitUntil(5000) { status() != null }
            back()
            click("外观设置")
            click("深色")
            back()
            click("下载监测")
            waitFor("自动识别内部存储中的下载")
            capture("dark")
        } finally {
            inst.runOnMainSync { MonitorService.stop(app); activity?.finish() }
            inst.waitForIdleSync()
            saved.forEach { (name, values) -> restoreMonitorPrefs(app.getSharedPreferences(name, 0), values) }
        }
    }
}
