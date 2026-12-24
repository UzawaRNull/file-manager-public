package dev.filemanager.downloadprobe

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Root
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.filemanager.downloadprobe.ui.FmUiViewModel
import dev.filemanager.downloadprobe.ui.Screen
import dev.filemanager.downloadprobe.ui.Tab
import dev.filemanager.downloadprobe.ui.UiController
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/** T-13, T-16–19, T-44, T-53–54. Seed legacy preferences only in the isolated QA package. */
class NavDeviceTest : IsolatedDeviceTest() {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FmApplication
    private val prefs get() = app.getSharedPreferences("settings", 0)
    private val runId = UUID.randomUUID().toString().take(8)
    private val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Tabs-$runId")
    private val left = File(root, "A-$runId")
    private val right = File(root, "B-$runId")
    private val File.id get() = Uri.fromFile(this).toString()
    private lateinit var previous: Map<String, *>
    private var created = false
    private val keys = listOf("setup_done", "startup", "monitoring", "tabs", "last", "lastRecent",
        "lastWorkspace", "activeIndex", "row", "offset", "favorites", "alias:${left.id}", "queries",
        "history", "edge", "height", "stageNotifications")

    @Before fun prepare() {
        created = root.mkdir()
        check(created && left.mkdir() && right.mkdir())
        previous = prefs.all
        check(prefs.edit().putBoolean("setup_done", true).putBoolean("monitoring", false)
            .putInt("startup", 0).remove("tabs").remove("last").remove("lastRecent")
            .putString("favorites", "${left.id}\n${right.id}").commit())
    }

    @After fun finish() {
        if (::previous.isInitialized) {
            val edit = prefs.edit()
            for (key in keys) when (val value = previous[key]) {
                null -> edit.remove(key)
                is String -> edit.putString(key, value)
                is Int -> edit.putInt(key, value)
                is Boolean -> edit.putBoolean(key, value)
                is Float -> edit.putFloat(key, value)
            }
            check(edit.commit())
        }
        if (created) check(root.deleteRecursively())
    }

    private fun launch() = ActivityScenario.launch<MainActivity>(
        Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )

    private fun controller(scenario: ActivityScenario<MainActivity>): UiController {
        lateinit var ui: UiController
        scenario.onActivity { ui = ViewModelProvider(it)[FmUiViewModel::class.java].ui }
        rule.waitUntil(20_000) { ui.tabsRestored && !ui.loading }
        return ui
    }

    private fun openRecent() {
        rule.onNodeWithContentDescription("侧栏").performClick()
        rule.onNodeWithTag("drawer-recent").assertIsDisplayed().performClick()
        rule.waitUntil(20_000) { rule.onNodeWithTag("recent-tab").isDisplayed() }
    }

    @Test fun fileDockIdentityAndTransparentLauncher() {
        val manager = app.packageManager
        val launcher = checkNotNull(manager.getLaunchIntentForPackage(app.packageName))
        val activity = manager.getActivityInfo(checkNotNull(launcher.component), 0)
        check(activity.loadLabel(manager).toString() == "FileDock")
        // Compare both resources at equal bounds before any launcher-specific masking.
        fun render(icon: Drawable) = Bitmap.createBitmap(324, 324, Bitmap.Config.ARGB_8888).also {
            icon.setBounds(0, 0, it.width, it.height)
            icon.draw(Canvas(it))
        }
        fun artwork(image: Bitmap) = Rect().apply {
            for (y in 0 until image.height) for (x in 0 until image.width) {
                if (Color.alpha(image.getPixel(x, y)) >= 128) union(x, y, x + 1, y + 1)
            }
        }
        val original = render(app.applicationInfo.loadIcon(manager))
        val home = render(activity.loadIcon(manager))
        val before = artwork(original)
        val after = artwork(home)
        check(before.width() in 227..231 && before.height() in 174..178)
        check(after.width().toFloat() / before.width() in 1.28f..1.32f)
        check(after.height().toFloat() / before.height() in 1.28f..1.32f)
        check(after.centerX() in 160..164 && after.centerY() in 160..164)
        check(home.getPixel(162, 20) == Color.TRANSPARENT)
        check(home.getPixel(162, 162) == 0xFFFCCB2E.toInt())
        check(home.getPixel(162, 239) == Color.TRANSPARENT)
        check(home.getPixel(162, 260) == 0xFF6DBEF9.toInt())

        val roots = DocumentsContract.buildRootsUri("${app.packageName}.recent")
        val columns = arrayOf(Root.COLUMN_TITLE, Root.COLUMN_SUMMARY, Root.COLUMN_ICON)
        checkNotNull(app.contentResolver.query(roots, columns, null, null, null)).use { cursor ->
            val names = mutableListOf<String>()
            while (cursor.moveToNext()) {
                names += cursor.getString(0)
                check(cursor.getString(1) == "FileDock" && cursor.getInt(2) == R.drawable.ic_app)
            }
            check(names == listOf("最近文件", "文件暂存区"))
        }

        launch().use { scenario ->
            controller(scenario)
            rule.onNodeWithContentDescription("侧栏").performClick()
            rule.onNodeWithText("FileDock").assertIsDisplayed()
            rule.onNodeWithText("设置").performScrollTo().performClick()
            rule.onNodeWithText("FileDock ${BuildConfig.VERSION_NAME}").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("关于软件").performClick()
            rule.onNodeWithText("FileDock ${BuildConfig.VERSION_NAME} · ${BuildConfig.VERSION_CODE}").assertIsDisplayed()
        }
    }

