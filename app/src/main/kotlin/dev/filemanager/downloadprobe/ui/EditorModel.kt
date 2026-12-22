package dev.filemanager.downloadprobe.ui

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.filemanager.downloadprobe.EditProvider
import dev.filemanager.downloadprobe.EditSource
import dev.filemanager.downloadprobe.EditStorage
import dev.filemanager.downloadprobe.EditableText
import dev.filemanager.downloadprobe.ExternalDraft
import dev.filemanager.downloadprobe.FileEntry
import dev.filemanager.downloadprobe.FmApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Retain the draft through rotation without putting arbitrary user text into a saved-state Bundle.
internal class EditorModel : ViewModel() {
    private val app get() = FmApplication.instance
    private val storage get() = EditStorage(app)
    private var openedId: String? = null
    var source by mutableStateOf<EditSource?>(null)
        private set
    private var saved by mutableStateOf<EditableText?>(null)
    var field by mutableStateOf(TextFieldValue())
        private set
    var encoding by mutableStateOf("UTF-8")
    private var undo by mutableStateOf(emptyList<TextFieldValue>())
    private var redo by mutableStateOf(emptyList<TextFieldValue>())
    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()
    val dirty get() = saved?.let { field.text != it.text || encoding != it.encoding } == true
    var justSaved by mutableStateOf(false)
        private set
    var external by mutableStateOf(false)
        private set
    private var draft: ExternalDraft? = null
    private var lease: Uri? = null
    var launchUri by mutableStateOf<Uri?>(null)
        private set
    var confirmExternalSave by mutableStateOf(false)
        private set
    var noHandler by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var complete by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)

    fun start(file: FileEntry) {
        if (openedId == file.id) return
        clearDraft()
        openedId = file.id
        external = !isText(file)
        if (!external) perform {
            val (initial, text) = withContext(Dispatchers.IO) { storage.readText(file.id) }
            source = initial
            saved = text
            field = TextFieldValue(text.text)
            encoding = text.encoding
        }
    }

    private fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        viewModelScope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) { error = e.message ?: "无法完成编辑，请检查文件和访问权限" }
            finally { busy = false }
        }
    }

    private fun history(previous: List<TextFieldValue>): List<TextFieldValue> {
        // Keep at least the most recent step, but avoid retaining dozens of entire large documents.
        val maxChars = Runtime.getRuntime().maxMemory() / 128
        var chars = field.text.length.toLong()
        val values = mutableListOf(field.copy(composition = null))
        for (old in previous) {
            chars += old.text.length
            if (chars > maxChars || values.size >= 64) break
            values.add(old)
        }
        return values
    }

    fun input(value: TextFieldValue) {
        if (busy) return
        if (value.text != field.text) {
            undo = history(undo)
            redo = emptyList()
        }
        field = value
    }

    fun step(forward: Boolean) {
        if (busy) return
        if (forward && canRedo) {
            undo = history(undo)
            field = redo.first()
            redo = redo.drop(1)
        } else if (!forward && canUndo) {
            redo = history(redo)
            field = undo.first()
            undo = undo.drop(1)
        }
    }

    fun find(query: String): Boolean {
        if (query.isEmpty()) return false
        var start = field.text.indexOf(query, field.selection.max, true)
        if (start < 0) start = field.text.indexOf(query, ignoreCase = true)
        if (start < 0) return false
        field = field.copy(selection = TextRange(start, start + query.length))
        return true
    }

    fun save(name: String? = null, exit: Boolean = false) = perform {
        val target = requireNotNull(source)
        if (name != null || dirty) {
            val old = requireNotNull(saved)
            val document = EditableText(field.text, encoding, if (encoding == old.encoding) old.bom else encoding.startsWith("UTF-16"))
            source = withContext(Dispatchers.IO) { storage.saveText(target, document, name) }
            saved = document
            if (name != null) {
                undo = emptyList()
                redo = emptyList()
            }
        }
        justSaved = true
        complete = exit
    }

    fun useExternal() {
        error = null
        external = true
    }

    fun prepare(file: FileEntry) = perform {
        val prepared = withContext(Dispatchers.IO) { storage.prepareExternal(file.id) }
        draft = prepared
        lease = EditProvider.issue(app, prepared)
        launchUri = lease
    }

    val waitingForEditor get() = lease != null

    fun launched() { launchUri = null }

    private fun revoke() {
        lease?.let { EditProvider.revoke(app, it) }
        launchUri = null
        lease = null
    }

    fun unavailable() {
        revoke()
        noHandler = true
    }

    fun returned(success: Boolean) {
        revoke()
        val edit = draft ?: return
        perform {
            val changed = withContext(Dispatchers.IO) { edit.hasChanges() }
            if (!changed) complete = true
            else {
                // Some external apps return RESULT_CANCELED after writing. Don't silently discard
                // those edits, or truncate the original after a failed handoff.
                confirmExternalSave = true
                if (success && edit.scratch.length() > 0L) commitExternal(edit)
            }
        }
    }

    fun saveExternal(name: String? = null) = perform { commitExternal(requireNotNull(draft), name) }

    private suspend fun commitExternal(edit: ExternalDraft, name: String? = null) {
        source = withContext(Dispatchers.IO) { storage.saveExternal(edit, name) }
        justSaved = true
        complete = true
    }

    fun clearDraft() {
        revoke()
        draft?.scratch?.delete()
        draft = null
        openedId = null
        saved = null
        source = null
        field = TextFieldValue()
        undo = emptyList()
        redo = emptyList()
        justSaved = false
        external = false
        confirmExternalSave = false
        noHandler = false
        complete = false
        error = null
    }

    override fun onCleared() = clearDraft()
}
