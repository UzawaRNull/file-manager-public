package dev.filemanager.downloadprobe

import android.content.Intent
import androidx.activity.BackEventCompat
import androidx.lifecycle.ViewModelProvider
import dev.filemanager.downloadprobe.ui.FmUiViewModel
import dev.filemanager.downloadprobe.ui.Screen
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/** T-10, T-15, T-17–19, T-25–26, T-28, T-42, T-44, T-53. Screenshots stay in the QA sandbox. */
class PresentationDeviceTest : IsolatedDeviceTest() {
    @get:Rule val rule = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext
    private val prefs get() = app.getSharedPreferences("settings", 0)
    private val capture get() = InstrumentationRegistry.getArguments().getString("visual") == "true"

    private fun screenshot(name: String) {
        if (!capture) return
        rule.waitForIdle()
        // Android's native ripple uses RenderThread time, independent of the
        // Compose clock. Sample the settled selection fill after touch release.
        // 450 ms still captured a tinted ripple on the 412 dp / 130% emulator.
        // This is only for the reference screenshot, outside the timing tests.
        if (name=="selection") android.os.SystemClock.sleep(850)
        // PixelCopy the tested window. Display-wide screenshots can lag a frame
        // behind semantics or include a system toast from a previous fixture.
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        File(app.cacheDir, "qa-$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun launch(file: File? = null) = ActivityScenario.launch<MainActivity>(
        Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply {
            if (file != null) putExtra("locate_id", Uri.fromFile(file).toString())
        })

    private fun waitFor(name: String) {
        rule.waitUntil(20_000) { rule.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun viewModelKeepsTabAndSelectionAcrossRecreationAndBackCancellation() {
        val root=File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "Tabs-${UUID.randomUUID().toString().take(6)}")
        check(root.mkdir())
        val previous=prefs.all
        val file=File(root,"进度-${root.name.takeLast(6)}.txt")
        try {
            file.writeText("check state")
            prefs.edit().putBoolean("setup_done",true).putBoolean("grid",false).putInt("startup",2).commit()
            launch(file).use { scenario ->
                waitFor(file.name)
                rule.onNodeWithText(file.name).performTouchInput { longClick() }
                rule.onNodeWithText("已选 1 项").assertIsDisplayed()
                lateinit var vm:FmUiViewModel
                scenario.onActivity { vm=ViewModelProvider(it)[FmUiViewModel::class.java] }
                scenario.recreate()
                waitFor(file.name)
                rule.onNodeWithText("已选 1 项").assertIsDisplayed()
                scenario.onActivity {
                    check(vm===ViewModelProvider(it)[FmUiViewModel::class.java])
                    check(vm.ui.selected==setOf(Uri.fromFile(file).toString()))
                }
                rule.onNodeWithContentDescription("取消选择").performClick()
                rule.onNodeWithContentDescription("新建标签页").performClick()
                waitFor("选择位置")
                rule.onAllNodesWithText("选择位置").assertCountEquals(1)
                rule.onNodeWithText("最近位置").assertDoesNotExist()
                rule.onNodeWithText("存储设备").assertIsDisplayed()
                rule.onNodeWithText("手机存储").assertIsDisplayed()
                rule.onNodeWithText("仅授权指定文件夹").assertExists()
                screenshot("locations")
                scenario.onActivity {
                    val dispatcher=it.onBackPressedDispatcher
                    dispatcher.dispatchOnBackStarted(BackEventCompat(0f,400f,0f,BackEventCompat.EDGE_LEFT))
                    dispatcher.dispatchOnBackProgressed(BackEventCompat(100f,400f,.55f,BackEventCompat.EDGE_LEFT))
                }
                rule.waitForIdle()
                scenario.onActivity { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
                rule.onNodeWithContentDescription("关闭选择位置").assertIsDisplayed().performClick()
                waitFor(file.name)
                rule.onNodeWithContentDescription("关闭${root.name}").performClick()
                rule.waitUntil(20000) {
                    vm.ui.screen==Screen.FOLDERS && vm.ui.parent==vm.ui.app.repo.workspaceId && !vm.ui.loading
                }
                check(vm.ui.tabs.isEmpty())
                rule.onNodeWithTag("workspace-tab").assertIsDisplayed()
                rule.onNodeWithTag("recent-tab").assertDoesNotExist()
                rule.onNodeWithContentDescription("关闭工作区").assertDoesNotExist()
                rule.onNodeWithContentDescription("新建标签页").assertIsDisplayed()
                rule.onAllNodesWithText("工作区").assertCountEquals(1)
                screenshot("home")
                rule.onNodeWithContentDescription("新建标签页").performClick()
                rule.onNodeWithText("手机存储").performClick()
                rule.waitUntil(20_000) {
                    vm.ui.parent == Uri.fromFile(Environment.getExternalStorageDirectory()).toString() && !vm.ui.loading
                }
                rule.onNodeWithContentDescription("关闭手机存储").assertIsDisplayed()
                screenshot("storage")
                rule.onNodeWithContentDescription("侧栏").performClick()
                rule.onNodeWithTag("drawer-recent").assertIsDisplayed().performClick()
                rule.waitUntil(30_000) {
                    vm.ui.screen == Screen.HOME && vm.ui.files.any { it.id == Uri.fromFile(file).toString() }
                }
                rule.onNodeWithTag("recent-tab").assertIsDisplayed()
                rule.onNodeWithContentDescription("关闭最近文件").assertIsDisplayed()
                rule.onAllNodes(hasText("最近文件") and hasAnyAncestor(hasTestTag("navigation-drawer")).not()).assertCountEquals(1)
                rule.onNodeWithContentDescription("搜索文件").assertIsDisplayed()
                screenshot("recent")
                rule.onNodeWithContentDescription("侧栏").performClick()
                rule.onNode(hasText("文档") and hasAnyAncestor(hasTestTag("navigation-drawer"))).performClick()
                rule.waitUntil(20_000) {
                    vm.ui.screen == Screen.CATEGORY && vm.ui.files.any { it.id == Uri.fromFile(file).toString() }
                }
                rule.onAllNodes(hasText("文档") and hasAnyAncestor(hasTestTag("navigation-drawer")).not()).assertCountEquals(1)
                screenshot("documents")
                val inDrawer=hasAnyAncestor(hasTestTag("navigation-drawer"))
                for (name in Discovery.categories.drop(1)) {
                    rule.onNodeWithContentDescription("侧栏").performClick()
                    rule.onNode(hasText(name) and inDrawer).performScrollTo().performClick()
                    rule.waitUntil(10_000) { vm.ui.screen==Screen.CATEGORY && vm.ui.category==name }
                    rule.onAllNodes(hasText(name) and inDrawer.not()).assertCountEquals(1)
                }
            }
        } finally {
            restore(previous)
            root.deleteRecursively()
        }
    }

    @Test fun largeDirectoryPublishesAnIndependentVisibleBatch() {
        val repo=(app.applicationContext as FmApplication).repo
        val root=File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "Directory-${UUID.randomUUID()}")
        check(root.mkdir())
        try {
            repeat(257){check(File(root,"sample-$it.txt").createNewFile())}
            check(File(root,".fm-fixture.partial").createNewFile())
            val batches=mutableListOf<List<FileEntry>>()
            val all=repo.list(Uri.fromFile(root).toString()){batches.add(it)}
            check(batches.single().size==256)
            check(all.size==257 && all.containsAll(batches.single()))
            check(all.none{it.name.endsWith(".partial")})
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun lastPageRestoresSkipOnlyWhenSwipingBack() {
        val previous = prefs.all
        try {
            prefs.edit().putBoolean("setup_done", false).commit()
            launch().use {
                repeat(4) {
                    rule.onNodeWithText("跳过").assertIsDisplayed()
                    rule.onNodeWithText("下一步").performClick()
                    rule.waitForIdle()
                }
                rule.onNodeWithText("跳过").assertDoesNotExist()
                screenshot("last")
                // Keep the gesture inside the pager, outside Android's system Back edge.
                rule.onRoot().performTouchInput { swipe(centerLeft + Offset(width*.15f,0f), centerRight - Offset(width*.15f,0f)) }
                rule.waitUntil(10_000) { rule.onNodeWithText("跳过").isDisplayed() }
                rule.onRoot().performTouchInput { swipe(centerRight - Offset(width*.15f,0f), centerLeft + Offset(width*.15f,0f)) }
                rule.waitUntil(10_000) { rule.onNodeWithText("开始设置").isDisplayed() }
                rule.onNodeWithText("跳过").assertDoesNotExist()
                rule.onNodeWithText("开始设置").performClick()
                rule.onNodeWithText("权限设置").assertIsDisplayed()
            }
        } finally {
            restore(previous)
        }
    }

    @Test fun tourAndAccessRemainUsable() {
        val previous = prefs.all
        try {
            prefs.edit().putBoolean("setup_done", false).remove("tabs").remove("lastRecent")
                .remove("last").remove("lastWorkspace").remove("startup").commit()
            launch().use {
                rule.onNodeWithText("下一步").assertIsDisplayed()
                screenshot("tour")
                rule.onNodeWithText("下一步").performClick()
                // Wait for pager layout after a display override as well as animation idle.
                rule.waitUntil(10_000) { rule.onNodeWithText("两个目录，来回切换").isDisplayed() }
                rule.onNodeWithText("复制后切到目标文件夹，在右上角菜单中粘贴。移动时先选位置，再确认。").assertIsDisplayed()
                screenshot("menupaste")
                rule.onNodeWithText("跳过").performClick()
                val granted = Environment.isExternalStorageManager() ||
                    app.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled() ||
                    app.contentResolver.persistedUriPermissions.any { it.isReadPermission && android.provider.DocumentsContract.isTreeUri(it.uri) }
                val label = if (granted) "开始使用" else "暂不授权，开始使用"
                rule.onNodeWithText(label).assertIsDisplayed()
                rule.onAllNodesWithText("开始使用", substring = true).assertCountEquals(1)
                rule.onNodeWithText("暂时跳过").assertDoesNotExist()
                screenshot("access")
                rule.onNodeWithText(label).performClick()
                rule.waitUntil(20_000) { rule.onNodeWithTag("workspace-tab").isDisplayed() }
                check(prefs.getBoolean("setup_done", false))
                rule.onNodeWithTag("workspace-tab").assertIsDisplayed()
                rule.onNodeWithTag("recent-tab").assertDoesNotExist()
                rule.onNodeWithTag("folder-tab-0").assertDoesNotExist()
            }
        } finally {
            restore(previous)
        }
    }

    @Test fun archiveSwipesOnlyWithinTheCurrentDirectory() {
        val root=File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "Gallery-${UUID.randomUUID()}")
        check(root.mkdir())
        val before=prefs.all
        val scratch=File(app.cacheDir,"preview-work")
        val retained=scratch.list().orEmpty().toSet()
        val zip=File(root,"图库.zip")
        try {
            java.util.zip.ZipOutputStream(zip.outputStream()).use { out ->
                listOf("相册/青.png","相册/橙.png","别处/红.png").forEachIndexed { i,name ->
                    out.putNextEntry(java.util.zip.ZipEntry(name))
                    val bitmap=Bitmap.createBitmap(160,160,Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(listOf(0xff027987,0xffef9424,0xffcc2244)[i].toInt())
                    check(bitmap.compress(Bitmap.CompressFormat.PNG,100,out))
                    bitmap.recycle()
                    out.closeEntry()
                }
            }
            prefs.edit().putBoolean("setup_done",true).putBoolean("grid",false).commit()
            launch(zip).use { scenario ->
                waitFor(zip.name)
                rule.onNodeWithText(zip.name).performClick()
                rule.waitUntil(10_000) {
                    rule.onAllNodesWithText("相册").fetchSemanticsNodes().isNotEmpty() ||
                        rule.onAllNodesWithText("无法打开压缩包").fetchSemanticsNodes().isNotEmpty()
                }
                screenshot("members")
                rule.onNodeWithText("相册").performClick()
                waitFor("青.png")
                rule.onNodeWithText("青.png").performClick()
                fun imageReady(name:String) {
                    rule.waitUntil(15_000) { rule.onNodeWithContentDescription(name).isDisplayed() }
                    rule.onNodeWithText("分享").assertDoesNotExist()
                }
                imageReady("青.png")
                rule.onNodeWithContentDescription("青.png").performTouchInput { swipeLeft() }
                imageReady("橙.png")
                rule.onNodeWithContentDescription("橙.png").performTouchInput { swipeLeft() }
                imageReady("橙.png")
                screenshot("archive")
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                waitFor("全部解压")
                rule.onNodeWithText("青.png").assertIsDisplayed()
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                waitFor("相册")
                check(scratch.list().orEmpty().all { it in retained })
                check(zip.length()>0)
            }
        } finally {
            restore(before)
            root.deleteRecursively()
        }
    }

    @Test fun stageFromSelectionAndReturnWithoutDeletingSource() {
        val catalog=(app.applicationContext as FmApplication).catalog
        val root=File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "Staging-${UUID.randomUUID()}")
        check(root.mkdir())
        val file=File(root,"交付核对-${root.name.takeLast(6)}.txt")
        val id=Uri.fromFile(file).toString()
        val previous=prefs.all
        try {
            check(catalog.queue().count{it.available}<20) { "This test needs a free slot" }
            file.writeText("keep original")
            prefs.edit().putBoolean("setup_done",true).putBoolean("grid",false)
                .putBoolean("float",false).putBoolean("closedTip",true)
                .remove("edge").remove("height").commit()
            launch(file).use { scenario ->
                waitFor(file.name)
                rule.onNodeWithText(file.name).performTouchInput { longClick() }
                rule.onNodeWithText("暂存").performClick()
                rule.waitUntil(20_000){catalog.queue().any{it.available&&it.id==id}}
                rule.waitUntil(20_000){rule.onAllNodesWithContentDescription("打开文件暂存区").fetchSemanticsNodes().isNotEmpty()}
                // The transient snackbar overlaps the bottom drop area. Wait for
                // its real dismissal before measuring and tapping the settled ball.
                rule.waitUntil(20_000) { rule.onAllNodesWithText("文件已暂存").fetchSemanticsNodes().isEmpty() }
                check(!prefs.contains("float") && !prefs.contains("closedTip"))
                val ball = rule.onNodeWithTag("stage-ball")
                val window = rule.onRoot().fetchSemanticsNode().boundsInRoot
                val start = ball.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                check(start.center.x > window.center.x)
                screenshot("ballright")
                // Release inside the former bottom-center dismissal area, slightly left of center.
                val drag = Offset(window.width * .38f, window.bottom - start.height * .65f) - start.center
                ball.performTouchInput {
                    down(center)
                    moveBy(drag * .3f)
                    moveBy(drag * .7f)
                    up()
                }
                rule.onNodeWithText("拖到这里关闭").assertDoesNotExist()
                val end = ball.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                check(end.center.x < window.center.x && end.center.y > start.center.y)
                check(prefs.getFloat("edge", -1f) == 0f && prefs.getFloat("height", -1f) > .9f)
                screenshot("ballleft")
                scenario.recreate()
                rule.waitUntil(20_000) { ball.isDisplayed() }
                val restored = ball.fetchSemanticsNode().boundsInRoot
                check((restored.center - end.center).getDistance() < 3f)
                ball.performTouchInput { click() }
                rule.waitUntil(20_000) { rule.onNodeWithContentDescription("暂存设置").isDisplayed() }
                waitFor(file.name)
                rule.onNodeWithText("全部分享").assertIsDisplayed()
                screenshot("stage")
                rule.onNode(hasText("清空") and hasAnySibling(hasText("全部分享"))).performClick()
                rule.onNodeWithText("取消").performClick()
                check(catalog.queue().any{it.id==id})
                rule.onNodeWithText(file.name).performTouchInput { longClick() }
                rule.onNodeWithText("移除").performClick()
                rule.waitUntil(20_000){catalog.queue().none{it.id==id}}
                check(file.readText()=="keep original")
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                waitFor(file.name)
                rule.onNodeWithContentDescription("页面菜单").assertIsDisplayed()
            }
        } finally {
            if(catalog.queue().any{it.id==id})catalog.removeQueue(id)
            restore(previous)
            root.deleteRecursively()
        }
    }

    @Test fun invalidOnlyStageRemainsReachableUntilClearAndExpiry() {
        val application = app.applicationContext as FmApplication
        val catalog = application.catalog
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        // A previous Chrome run can leave two staged PDFs. Only borrow a queue
        // known to contain those exact fixtures, and restore its original timer.
        val originals = catalog.queue()
        for (entry in originals) {
            val run = checkNotNull(Regex("[ab]-([a-f0-9]{8})[.]pdf").matchEntire(entry.name)).groupValues[1]
            check(entry.id == Uri.fromFile(File(downloads, "FileManagerQA-$run/${entry.name}")).toString())
        }
        val store = app.getSharedPreferences("delivery_catalog", 0)
        val session = store.all
        val previous = prefs.all
        val root = File(downloads, "StageState-${UUID.randomUUID()}")
        check(root.mkdir())
        val source = File(root, "原件.txt").apply { writeText("retained") }
        val relocated = File(root, "已移动.txt")
        val ball = rule.onNodeWithTag("stage-ball")
        try {
            check(prefs.edit().putBoolean("setup_done", true).putInt("startup", 2)
                .putBoolean("stageNotifications", false).putBoolean("float", false).putInt("theme", 2)
                .putFloat("edge", 0f).commit())
            originals.forEach { catalog.removeQueue(it.id) }
            catalog.setDuration(0)
            catalog.enqueue(listOf(Uri.fromFile(source).toString()))
            check(source.renameTo(relocated))
            launch().use { scenario ->
                rule.waitUntil(20_000) { ball.isDisplayed() }
                ball.assertTextEquals("!")
                screenshot("invalidball")
                ball.performClick()
                waitFor(source.name)
                rule.onNodeWithText("全部分享").assertIsNotEnabled()
                rule.onNodeWithText("清空").performClick()
                rule.onNodeWithText("原文件将保留", substring = true).assertIsDisplayed()
                rule.onNodeWithText("继续").performClick()
                waitFor("暂存区是空的")
                check(catalog.queue().isEmpty() && relocated.readText() == "retained")
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                rule.waitUntil(20_000) { rule.onNodeWithTag("workspace-tab").isDisplayed() }
                ball.assertDoesNotExist()
                catalog.enqueue(listOf(Uri.fromFile(relocated).toString()))
                scenario.onActivity { ViewModelProvider(it)[FmUiViewModel::class.java].ui.refresh() }
                rule.waitUntil(20_000) { ball.isDisplayed() }
                ball.assertTextEquals("1")
                screenshot("darkball")
                val more = (2..20).map { n ->
                    Uri.fromFile(File(root, "item-$n.txt").apply { writeText("sample") }).toString()
                }
                catalog.enqueue(more)
                scenario.onActivity { ViewModelProvider(it)[FmUiViewModel::class.java].ui.refresh() }
                rule.waitUntil(20_000) { rule.onNodeWithText("20").isDisplayed() }
                ball.assertTextEquals("20")
                screenshot("fullball")
                catalog.setDuration(1500)
                scenario.onActivity { ViewModelProvider(it)[FmUiViewModel::class.java].ui.refresh() }
                rule.waitUntil(10_000) { rule.onAllNodesWithTag("stage-ball").fetchSemanticsNodes().isEmpty() }
                check(catalog.queue().isEmpty() && relocated.readText() == "retained")
            }
        } finally {
            catalog.releasePins()
            val edit = store.edit()
            for (key in listOf("queue", "session", "deadline", "duration")) {
                when (val value = session[key]) {
                    null -> edit.remove(key)
                    is String -> edit.putString(key, value)
                    is Long -> edit.putLong(key, value)
                }
            }
            check(edit.commit())
            restore(previous)
            application.stageAlerts.update()
            check(root.deleteRecursively())
        }
    }

    @Test fun switchLayoutAndReverseSelection() {
        val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "Ui-${UUID.randomUUID().toString().take(6)}")
        check(root.mkdir())
        val previous = prefs.all
        try {
            val pdf = File(root,"项目需求说明书_V3.2.pdf")
            instrumentation.context.assets.open("qq-dl-20261209-02.pdf").use { src ->
                pdf.outputStream().use { src.copyTo(it) }
            }
            check(File(root,"项目资料").mkdir())
            File(root,"年度项目需求说明书及验收记录_最终版本_归档.txt").writeText("验收")
            File(root,"会议纪要.txt").writeText("纪要")
            prefs.edit().putBoolean("setup_done",true).putBoolean("grid",false).commit()
            launch(pdf).use { scenario ->
                waitFor(pdf.name)
                rule.onNodeWithText(pdf.name).assertIsDisplayed()
                screenshot("folder")
                rule.onNodeWithContentDescription("${pdf.name}的操作").performClick()
                rule.onNodeWithText("重命名").performScrollTo().performClick()
                rule.waitUntil(10_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
                rule.onNodeWithText("取消").performClick()
                check(pdf.isFile)
                rule.onNodeWithText(pdf.name).performTouchInput { longClick() }
                rule.onNodeWithText("已选 1 项").assertIsDisplayed()
                screenshot("selection")
                rule.onNodeWithText(pdf.name).performClick()
                rule.onNodeWithText("已选 0 项").assertIsDisplayed()
                rule.onNodeWithContentDescription("取消选择").performClick()
                rule.onNodeWithContentDescription("页面菜单").performClick()
                rule.onNodeWithText("切换视图").performScrollTo().performClick()
                rule.waitForIdle()
                rule.onNodeWithText(pdf.name).assertIsDisplayed()
                check(prefs.getBoolean("grid",false))
                screenshot("grid")
                rule.onNodeWithContentDescription("搜索文件").performClick()
                rule.onNode(hasSetTextAction()).assertIsDisplayed()
                screenshot("search")
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                waitFor(pdf.name)
                rule.onNodeWithContentDescription("侧栏").performClick()
                rule.onNodeWithText("文件分类").assertIsDisplayed()
                val inDrawer = hasAnyAncestor(hasTestTag("navigation-drawer"))
                for (title in listOf("工作区", "文件暂存区", "最近位置", "存储设备", "手机存储", "后台任务")) {
                    rule.onNode(hasText(title) and inDrawer).assertDoesNotExist()
                }
                for (title in listOf("最近文件", "回收站", "设置") + Discovery.categories) {
                    rule.onNode(hasText(title) and inDrawer).assertExists()
                }
                rule.waitUntil(20000) {
                    rule.onAllNodes(hasText("文档") and hasText("0").not() and hasText("…").not())
                        .fetchSemanticsNodes().isNotEmpty()
                }
                screenshot("drawer")
                rule.onNodeWithText("文件分类").performClick()
                rule.onNodeWithText("设置").performScrollTo().performClick()
                rule.onNodeWithText("外观设置").assertIsDisplayed()
                screenshot("settings")
                rule.onNodeWithText("文件暂存区").performScrollTo().performClick()
                rule.onNodeWithText("悬浮入口").assertDoesNotExist()
                rule.onNodeWithText("暂存有效期").assertIsDisplayed()
                screenshot("stagesettings")
                rule.onNodeWithText("暂存通知").performScrollTo().assertIsDisplayed()
                screenshot("stagenotices")
                rule.onNodeWithContentDescription("返回").performClick()
                rule.onNodeWithText("隐私设置").performScrollTo().performClick()
                rule.onNodeWithText("记录搜索历史").assertIsDisplayed()
                rule.onNodeWithText("最近位置", substring = true).assertDoesNotExist()
                screenshot("privacy")
                rule.onNodeWithContentDescription("返回").performClick()
                rule.onNodeWithText("外观设置").performScrollTo().performClick()
                rule.onNodeWithText("深色").assertIsDisplayed()
                if(capture){
                    rule.mainClock.autoAdvance=false
                    try {
                        screenshot("light")
                        rule.onNodeWithText("深色").performClick()
                        rule.mainClock.advanceTimeBy(80)
                        screenshot("transition")
                        // Reverse and redirect the same in-flight theme transition.
                        rule.onNodeWithText("浅色").performClick()
                        rule.mainClock.advanceTimeBy(48)
                        rule.onNodeWithText("深色").performClick()
                        rule.mainClock.advanceTimeBy(400)
                    } finally {rule.mainClock.autoAdvance=true}
                }else rule.onNodeWithText("深色").performClick()
                check(prefs.getInt("theme",0)==2)
                screenshot("dark")
                rule.onNodeWithContentDescription("返回").performClick()
                rule.onNodeWithContentDescription("返回").performClick()
                waitFor(pdf.name)
                rule.onNodeWithContentDescription("新建标签页").performClick()
                rule.onNodeWithText("存储设备").assertIsDisplayed()
                screenshot("darklocations")
            }
        } finally {
            restore(previous)
            root.deleteRecursively()
        }
    }

    private fun restore(previous:Map<String,*>) {
        val edit = prefs.edit()
        for (key in listOf("grid","setup_done","tabs","last","lastRecent","lastWorkspace","activeIndex","theme",
            "row","offset","edge","height","startup","dismissed","stageNotifications")) {
            when(val value = previous[key]) {
                null -> edit.remove(key)
                is Boolean -> edit.putBoolean(key,value)
                is String -> edit.putString(key,value)
                is Int -> edit.putInt(key,value)
                is Float -> edit.putFloat(key,value)
            }
        }
        edit.commit()
    }
}