    private fun pick(folder: File) {
        rule.onNodeWithContentDescription("新建标签页").performClick()
        val choice = hasAnyAncestor(hasTestTag("transfer-${folder.id}")) and hasClickAction() and isEnabled()
        rule.waitUntil(20_000) { rule.onAllNodes(choice).fetchSemanticsNodes().size == 1 }
        rule.onNode(choice).performScrollTo().performClick()
        rule.waitUntil(20_000) { rule.onNodeWithContentDescription("关闭${folder.name}").isDisplayed() }
    }

    @Test fun singleRecentCanMoveAndCloseWithOrdinaryTabs() {
        launch().use { scenario ->
            val ui = controller(scenario)
            check(ui.workspaceHome && ui.tabs.isEmpty())
            openRecent()
            val key = checkNotNull(ui.active)
            pick(left)
            pick(right)
            openRecent()
            fun order() = ui.tabs.map { it.id }
            val original = listOf(Tab.RECENT, left.id, right.id)
            check(ui.active == key && order() == original)
            val tab = rule.onNodeWithTag("recent-tab")
            tab.performTouchInput { longClick(Offset(width * .25f, center.y)) }
            for (label in listOf("复制标签页", "关闭当前", "关闭其他", "关闭右侧", "关闭全部")) {
                rule.onNodeWithText(label).assertDoesNotExist()
            }
            check(order() == original && ui.active == key)
            // Begin on the label so the close button is not part of the gesture.
            tab.performTouchInput {
                down(Offset(width * .25f, center.y))
                advanceEventTime(800)
                moveBy(Offset(width * .1f, 0f))
                moveBy(Offset(width * .8f, 0f))
                up()
            }
            val moved = listOf(left.id, Tab.RECENT, right.id)
            rule.waitUntil(10_000) { order() == moved }
            check(ui.active == key && prefs.getString("tabs", null) == moved.joinToString("\n"))
            check(prefs.edit().putInt("startup", 1).commit())
        }
        launch().use { scenario ->
            val ui = controller(scenario)
            check(ui.screen == Screen.HOME && ui.tabs.map { it.id } == listOf(left.id, Tab.RECENT, right.id))
            fun close(label: String) = rule.onNodeWithContentDescription("关闭$label").performScrollTo().performClick()
            close("最近文件")
            rule.waitUntil(10_000) { ui.parent == right.id }
            rule.onNodeWithTag("recent-tab").assertDoesNotExist()
            openRecent()
            close("最近文件")
            rule.waitUntil(10_000) { ui.parent == right.id }
            close(left.name)
            rule.waitUntil(10_000) { ui.tabs.size == 1 && ui.parent == right.id }
            close(right.name)
            rule.waitUntil(10_000) { ui.tabs.isEmpty() && ui.workspaceHome }
        }
        launch().use { scenario ->
            val ui = controller(scenario)
            check(ui.workspaceHome && ui.tabs.isEmpty())
            rule.onNodeWithTag("recent-tab").assertDoesNotExist()
        }
    }

