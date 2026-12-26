package dev.filemanager.downloadprobe

import android.provider.DocumentsContract
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import dev.filemanager.downloadprobe.ui.EditorHost
import dev.filemanager.downloadprobe.ui.FmTheme
import dev.filemanager.downloadprobe.ui.UiController
import org.junit.Rule
import org.junit.Test
import java.util.UUID

/** Test the interactive form with a private, isolated fixture and no external editor dependency. */
class EditorUiDeviceTest : IsolatedDeviceTest() {
    @get:Rule val rule = createComposeRule()

    @Test fun noExternalHandlerOnlyAcknowledgesAndKeepsOriginal() {
        val app = FmApplication.instance
        val repo = app.repo
        val file = repo.create(repo.workspaceRoot().id, "qa-${UUID.randomUUID()}.fdqa", "application/x-filedock-qa")
        try {
            repo.openWrite(file.id).use { it.write("keep".toByteArray()) }
            rule.setContent {
                val scope = rememberCoroutineScope()
                val ui = remember { UiController(app, scope) }
                var open by remember { mutableStateOf(true) }
                FmTheme { if (open) EditorHost(ui,file) { open=false } }
            }
            rule.waitUntil(10_000) { rule.onNodeWithText("选择应用").isDisplayed() }
            rule.onNodeWithText("取消").assertIsDisplayed()
            rule.onNodeWithText("选择应用").performClick()
            rule.waitUntil(15_000) { rule.onNodeWithText("未找到可用的应用").isDisplayed() }
            rule.onNodeWithText("原文件已保留", substring=true).assertIsDisplayed()
            rule.onNodeWithText("取消").assertDoesNotExist()
            val button=rule.onNodeWithText("知道了").assertIsDisplayed()
            val dialog=rule.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
            check(kotlin.math.abs(button.fetchSemanticsNode().boundsInRoot.center.x-dialog.center.x)<2f)
            button.performClick()
            rule.onNode(isDialog()).assertDoesNotExist()
            check(repo.openRead(file.id).bufferedReader().use { it.readText() }=="keep")
        } finally {
            check(file.name.startsWith("qa-") && file.parentId==repo.workspaceId)
            repo.delete(file.id)
        }
    }

    @Test fun editUndoRedoSaveAsThenDiscardKeepsOriginalAndEditedCopy() {
        val app = FmApplication.instance
        val repo = app.repo
        val folder = repo.create(repo.workspaceRoot().id, "qa-form-${UUID.randomUUID()}", DocumentsContract.Document.MIME_TYPE_DIR)
        try {
            val file = repo.create(folder.id, "note.txt", "text/plain")
            repo.openWrite(file.id).use { it.write("original".toByteArray()) }
            rule.setContent {
                val scope = rememberCoroutineScope()
                val ui = remember { UiController(app, scope) }
                var open by remember { mutableStateOf(true) }
                FmTheme {
                    if (open) EditorHost(ui, file) { open = false }
                }
            }
            val field = rule.onNodeWithTag("editor-text")
            rule.waitUntil(15_000) { field.isDisplayed() }
            field.performTextReplacement("edited")
            rule.onNodeWithText("撤销").performClick()
            field.assertTextEquals("original")
            rule.onNodeWithText("重做").performClick()
            field.assertTextEquals("edited")
            rule.onNodeWithContentDescription("编辑选项").performClick()
            rule.onNodeWithText("另存为").performClick()
            rule.waitUntil(10_000) { rule.onNodeWithText("note (1).txt").isDisplayed() }
            rule.onNodeWithTag("editor-save-copy").performClick()
            rule.waitUntil(10_000) { rule.onNodeWithText("已保存").isDisplayed() }
            field.performTextReplacement("discard this")
            rule.onNodeWithContentDescription("返回").performClick()
            rule.onNodeWithText("放弃更改").performClick()
            field.assertDoesNotExist()
            val copy = repo.list(folder.id).single { it.name == "note (1).txt" }
            check(repo.openRead(file.id).bufferedReader().use { it.readText() } == "original")
            check(repo.openRead(copy.id).bufferedReader().use { it.readText() } == "edited")
        } finally {
            check(folder.name.startsWith("qa-form-") && folder.parentId == repo.workspaceId)
            repo.delete(folder.id)
        }
    }
}
