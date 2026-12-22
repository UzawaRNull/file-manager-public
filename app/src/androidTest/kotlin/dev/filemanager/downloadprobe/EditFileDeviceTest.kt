package dev.filemanager.downloadprobe

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.compose.ui.text.input.TextFieldValue
import dev.filemanager.downloadprobe.ui.EditorModel
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class EditFileDeviceTest : IsolatedDeviceTest() {
    private val app get() = FmApplication.instance
    private val repo get() = app.repo
    private val storage get() = EditStorage(app)

    private fun withFixture(parent: String, block: (FileEntry) -> Unit) {
        val folder = repo.create(parent, "qa-editor-${UUID.randomUUID()}", DocumentsContract.Document.MIME_TYPE_DIR)
        try {
            val entry = repo.create(folder.id, "测试.md", "text/markdown")
            repo.openWrite(entry.id).use { it.write("before".toByteArray()) }
            block(entry)
        } finally {
            check(folder.name.startsWith("qa-editor-") && folder.parentId == parent)
            repo.delete(folder.id)
        }
    }

    private fun body(id: String) = repo.openRead(id).bufferedReader().use { it.readText() }

    @Test fun savesInPrivateAndOrdinaryFoldersDetectStaleCopiesAndKeepOldReadGrantsStale() {
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        listOf(repo.workspaceRoot().id, Uri.fromFile(downloads).toString()).forEach { parent ->
            withFixture(parent) { entry ->
                val (source, document) = storage.readText(entry.id)
                val grant = app.catalog.documentId(entry.id)
                val edited = document.copy(text = "新内容\n")
                val current = storage.saveText(source, edited)
                assertEquals(edited.text, body(entry.id))
                assertTrue(runCatching { app.catalog.resolve(grant) }.isFailure)
                assertTrue(runCatching { storage.saveText(source, document) }.isFailure)
                assertTrue(runCatching { storage.saveText(current, document, entry.name) }.isFailure)
                val copy = storage.saveText(current, document, "另存.md")
                assertEquals("before", body(copy.entry.id))
                assertEquals(edited.text, body(entry.id))
                assertEquals(2, repo.operationChildren(requireNotNull(entry.parentId)).size)
            }
        }
    }

    @Test fun temporaryEditorUriIsSingleFileAndRevokedBeforeWriteBack() {
        withFixture(repo.workspaceRoot().id) { entry ->
            val draft = storage.prepareExternal(entry.id)
            val grant = EditProvider.issue(app, draft)
            val resolver = app.contentResolver
            try {
                assertEquals(entry.mime, resolver.getType(grant))
                val unrelated = Uri.withAppendedPath(grant, "other")
                assertTrue(runCatching { resolver.openInputStream(unrelated)?.close() }.isFailure)
                resolver.openOutputStream(grant, "wt")!!.use { it.write("after".toByteArray()) }
                assertEquals("before", body(entry.id))
                EditProvider.revoke(app, grant)
                assertTrue(runCatching { resolver.openInputStream(grant)?.close() }.isFailure)
                assertTrue(draft.hasChanges())
                storage.saveExternal(draft)
                assertEquals("after", body(entry.id))
            } finally {
                EditProvider.revoke(app, grant)
                draft.scratch.delete()
            }
        }
    }

    @Test fun editorUndoRedoFindAndBranch() {
        val model = EditorModel()
        model.input(TextFieldValue("abc 中文"))
        model.input(TextFieldValue("xyz"))
        model.step(false)
        assertTrue(model.find("中文"))
        assertEquals(4, model.field.selection.start)
        model.step(true)
        assertEquals("xyz", model.field.text)
        model.step(false)
        model.input(TextFieldValue("new"))
        assertFalse(model.canRedo)
        assertFalse(model.find("xyz"))
    }
}