    @Test fun rc2MigrationRetiresOnlyDirectoryHistoryAndDismissalSettings() {
        val legacy = listOf("visited", "visits", "float", "closedTip")
        val query = "query-$runId"
        val alias = "alias-$runId"
        check(prefs.edit().putBoolean("visits", true).putString("visited", left.id)
            .putBoolean("float", false).putBoolean("closedTip", true)
            .putBoolean("history", true).putString("queries", "$query\nold-$runId")
            .putString("alias:${left.id}", alias).putString("tabs", right.id)
            .putFloat("edge", 0f).putFloat("height", .27f).putBoolean("stageNotifications", false).commit())
        launch().use { scenario ->
            val ui = controller(scenario)
            check(legacy.none(prefs::contains))
            check(ui.workspaceHome && ui.tabs.single().id == right.id)
            check(ui.favorites == listOf(left.id, right.id) && prefs.getString("alias:${left.id}", null) == alias)
            check(prefs.getFloat("edge", -1f) == 0f && prefs.getFloat("height", -1f) == .27f)
            check(!prefs.getBoolean("stageNotifications", true))
            rule.onNodeWithContentDescription("搜索文件").performClick()
            rule.onNodeWithText(query).assertIsDisplayed()
            rule.onNodeWithContentDescription("移除搜索记录 old-$runId").performClick()
            check(prefs.getString("queries", null) == query)
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            rule.onNodeWithContentDescription("侧栏").performClick()
            rule.onNodeWithText(alias).performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("最近位置").assertDoesNotExist()
            rule.onNodeWithText("设置").performScrollTo().performClick()
            rule.onNodeWithText("隐私设置").performScrollTo().performClick()
            rule.onNodeWithText("管理搜索历史").performClick()
            rule.onNodeWithText(query).assertIsDisplayed()
            rule.onNodeWithText("完成").performClick()
            rule.onNodeWithText("记录搜索历史").assertIsDisplayed()
            rule.onNode(isToggleable()).assertIsOn().performClick()
            check(!prefs.contains("queries") && !prefs.getBoolean("history", true))
            rule.onNode(isToggleable()).assertIsOff().performClick()
            check(prefs.getBoolean("history", false) && prefs.getString("queries", "").isNullOrEmpty())
            check(legacy.none(prefs::contains))
        }
    }

    @Test fun selectWholeGroupAndKeepPositionUntilPendingChangesAreAccepted() {
        // A single controlled timestamp keeps the group together across minute/day boundaries.
        val stamp = System.currentTimeMillis() + 60_000
        val ids = (1..30).map { number ->
            File(left, "$runId-$number.txt").apply { writeText(runId); check(setLastModified(stamp)) }.id
        }.toSet()
        launch().use { scenario ->
            val ui = controller(scenario)
            openRecent()
            app.index.changed(left.id)
            rule.waitUntil(30_000) { !ui.loading && ui.files.count { it.id in ids } == ids.size }
            val group = ui.files.filter { it.id in ids }
            rule.onNodeWithText(group.first().name).performTouchInput { longClick() }
            rule.onNodeWithTag("select-all").assertDoesNotExist()
            rule.onNodeWithText("30 项").assertIsDisplayed()
            // LazyColumn flattens sibling semantics across several source headers.
            rule.onNodeWithTag("group-select-${group.first().id}").assertIsOff().performClick()
            rule.onNodeWithText("已选 30 项").assertIsDisplayed()
            check(ui.selected == ids)
            rule.onNodeWithContentDescription("取消选择").performClick()
            val member = group[17]
            rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(member.name))
            val position = checkNotNull(ui.positions[ui.pageKey]).firstVisibleItemIndex
            check(position > 0)
            rule.onNodeWithTag("workspace-tab").performScrollTo().performClick()
            rule.onNodeWithTag("recent-tab").performScrollTo().performClick()
            rule.onNodeWithText(member.name).assertIsDisplayed().performTouchInput { longClick() }
            check(ui.positions[ui.pageKey]?.firstVisibleItemIndex == position)
            val next = File(right, "incoming-$runId.txt").apply { writeText(runId); check(setLastModified(stamp + 1000)) }
            app.index.changed(next.id)
            rule.waitUntil(30_000) { app.index.state.value.files.any { it.id == next.id } }
            rule.onNodeWithText("已选 1 项").assertIsDisplayed()
            check(ui.selected == setOf(member.id) && ui.files.none { it.id == next.id })
            rule.onNodeWithText("有新文件", substring = true).assertDoesNotExist()
            rule.onNodeWithContentDescription("取消选择").performClick()
            rule.waitUntil(20_000) { rule.onNodeWithText("有新文件", substring = true).isDisplayed() }
            rule.onNodeWithText("有新文件", substring = true).performClick()
            rule.waitUntil(20_000) { rule.onNodeWithText(next.name).isDisplayed() }
            check(ui.positions[ui.pageKey]?.firstVisibleItemIndex == 0)
            val scans = app.index.fullScans
            scenario.onActivity {
                repeat(10) {
                    ui.verifyFiles()
                    check(next.id in ui.page.byId && ui.files.isNotEmpty())
                }
            }
            rule.waitUntil(30_000) { app.index.fullScans > scans && !app.index.state.value.loading && !app.index.refreshing.value }
            check(app.index.fullScans == scans + 1)
            rule.onNodeWithText(next.name).assertIsDisplayed()
        }
    }
}
