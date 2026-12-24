package dev.filemanager.downloadprobe

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** T-03/T-07 and FILE-07 use real content in this run's own UUID directory. */
@RunWith(AndroidJUnit4::class)
class V1UiDeviceTest : IsolatedDeviceTest() {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun nestedNavigationUsesHistoryAndBreadcrumb() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FmApplication
        check(app.packageName == "dev.filemanager.downloadprobe.qa")
        val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "Nav-${UUID.randomUUID().toString().take(8)}")
        check(root.mkdir())
        val prefs = app.getSharedPreferences("settings", 0)
        val previous = prefs.getBoolean("setup_done", false)
        try {
            val start = File(root, "start.txt").apply { writeText("root") }
            val child = File(root, "child-${root.name}").apply { check(mkdir()) }
            File(child, "middle.txt").writeText("middle")
            val nested = File(child, "inner-${root.name}").apply { check(mkdir()) }
            File(nested, "leaf.txt").writeText("leaf")
            // Match the folder row rather than a breadcrumb or tab with the same name.
            val row = SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
            prefs.edit().putBoolean("setup_done", true).commit()
            val intent = Intent(app, MainActivity::class.java)
                .putExtra("locate_id", Uri.fromFile(start).toString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                waitForFile(start.name)
                compose.onNode(hasText(child.name) and row).performClick()
                waitForFile("middle.txt")
                compose.onNode(hasText(nested.name) and row).performClick()
                waitForFile("leaf.txt")
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                waitForFile("middle.txt")
                compose.onNode(hasText(nested.name) and row).performClick()
                waitForFile("leaf.txt")
                val crumbs = compose.onAllNodesWithText(root.name)
                crumbs.fetchSemanticsNodes().indices.map { crumbs[it] }
                    .single { it.isDisplayed() }.performClick()
                waitForFile(start.name)
                compose.onNodeWithText("leaf.txt").assertDoesNotExist()
            }
        } finally {
            prefs.edit().putBoolean("setup_done", previous).commit()
            root.deleteRecursively()
        }
    }

    @Test fun selectionOffersBothDeliveryActionsAndSearchRespectsScopeAndFilters() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val app = instrument.targetContext.applicationContext as FmApplication
        val marker = "qa-${UUID.randomUUID().toString().take(8)}"
        val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "FileManager-qa-ui-${UUID.randomUUID()}")
        check(root.mkdir()) { "Expected a new isolated QA directory" }
        val a = File(root,"A").apply { mkdirs() }
        val b = File(root,"B").apply { mkdirs() }
        val bytes = instrument.context.assets.open("qq-dl-20261209-02.pdf").use { it.readBytes() }
        val firstName = "$marker-scope.pdf"
        val secondName = "$marker-second.pdf"
        val first = File(a,firstName).apply { writeBytes(bytes) }
        File(a,secondName).writeBytes(bytes)
        File(b,firstName).writeBytes(bytes)
        val smallName = "$marker-filter-small.pdf"
        val largeName = "$marker-filter-large.txt"
        val oldName = "$marker-filter-old.pdf"
        val imageName = "$marker-filter-image.png"
        File(a,smallName).writeBytes(bytes)
        File(a,largeName).outputStream().use { out -> repeat(2048) { out.write(ByteArray(1024) { 'A'.code.toByte() }) } }
        val old = File(a,oldName).apply { writeBytes(bytes) }
        check(old.setLastModified(System.currentTimeMillis()-40L*24*60*60*1000)) { "Could not set controlled modification date" }
        writePng(File(a,imageName))
        val filters = setOf(smallName,largeName,oldName,imageName)
        val prefs = app.getSharedPreferences("settings",0)
        val previous = prefs.getBoolean("setup_done",false)
        prefs.edit().putBoolean("setup_done",true).commit()
        val intent = Intent(app,MainActivity::class.java).putExtra("locate_id",Uri.fromFile(first).toString()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val scenario = ActivityScenario.launch<MainActivity>(intent)
        try {
            waitForFile(firstName)
            compose.onNodeWithText(firstName).performTouchInput { longClick() }
            compose.onNodeWithText("暂存").assertIsDisplayed()
            compose.onNodeWithText("分享",useUnmergedTree=true).assertIsDisplayed()
            compose.onNodeWithText(secondName).performScrollTo().performClick()
            compose.onNodeWithText("已选 2 项").assertExists()
            compose.onNodeWithText("暂存").assertIsDisplayed()
            compose.onNodeWithText("分享",useUnmergedTree=true).assertIsDisplayed()
            // T-18: moving still owns a temporary destination tab. Copy now stays
            // in place and is exercised with real targets by WorkspaceUiDeviceTest.
            compose.onNodeWithText("移动",useUnmergedTree=true).performClick()
            compose.onNodeWithText("移动到此处").assertIsNotEnabled()
            compose.onNodeWithText("存储设备").assertIsDisplayed()
            compose.onNodeWithText("最近位置").assertDoesNotExist()
            compose.onNodeWithContentDescription("取消选择位置").assertIsDisplayed()
            compose.onNodeWithText("取消").performClick()
            compose.onNodeWithText("已选 2 项").assertExists()
            compose.onNodeWithContentDescription("取消选择").performClick()
            compose.onNodeWithContentDescription("搜索文件").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("$marker-scope")
            compose.onNodeWithContentDescription("搜索范围").performClick()
            compose.onNodeWithText("全部可访问存储").performClick()
            compose.waitUntil(20000) { compose.onAllNodesWithText(firstName).fetchSemanticsNodes().size==2 }
            compose.onNodeWithContentDescription("搜索范围").performClick()
            compose.onNodeWithText("当前文件夹").performClick()
            compose.waitUntil(20000) { compose.onAllNodesWithText(firstName).fetchSemanticsNodes().size==1 }

            compose.onNode(hasSetTextAction()).performTextReplacement("$marker-absent")
            waitForFile("没有匹配的文件或文件夹")
            compose.onNodeWithText("换个关键词或移除部分筛选条件").assertDoesNotExist()
            compose.onNode(hasSetTextAction()).performTextReplacement("$marker-filter")
            // Submit through the IME so its viewport no longer hides lazy results.
            compose.onNode(hasSetTextAction()).performImeAction()
            expectFiles(filters,filters)
            applyFilter("图片")
            expectFiles(filters,setOf(imageName))
            applyFilter("1–10 MB")
            expectFiles(filters,setOf(largeName))
            applyFilter("小于 1 MB")
            expectFiles(filters,setOf(smallName,oldName,imageName))
            applyFilter("过去 7 天")
            expectFiles(filters,setOf(smallName,largeName,imageName))
            applyFilter("文档","小于 1 MB","过去 30 天")
            expectFiles(filters,setOf(smallName))
        } finally {
            scenario.close()
            prefs.edit().putBoolean("setup_done",previous).commit()
            root.deleteRecursively() // Only this run's newly-created UUID root, never a user directory.
        }
    }

    @Test fun pdfAndImagePreviewRenderActualFixtureContent() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val app = instrument.targetContext.applicationContext as FmApplication
        val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),"FileManager-qa-preview-${UUID.randomUUID()}")
        check(root.mkdir())
        val pdf = File(root,"preview.pdf").apply { writeBytes(instrument.context.assets.open("qq-dl-20261209-02.pdf").use { it.readBytes() }) }
        val image = File(root,"preview.png").also(::writePng)
        val prefs = app.getSharedPreferences("settings",0)
        val previous = prefs.getBoolean("setup_done",false)
        // An incoming location request must work even if the setup screen would be the default.
        prefs.edit().putBoolean("setup_done",false).commit()
        val scenario = ActivityScenario.launch<MainActivity>(Intent(app,MainActivity::class.java).putExtra("locate_id",Uri.fromFile(pdf).toString()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            waitForFile(pdf.name)
            compose.onNodeWithText(pdf.name).performClick()
            compose.waitUntil(20000) { compose.onAllNodesWithContentDescription("${pdf.name} 第 1 页").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("${pdf.name} 第 1 页").assertIsDisplayed()
            compose.onNodeWithText("第 1 / 1 页").assertExists()
            compose.onNodeWithContentDescription("用其他应用打开").assertExists()
            compose.onNodeWithContentDescription("返回").performClick()
            waitForFile(image.name)
            compose.onNodeWithText(image.name).performClick()
            compose.waitUntil(20000) { compose.onAllNodesWithContentDescription("用其他应用打开").fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(20000) { compose.onAllNodesWithContentDescription(image.name).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(image.name).assertIsDisplayed()
            compose.onNodeWithText("暂时无法预览").assertDoesNotExist()
        } finally {
            scenario.close()
            prefs.edit().putBoolean("setup_done",previous).commit()
            root.deleteRecursively()
        }
    }

    private fun applyFilter(vararg choices:String) {
        compose.onNodeWithText("类型").assertDoesNotExist()
        choices.forEachIndexed { index, choice ->
            compose.onNodeWithContentDescription("筛选").performClick()
            val dimension = when {
                "MB" in choice -> "大小"
                "天" in choice -> "时间"
                else -> "类型"
            }
            compose.onNodeWithText(dimension).performClick()
            if (index == 0) compose.onNodeWithText("重置").performClick()
            compose.onNode(hasText(choice) and hasAnyAncestor(hasTestTag("filters"))).performScrollTo().performClick()
            compose.onNodeWithText("应用筛选").performClick()
        }
    }
    private fun expectFiles(candidates:Set<String>,expected:Set<String>) {
        compose.waitUntil(20000) {
            candidates.filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }.toSet()==expected
        }
        expected.forEach { compose.onNodeWithText(it).assertExists() }
        (candidates-expected).forEach { compose.onNodeWithText(it).assertDoesNotExist() }
    }
    private fun waitForFile(name:String) {
        compose.waitUntil(20000) { compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun writePng(file:File) {
        val bitmap=Bitmap.createBitmap(24,24,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(34,105,81))
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
        bitmap.recycle()
    }
}
