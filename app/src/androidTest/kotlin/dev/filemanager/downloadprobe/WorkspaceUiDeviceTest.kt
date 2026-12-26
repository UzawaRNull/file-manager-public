package dev.filemanager.downloadprobe

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.filemanager.downloadprobe.ui.FmUiViewModel
import dev.filemanager.downloadprobe.ui.Screen
import dev.filemanager.downloadprobe.ui.WorkspaceImport
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/** T-44–46 and T-49 use the isolated QA package and compare real bytes across both storage boundaries. */
class WorkspaceUiDeviceTest : IsolatedDeviceTest() {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FmApplication
    private val prefs get() = app.getSharedPreferences("settings", 0)
    private val mark = UUID.randomUUID().toString().take(8)
    private lateinit var previous: Map<String, *>
    private lateinit var workspace: File
    private lateinit var external: File
    private lateinit var first: File
    private lateinit var second: File
    private val temporary = mutableListOf<File>()
    private val keys = listOf("setup_done", "startup", "tabs", "activeIndex", "last", "row", "offset",
        "lastRecent", "lastWorkspace", "favorites", "grid", "hidden",
        "workspace_notice_seen", "monitoring")
    private val File.uri get() = Uri.fromFile(this).toString()

    @Before fun prepare() {
        previous = prefs.all
        workspace = File(requireNotNull(Uri.parse(app.repo.workspaceRoot().id).path))
        check(workspace.isDirectory && workspace.canonicalFile.parentFile == app.filesDir.canonicalFile)
        external = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "RC2-$mark")
        check(external.mkdir())
        temporary.add(external)
        first = File(external, "A-$mark").apply { check(mkdir()) }
        second = File(external, "B-$mark").apply { check(mkdir()) }
        check(prefs.edit().putBoolean("setup_done", true).putInt("startup", 0)
            .putString("tabs", listOf(first.uri, second.uri).joinToString("\n"))
            .remove("favorites").putBoolean("grid", false)
            .remove("hidden").putBoolean("monitoring", false)
            .remove("workspace_notice_seen").commit())
    }

    @After fun restore() {
        if (::previous.isInitialized) {
            val edit = prefs.edit()
            for (key in keys) when (val value = previous[key]) {
                null -> edit.remove(key)
                is Boolean -> edit.putBoolean(key, value)
                is String -> edit.putString(key, value)
                is Int -> edit.putInt(key, value)
            }
            check(edit.commit())
        }
        // In particular, never recursively remove workspace itself.
        temporary.forEach { check(it.deleteRecursively()) }
    }

    private fun privateFolder(): File = File(workspace, "W-$mark").apply {
        check(mkdir())
        temporary.add(this)
    }

    private fun launch() = ActivityScenario.launch<MainActivity>(
        Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )

    private fun waitFor(label: String) {
        rule.waitUntil(20_000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tag(name: String) = rule.onNodeWithTag(name)
    private fun capture(name: String, dialog: Boolean = false) {
        if (InstrumentationRegistry.getArguments().getString("workspaceVisual") != "true") return
        rule.waitForIdle()
        val node = if (dialog) rule.onNode(isDialog()) else rule.onRoot()
        val bitmap = node.captureToImage().asAndroidBitmap()
        File(app.cacheDir, "qa-ws$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun captureWindow(name: String) {
        if (InstrumentationRegistry.getArguments().getString("workspaceVisual") != "true") return
        rule.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.cacheDir, "qa-ws$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun click(label: String) {
        waitFor(label)
        rule.onNodeWithText(label).performClick()
    }

    private fun assertNoPasteShortcut() {
        tag("paste-action").assertDoesNotExist()
        rule.onNodeWithText("粘贴").assertDoesNotExist()
        rule.onNodeWithText("粘贴 (", substring = true).assertDoesNotExist()
    }

    private fun pasteFromMenu() {
        assertNoPasteShortcut()
        rule.onNodeWithContentDescription("页面菜单").performClick()
        rule.onNodeWithText("取消复制").assertDoesNotExist()
        rule.onNode(hasText("粘贴") and hasAnyAncestor(isPopup())).assertIsEnabled().performClick()
    }

    private fun menu(label: String) {
        rule.onNodeWithContentDescription("页面菜单").performClick()
        rule.onNodeWithText(label).performScrollTo().performClick()
    }

    private fun model(scenario: ActivityScenario<MainActivity>, restoredTabCount: Int = 2): FmUiViewModel {
        rule.waitUntil(20_000) { tag("workspace-tab").isDisplayed() }
        lateinit var vm: FmUiViewModel
        scenario.onActivity { vm = ViewModelProvider(it)[FmUiViewModel::class.java] }
        rule.waitUntil(20_000) { vm.ui.tabs.size == restoredTabCount && !vm.ui.loading }
        check(vm.ui.screen == Screen.FOLDERS && vm.ui.parent == workspace.uri)
        return vm
    }

    private fun openTab(folder: File, vm: FmUiViewModel) {
        // Both ordinary tabs can start off screen on a narrow device.
        waitFor(folder.name)
        // Recent files can contain multiple rows with this exact parent label.
        val tab = vm.ui.tabs.indexOfFirst { it.id == folder.uri }
        check(tab >= 0)
        tag("folder-tab-$tab").assertTextEquals(folder.name).performScrollTo().performClick()
        rule.waitUntil(20_000) { vm.ui.parent == folder.uri && !vm.ui.loading }
    }

    private fun openRecent() {
        rule.onNodeWithContentDescription("侧栏").performClick()
        tag("drawer-recent").assertIsDisplayed().performClick()
        rule.waitUntil(20_000) { tag("recent-tab").isDisplayed() }
    }

    private fun transferLocation(folder: File) {
        // The transfer dialog is composited on top of the ordinary tab strip.
        val location = hasText(folder.name) and hasAnyAncestor(hasTestTag("transfer-${folder.uri}"))
        val tab = rule.onNode(location)
        rule.waitUntil(20_000) { rule.onAllNodes(location).fetchSemanticsNodes().isNotEmpty() }
        if (!tab.isDisplayed()) tab.performScrollTo()
        tab.performClick()
    }

    private fun awaitFiles(folder: File, sources: List<File>, vm: FmUiViewModel) {
        rule.waitUntil(30_000) {
            vm.ui.screen == Screen.FOLDERS && vm.ui.parent == folder.uri &&
                !vm.ui.loading && vm.ui.watchedTask == null && sources.all { File(folder, it.name).isFile }
        }
        for (source in sources) check(File(folder, source.name).readBytes().contentEquals(source.readBytes()))
    }

    @Test fun pinnedWorkspaceAndOptionalRecentStaySeparateAndHiddenPreferenceFollowsTabs() {
        val folder = privateFolder()
        val privateDoc = File(folder, "private-$mark.txt").apply { writeText(mark) }
        val dotFolder = File(workspace, ".private-$mark").apply { check(mkdir()); temporary.add(this) }
        val publicDoc = File(first, "public-$mark.txt").apply { writeText(mark) }
        val dotFile = File(first, ".secret-$mark.txt").apply { writeText("hidden") }
        launch().use { scenario ->
            val vm = model(scenario)
            tag("workspace-tab").assertIsDisplayed()
            tag("recent-tab").assertDoesNotExist()
            capture("home")
            rule.onNodeWithText(folder.name).assertIsDisplayed()
            rule.onNodeWithText(dotFolder.name).assertDoesNotExist()
            menu("显示隐藏文件")
            waitFor(dotFolder.name)
            check(prefs.getBoolean("hidden", false))
            openTab(first, vm)
            rule.onNodeWithText(dotFile.name).assertIsDisplayed()
            rule.onNodeWithContentDescription("搜索文件").performClick()
            rule.onNode(hasSetTextAction()).performTextInput(mark)
            rule.waitUntil(20_000) {
                vm.ui.screen == Screen.SEARCH && !vm.ui.loading && vm.ui.files.any { it.id == dotFile.uri }
            }
            waitFor(dotFile.name)
            val hiddenSwitch = rule.onNode(isToggleable() and hasAnySibling(hasText("显示隐藏文件")))
            hiddenSwitch.assertIsOn().performClick()
            rule.waitUntil(20_000) {
                !vm.ui.loading && vm.ui.files.any { it.id == publicDoc.uri } && vm.ui.files.none { it.id == dotFile.uri }
            }
            hiddenSwitch.assertIsOff().performClick()
            waitFor(dotFile.name)
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitFor(publicDoc.name)
            openRecent()
            rule.waitUntil(30_000) {
                vm.ui.screen == Screen.HOME && !vm.ui.loading && vm.ui.files.any { it.id == publicDoc.uri }
            }
            check(vm.ui.files.none { it.id == privateDoc.uri || it.id == dotFile.uri })
            tag("workspace-tab").assertIsDisplayed().performClick()
            waitFor(dotFolder.name)
        }
        launch().use { scenario ->
            val vm = model(scenario, restoredTabCount = 3)
            check(vm.ui.tabs.count { it.id == "recent" } == 1)
            waitFor(dotFolder.name)
            openTab(first, vm)
            waitFor(dotFile.name)
            menu("显示隐藏文件")
            rule.waitUntil(20_000) { !vm.ui.loading && vm.ui.files.none { it.id == dotFile.uri } }
            tag("workspace-tab").assertIsDisplayed().performClick()
            waitFor(folder.name)
            rule.onNodeWithText(dotFolder.name).assertDoesNotExist()
        }
    }

    private fun startMenuImport() {
        val action = rule.onNodeWithText("导入到工作区")
        rule.waitUntil(15_000) { action.isDisplayed() && rule.onAllNodes(
            hasText("导入到工作区") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        action.performClick()
    }

    private fun confirmImport() {
        val button = rule.onNodeWithText("导入到此处")
        rule.waitUntil(15_000) { rule.onAllNodes(hasText("导入到此处") and isEnabled())
            .fetchSemanticsNodes().isNotEmpty() }
        button.performClick()
    }

    @Test fun menuImportConfinedToWorkspaceWithConsentConflictAndIndependentBytes() {
        val source = File(first, "source-$mark.txt").apply { writeText(mark) }
        val folder = privateFolder()
        val deep = File(folder, "deep-$mark").apply { check(mkdir()) }
        val existing = File(deep, source.name).apply { writeText("original") }
        val copy = File(deep, "source-$mark (1).txt")
        val readOnly = requireNotNull(app.repo.stat(source.uri)).copy(canWrite = false)
        val batch = WorkspaceImport.prepare(app, listOf(readOnly), false)
        batch.verify(app, deep.uri)
        check(runCatching { batch.verify(app, second.uri) }.isFailure)
        launch().use { scenario ->
            val vm = model(scenario)
            openTab(first, vm)
            val more = rule.onNodeWithContentDescription("${source.name}的操作")
            more.performClick()
            waitFor("导入到工作区")
            captureWindow("file-menu")
            startMenuImport()
            waitFor("选择位置")
            capture("location-warning", true)
            click("取消")
            check(!prefs.getBoolean("workspace_notice_seen", false))
            more.performClick()
            startMenuImport()
            click("选择位置")
            waitFor("选择导入位置")
            rule.onNodeWithText("存储设备").assertDoesNotExist()
            capture("location-root", true)
            transferLocation(folder)
            transferLocation(deep)
            capture("location-deep", true)
            tag("transfer-${existing.uri}").assertDoesNotExist()
            confirmImport()
            waitFor("目标位置有同名项目")
            rule.onNodeWithText("替换").performScrollTo().performClick()
            waitFor("替换目标文件？")
            click("取消")
            click("保留两者")
            waitFor("导入完成")
            capture("location-result", true)
            click("完成")
            check(existing.readText() == "original" && copy.readText() == mark)
            copy.writeText("independent")
            check(source.readText() == mark && vm.ui.copied.isEmpty())
            tag("workspace-tab").assertIsDisplayed().performClick()
            click(folder.name)
            click(deep.name)
            waitFor(copy.name)
            rule.onNodeWithContentDescription("${copy.name}的操作").performClick()
            rule.onNodeWithText("导入到工作区").assertDoesNotExist()
            rule.onNodeWithText("打开文件目录").assertDoesNotExist()
        }
    }

    @Test fun mixedImportDisabledAndValidSelectionImportsToRoot() {
        val folder = File(first, "folder-$mark").apply { check(mkdir()) }
        val sources = listOf("one", "two").map { name ->
            File(first, "$name-$mark.txt").apply { writeText(name) }
        }
        val copies = sources.map { File(workspace, it.name).also { f -> check(!f.exists()); temporary.add(f) } }
        launch().use { scenario ->
            val vm = model(scenario)
            openTab(first, vm)
            rule.onNodeWithContentDescription("${folder.name}的操作").performClick()
            rule.onNodeWithText("导入到工作区").assertDoesNotExist()
            androidx.test.espresso.Espresso.pressBack()
            menu("多选")
            tag("select-all").performClick()
            click("更多")
            rule.onNodeWithText("导入到工作区").assertIsNotEnabled()
            androidx.test.espresso.Espresso.pressBack()
            click(folder.name)
            scenario.onActivity { vm.ui.theme = 2 }
            click("更多")
            waitFor("更多操作")
            captureWindow("more-dark")
            startMenuImport()
            click("选择位置")
            waitFor("选择导入位置")
            click("取消")
            check(vm.ui.selected.size == 2 && copies.none { it.exists() })
            click("更多")
            startMenuImport()
            confirmImport()
            waitFor("导入完成")
            click("完成")
            sources.zip(copies).forEach { (source, copy) -> check(source.readText() == copy.readText()) }
        }
    }

    @Test fun stagedImportRetainsReferencesAndRejectsExpiredSelection() {
        val sources = listOf("left", "right").map { File(first, "$it-$mark.txt").apply { writeText(it) } }
        val folder = privateFolder()
        val ids = sources.map { it.uri }
        app.catalog.enqueue(ids)
        try {
            launch().use { scenario ->
                val vm = model(scenario)
                scenario.onActivity { vm.ui.go(Screen.QUEUE) }
                waitFor(sources.first().name)
                rule.onNodeWithText(sources.first().name).performTouchInput { longClick() }
                click(sources.last().name)
                rule.onNodeWithText("分享").assertIsEnabled()
                rule.onNodeWithText("移除").assertIsEnabled()
                capture("staged-selection")
                startMenuImport()
                click("选择位置")
                transferLocation(folder)
                confirmImport()
                waitFor("导入完成")
                click("完成")
                check(app.catalog.queue().filter { it.available }.map { it.id }.containsAll(ids))
                sources.forEach { check(File(folder, it.name).readText() == it.readText()) }
                waitFor(sources.first().name)
                rule.onNodeWithContentDescription("${sources.first().name}的操作").performClick()
                rule.onNodeWithText("打开文件目录").assertExists()
                startMenuImport()
                waitFor("选择导入位置")
                app.catalog.removeQueue(ids.first())
                confirmImport()
                waitFor("文件已失效或无法导入")
                check(!File(workspace, sources.first().name).exists() && vm.ui.watchedTask == null)
            }
        } finally {
            ids.forEach { app.catalog.removeQueue(it) }
        }
    }

    @Test fun scopedSearchCanLocateButTheReusedDirectoryCannotLocateAgain() {
        val sample = File(first, "locate-$mark.txt").apply { writeText(mark) }
        launch().use { scenario ->
            val vm = model(scenario)
            openTab(first, vm)
            rule.onNodeWithContentDescription("搜索文件").performClick()
            rule.onNode(hasSetTextAction()).performTextInput(mark)
            rule.onNode(hasSetTextAction()).performImeAction()
            waitFor(sample.name)
            rule.onNodeWithContentDescription("筛选").performClick()
            click("类型")
            rule.onNode(hasText("文档") and hasAnyAncestor(hasTestTag("filters"))).performClick()
            click("应用筛选")
            waitFor(sample.name)
            val more = rule.onNodeWithContentDescription("${sample.name}的操作")
            more.performClick()
            click("打开文件目录")
            rule.waitUntil(20_000) { vm.ui.screen == Screen.FOLDERS && !vm.ui.loading }
            check(vm.ui.parent == first.uri && vm.ui.tabs.size == 2)
            more.performClick()
            rule.onNodeWithText("打开文件目录").assertDoesNotExist()
            androidx.test.espresso.Espresso.pressBack()
            rule.waitUntil(10_000) { rule.onAllNodesWithText("详情").fetchSemanticsNodes().isEmpty() }
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            rule.waitUntil(20_000) { vm.ui.screen == Screen.SEARCH && !vm.ui.loading }
            waitFor(sample.name)
            check(vm.ui.query == mark && vm.ui.localSearch && vm.ui.formats == setOf("文档"))
            more.performClick()
            rule.onNodeWithText("打开文件目录").assertExists()
        }
    }

    @Test fun funnelShowsActiveRangesAndClearsOnlyTheChosenDimension() {
        val sample = File(first, "sample-$mark.txt").apply { writeText(mark) }
        launch().use { scenario ->
            val vm = model(scenario)
            openTab(first, vm)
            rule.onNodeWithContentDescription("搜索文件").performClick()
            val funnel = rule.onNodeWithContentDescription("筛选")
            fun filterState(value: String) = SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.StateDescription, value)
            funnel.assert(filterState("未筛选"))
            capture("search")
            funnel.performClick()
            rule.onAllNodesWithText("不限").assertCountEquals(3)
            capture("filters", true)
            click("大小")
            click("自定义")
            rule.onNodeWithText("最小").performTextInput("2")
            rule.onNodeWithText("最大").performTextInput("1")
            rule.onNodeWithText("应用筛选").assertIsNotEnabled()
            rule.onNodeWithText("最小").performTextReplacement("0")
            click("应用筛选")
            waitFor(sample.name)
            funnel.assert(filterState("已筛选")).performClick()
            click("时间")
            rule.onNodeWithText("过去 7 天").performScrollTo().performClick()
            click("应用筛选")
            waitFor(sample.name)
            scenario.onActivity { vm.ui.theme = 2 }
            capture("filtered-dark")
            funnel.performClick()
            waitFor("近 7 天")
            capture("filters-dark", true)
            click("大小")
            rule.onNodeWithText("最大").assertTextContains("1")
            click("不限")
            click("应用筛选")
            waitFor(sample.name)
            check(vm.ui.minBytes == null && vm.ui.maxBytes == null && vm.ui.from != null)
            funnel.performClick()
            click("时间")
            click("重置")
            click("应用筛选")
            funnel.assert(filterState("未筛选"))
            check(vm.ui.searchEmpty)
        }
    }

    @Test fun directorySelectAllCopiesTwiceAndKeepsClipboardAfterClosingMenus() {
        val folder = privateFolder()
        val files = listOf("left", "right").map { name ->
            File(folder, "$name.txt").apply { writeText("$mark:$name") }
        }
        launch().use { scenario ->
            val vm = model(scenario)
            click(folder.name)
            waitFor(files.first().name)
            rule.onNodeWithContentDescription("页面菜单").performClick()
            rule.onNodeWithText("粘贴").performScrollTo().assertIsNotEnabled()
            rule.onNodeWithText("多选").performScrollTo().performClick()
            tag("select-all").assertIsOff().performClick()
            tag("select-all").assertIsOn()
            rule.onNodeWithText("已选 2 项").assertIsDisplayed()
            capture("selection")
            click(files.first().name)
            tag("select-all").assertIsOff()
            click(files.first().name)
            tag("select-all").assertIsOn()
            rule.onNodeWithText("复制", useUnmergedTree = true).performClick()
            rule.waitUntil(20_000) { vm.ui.copied.size == files.size && !vm.ui.selecting }
            check(vm.ui.parent == folder.uri && vm.ui.target == null && !vm.ui.selecting)
            assertNoPasteShortcut()
            tag("workspace-import").assertIsDisplayed()
            capture("paste")
            // Simulate a directory capability reported by a read-only provider.
            val crumbs = vm.ui.crumbs
            scenario.onActivity { vm.ui.crumbs = crumbs.dropLast(1) + crumbs.last().copy(canWrite = false) }
            assertNoPasteShortcut()
            rule.onNodeWithContentDescription("页面菜单").performClick()
            rule.onNodeWithText("粘贴").performScrollTo().assertIsNotEnabled()
            rule.onNodeWithText("取消复制").assertDoesNotExist()
            rule.onNodeWithText("粘贴").performTouchInput { click() }
            rule.onNodeWithText("粘贴").assertIsNotEnabled()
            check(vm.ui.watchedTask == null && folder.listFiles()?.size == 2)
            captureWindow("paste-disabled")
            androidx.test.espresso.Espresso.pressBack()
            scenario.onActivity { vm.ui.crumbs = crumbs }
            for (dest in listOf(first, second)) {
                openTab(dest, vm)
                check(dest.list()?.isEmpty() == true)
                pasteFromMenu()
                awaitFiles(dest, files, vm)
                assertNoPasteShortcut()
                check(vm.ui.copied.size == files.size)
            }
            // Repeating in the same target must still use FILE-03, never silently replace.
            pasteFromMenu()
            click("对剩余同类冲突执行相同操作")
            click("保留两者")
            rule.waitUntil(30_000) {
                vm.ui.screen == Screen.FOLDERS && vm.ui.watchedTask == null && !vm.ui.loading &&
                    second.listFiles()?.size == 4
            }
            for (source in files) {
                check(File(second, source.nameWithoutExtension + " (1).txt").readText() == source.readText())
                check(source.readText() == "$mark:" + source.nameWithoutExtension)
            }
            openRecent()
            assertNoPasteShortcut()
            rule.onNodeWithContentDescription("页面菜单").performClick()
            rule.onNodeWithText("取消复制").assertDoesNotExist()
            rule.onNodeWithText("粘贴").assertDoesNotExist()
            androidx.test.espresso.Espresso.pressBack()
            assertNoPasteShortcut()
            openTab(first, vm)
            assertNoPasteShortcut()
            rule.onNodeWithContentDescription("页面菜单").performClick()
            rule.onNodeWithText("取消复制").assertDoesNotExist()
            rule.onNodeWithText("粘贴").assertIsEnabled()
            check(vm.ui.copied.size == files.size)
        }
    }

    @Test fun newCopyReplacesOldSelectionAndFirstPasteRequiresConsent() {
        val old = File(first, "old-$mark.txt").apply { writeText("first") }
        val fresh = File(second, "new-$mark.txt").apply { writeText("second") }
        val copied = File(workspace, fresh.name)
        val unexpected = File(workspace, old.name)
        check(!copied.exists() && !unexpected.exists())
        temporary.addAll(listOf(copied, unexpected))
        launch().use { scenario ->
            val vm = model(scenario)
            if (workspace.list()?.isEmpty() == true) {
                waitFor("工作区为空")
                rule.onNodeWithText("导入文件").assertIsDisplayed()
                capture("empty")
            }
            for (source in listOf(old, fresh)) {
                openTab(requireNotNull(source.parentFile), vm)
                rule.onNodeWithContentDescription("${source.name}的操作").performClick()
                rule.onNodeWithText("复制").performScrollTo().performClick()
                rule.waitUntil(20_000) { vm.ui.copied.singleOrNull()?.id == source.uri }
                assertNoPasteShortcut()
            }
            // 07.26–27. The clipboard is independent of its source tab.
            rule.onNodeWithContentDescription("关闭${second.name}").performScrollTo().performClick()
            rule.waitUntil(20_000) { vm.ui.tabs.none { it.id == second.uri } }
            check(vm.ui.copied.single().id == fresh.uri)
            tag("workspace-tab").assertIsDisplayed().performClick()
            rule.waitUntil(20_000) { vm.ui.parent == workspace.uri && !vm.ui.loading }
            pasteFromMenu()
            waitFor("继续粘贴")
            click("取消")
            check(!copied.exists() && !unexpected.exists() && !prefs.getBoolean("workspace_notice_seen", false))
            pasteFromMenu()
            click("继续粘贴")
            awaitFiles(workspace, listOf(fresh), vm)
            check(!unexpected.exists() && old.readText() == "first" && fresh.readText() == "second")
        }
    }

    @Test fun sixCopiesWaitForTheWorkspaceMenuInDarkTheme() {
        val folder = privateFolder()
        val files = (1..6).map { File(first, "资料-$mark-$it.txt").apply { writeText(name) } }
        launch().use { scenario ->
            val vm = model(scenario)
            scenario.onActivity { vm.ui.theme = 2 }
            click(folder.name)
            waitFor("空文件夹")
            openTab(first, vm)
            menu("多选")
            tag("select-all").performClick()
            rule.onNodeWithText("复制", useUnmergedTree = true).performClick()
            rule.waitUntil(20_000) { vm.ui.copied.size == 6 }
            tag("workspace-tab").performClick()
            rule.waitUntil(20_000) { vm.ui.parent == folder.uri && !vm.ui.loading }
            assertNoPasteShortcut()
            tag("workspace-import").assertIsDisplayed()
            capture("six-pending")
            rule.onNodeWithContentDescription("页面菜单").performClick()
            rule.onNodeWithText("粘贴").assertIsEnabled()
            rule.onNodeWithText("取消复制").assertDoesNotExist()
            captureWindow("six-menu")
            androidx.test.espresso.Espresso.pressBack()
            rule.waitForIdle()
            check(folder.list()?.isEmpty() == true && vm.ui.importPrompt == null)
            pasteFromMenu()
            click("继续粘贴")
            awaitFiles(folder, files, vm)
            check(files.all { it.readText() == it.name })
            tag("workspace-import").assertIsDisplayed()
            assertNoPasteShortcut()
            capture("six-result")
        }
    }

    @Test fun favoriteUsesHandleForReorderAndOnlyRightButtonForMenu() {
        prefs.edit().remove("tabs").putString("favorites", first.uri + "\n" + second.uri).commit()
        launch().use { scenario ->
            val vm = model(scenario, restoredTabCount = 0)
            rule.onNodeWithContentDescription("侧栏").performClick()
            click("文件分类")
            // Use the handle's own hit box, distinct from both the label and menu.
            val grip = rule.onNodeWithTag("favorite-drag-0", useUnmergedTree = true)
            rule.onNodeWithTag("favorite-drag-1", useUnmergedTree = true).performScrollTo()
            grip.assertIsDisplayed().performTouchInput {
                down(center)
                advanceEventTime(650)
                moveBy(Offset(0f, height * 0.35f))
                moveBy(Offset(0f, height * 0.95f))
                up()
            }
            rule.waitUntil(10_000) { vm.ui.favorites == listOf(second.uri, first.uri) }
            check(prefs.getString("favorites", null) == second.uri + "\n" + first.uri)
            rule.onAllNodesWithContentDescription("收藏操作")[0].performClick()
            click("设置别名")
            click("取消")
            rule.onNodeWithText(second.name).performTouchInput { longClick() }
            rule.onNodeWithText("设置别名").assertDoesNotExist()
        }
    }

    @Test fun workspaceBreadcrumbFollowsExactMovedDescendant() {
        val folder=privateFolder()
        val child=File(folder,"child-$mark").apply { check(mkdir()) }
        val nested=File(child,"nested-$mark").apply { check(mkdir()) }
        val renamed=File(folder,"renamed-$mark")
        launch().use { scenario ->
            val ui=model(scenario).ui
            click(folder.name)
            waitFor(child.name)
            rule.onAllNodesWithText(folder.name).assertCountEquals(1)
            check(ui.crumbs.map { it.id }==listOf(workspace.uri,folder.uri))
            click(child.name)
            waitFor(nested.name)
            capture("child")
            click(folder.name)
            waitFor(child.name)
            click(child.name)
            waitFor(nested.name)
            scenario.onActivity { ui.back() }
            waitFor(child.name)
            val entry=checkNotNull(app.repo.stat(nested.uri))
            scenario.onActivity { ui.addTab(entry,true) }
            rule.waitUntil(10_000) { ui.parent==nested.uri && !ui.loading }
            val key=ui.active
            scenario.onActivity {
                ui.workspace()
                ui.submit(TaskKind.RENAME_BATCH,listOf(child.uri),names=mapOf(child.uri to renamed.name))
            }
            val moved=File(renamed,nested.name)
            rule.waitUntil(30_000) { ui.workspaceHome && ui.tabs.any { it.key==key && it.id==moved.uri } }
            scenario.onActivity { ui.tab(ui.tabs.single { it.key==key }) }
            waitFor(renamed.name)
            check(ui.crumbs.map { it.id }==listOf(workspace.uri,folder.uri,renamed.uri,moved.uri))
            rule.onNodeWithText(child.name).assertDoesNotExist()
        }
    }

    @Test fun workspaceImportRemainsIndependentOfMenuPaste() {
        check(workspace.list()?.isEmpty() == true)
        val source = File(first,"input-$mark.txt").apply { writeText(mark) }
        launch().use { scenario ->
            val ui = model(scenario).ui
            waitFor("工作区为空")
            tag("workspace-import").assertDoesNotExist()
            rule.onNodeWithText("导入文件").assertIsDisplayed().performClick()
            click("取消")
            val folder = privateFolder()
            scenario.onActivity { ui.refresh() }
            waitFor(folder.name)
            tag("workspace-import").assertIsDisplayed()
            rule.onNodeWithText("导入文件").assertDoesNotExist()
            click(folder.name)
            waitFor("空文件夹")
            tag("workspace-import").assertIsDisplayed()
            rule.onNodeWithText("工作区为空").assertDoesNotExist()
            scenario.onActivity { ui.back() }
            waitFor(folder.name)
            check(folder.delete())
            val item = checkNotNull(app.repo.stat(source.uri))
            scenario.onActivity { ui.copy(listOf(item)); ui.refresh() }
            waitFor("工作区为空")
            rule.waitUntil(20_000) { ui.canPaste }
            assertNoPasteShortcut()
            tag("workspace-import").assertDoesNotExist()
            rule.onNodeWithText("导入文件").assertIsDisplayed()
            scenario.recreate()
            waitFor("工作区为空")
            assertNoPasteShortcut()
            rule.onNodeWithContentDescription("页面菜单").performClick()
            rule.onNodeWithText("粘贴").assertIsEnabled()
        }
    }

    @Test fun importAndWholeWorkspaceBackupPreserveOriginalsHiddenChildrenAndEmptyFolders() {
        // The operation always exports the entire private tree. Never run it against
        // fixtures belonging to a different run, even with the isolated QA package.
        check(workspace.list()?.isEmpty() == true) { "Whole workspace export needs a fresh QA installation" }
        val docs = listOf("one", "two").map { name ->
            File(first, "$name-$mark.txt").apply { writeText("source $mark $name") }
        }
        docs.forEach { temporary.add(File(workspace, it.name)) }
        val nested = privateFolder()
        val hidden = File(nested, ".private").apply { check(mkdir()) }
        File(hidden, ".child").writeText("secret-$mark")
        check(File(nested, "empty").mkdir())
        // RC3 uses favorites and storage devices for both transfer pickers.
        check(prefs.edit().putString("favorites", first.uri + "\n" + second.uri).commit())
        launch().use { scenario ->
            val vm = model(scenario)
            tag("workspace-import").performClick()
            waitFor("导入到工作区")
            capture("warning", dialog = true)
            rule.onNodeWithText("卸载", substring = true).assertExists()
            click("取消")
            tag("workspace-import").performClick()
            click("选择文件")
            transferLocation(first)
            docs.forEach { click(it.name) }
            rule.onNodeWithText("导入 (2)").assertIsDisplayed()
            capture("import", dialog = true)
            tag("import-confirm").assertIsEnabled().performClick()
            awaitFiles(workspace, docs, vm)
            check(prefs.getBoolean("workspace_notice_seen", false))
            File(workspace, docs.first().name).writeText("edited-$mark")
            check(docs.first().readText() == "source $mark one")
            check(docs.last().readText() == "source $mark two")
            check(!prefs.getBoolean("hidden", false))
            menu("全部导出")
            waitFor("导出整个工作区？")
            capture("export", dialog = true)
            rule.onNodeWithText("3 个文件夹，3 个文件", substring = true).assertExists()
            rule.onNodeWithText("包含隐藏文件", substring = true).assertExists()
            click("选择位置")
            waitFor("选择备份位置")
            rule.onNodeWithText("导出到此处").assertIsNotEnabled()
            transferLocation(second)
            rule.waitUntil(20_000) {
                rule.onAllNodes(hasText("导出到此处") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            click("导出到此处")
            waitFor("工作区已导出")
            capture("result", dialog = true)
            val backup = requireNotNull(second.listFiles()).single()
            check(backup.isDirectory && backup.name.startsWith("工作区备份_"))
            click("查看文件夹")
            rule.waitUntil(20_000) { vm.ui.parent == backup.uri && !vm.ui.loading }
            rule.onNodeWithText(docs.first().name).assertIsDisplayed()
            check(File(backup, docs.first().name).readText() == "edited-$mark")
            check(File(backup, docs.last().name).readText() == docs.last().readText())
            check(File(backup, nested.name + "/.private/.child").readText() == "secret-$mark")
            check(File(backup, nested.name + "/empty").isDirectory)
            check(File(hidden, ".child").readText() == "secret-$mark")
        }
    }
}
