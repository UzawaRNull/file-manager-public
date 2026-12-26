package dev.filemanager.downloadprobe.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.filemanager.downloadprobe.EditProvider
import dev.filemanager.downloadprobe.EditableText
import dev.filemanager.downloadprobe.FileEntry
import dev.filemanager.downloadprobe.FileRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun EditorHost(ui: UiController, file: FileEntry, onClose: () -> Unit) {
    val model = viewModel<EditorModel>()
    fun finish() {
        if (model.justSaved) ui.notice = "已保存"
        model.clearDraft()
        onClose()
    }
    LaunchedEffect(file.id) { model.start(file) }
    LaunchedEffect(model.complete) { if (model.complete) finish() }
    when {
        model.complete -> Unit
        model.external -> ExternalEditor(ui, file, model, ::finish)
        model.source != null -> TextEditor(ui, model, ::finish)
        model.error != null -> EditorDialog("无法编辑此文本", model.error.orEmpty(), "使用外部应用",
            onCancel = ::finish, onAccept = model::useExternal)
        else -> LoadingEditor()
    }
}

@Composable
private fun LoadingEditor() {
    Dialog(onDismissRequest = {}) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = Palette.Canvas) {
            CircularProgressIndicator(Modifier.padding(24.dp))
        }
    }
}

@Composable
private fun EditorDialog(title: String, detail: String, accept: String, cancel: String? = "取消",
                         onCancel: () -> Unit, onDismiss: () -> Unit = onCancel, onAccept: () -> Unit) {
    ActionDialog(onDismiss) {
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        Text(detail, fontSize = 14.sp, lineHeight = 22.sp, color = Palette.Muted)
        if (cancel == null) {
            Primary(accept, Modifier.align(Alignment.CenterHorizontally).widthIn(min = 142.dp), onClick = onAccept)
        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton(onCancel, Modifier.weight(1f)) { Text(cancel) }
            Primary(accept, Modifier.weight(1.2f), onClick = onAccept)
        }
    }
}

@Composable
private fun SaveCopy(ui: UiController, file: FileEntry, dismiss: () -> Unit, save: (String) -> Unit) {
    val parent = file.parentId
    var error by remember { mutableStateOf<String?>(null) }
    var names by remember { mutableStateOf<Set<String>?>(null) }
    var folder by remember { mutableStateOf("") }
    var input by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(parent) {
        try {
            val (label, taken) = withContext(Dispatchers.IO) {
                val dir = requireNotNull(parent?.let { ui.app.repo.stat(it) }) { "原目录不可用" }
                require(dir.canWrite) { "原目录不允许新建文件" }
                dir.name to ui.app.repo.list(dir.id).map { it.name }.toSet()
            }
            folder = label
            names = taken
            if (input == null) input = EditableText.copyName(file.name, taken)
        } catch (e: Exception) { error = e.message ?: "读取目录失败" }
    }
    ActionDialog(dismiss) {
        Text("另存为", fontSize = 20.sp, fontWeight = FontWeight.Medium)
        val name = input.orEmpty()
        val taken = names
        val valid = taken != null && name !in taken && runCatching { FileRepository.validateName(name) }.isSuccess
        OutlinedTextField(name, { input = it }, label = { Text("文件名") }, singleLine = true,
            enabled = taken != null, isError = !valid && taken != null, modifier = Modifier.fillMaxWidth())
        Text(error ?: when {
            taken == null -> "正在读取文件夹"
            name in taken -> "已存在同名文件，请换一个名称"
            !valid -> "名称无效"
            else -> "保存到$folder"
        }, color = if (valid) Palette.Muted else Palette.Red, fontSize = 14.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(dismiss, Modifier.weight(1f)) { Text("取消") }
            Primary("保存", Modifier.weight(1f).testTag("editor-save-copy"), enabled = valid) { save(name) }
        }
    }
}

@Composable
private fun TextEditor(ui: UiController, model: EditorModel, finish: () -> Unit) {
    val source = model.source ?: return
    var menu by remember { mutableStateOf(false) }
    var panel by rememberSaveable { mutableStateOf("") }
    var size by rememberSaveable { mutableIntStateOf(16) }
    var search by rememberSaveable { mutableStateOf("") }
    var missed by remember { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    fun leave() {
        if (model.busy) return
        if (model.dirty) panel = "退出" else finish()
    }
    Dialog(onDismissRequest = ::leave, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Palette.Canvas).safeDrawingPadding().imePadding()) {
            TopBar(source.entry.name, ::leave) {
                TextButton({ model.save() }, enabled = !model.busy) { Text("保存") }
                Box {
                    GlyphButton(Glyph.More, "编辑选项") { if (!model.busy) menu = true }
                    DropdownMenu(menu, { menu = false }, Modifier.width(244.dp), containerColor = Palette.Canvas) {
                        listOf("另存为", "查找", "字号", "编码").forEach { label ->
                            DropdownMenuItem({ Text(label) }, { menu = false; panel = label })
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().background(Palette.High).heightIn(min = 52.dp).padding(start = 4.dp, end = 16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton({ model.step(false) }, Modifier.width(72.dp), enabled = model.canUndo && !model.busy) { Text("撤销") }
                TextButton({ model.step(true) }, Modifier.width(72.dp), enabled = model.canRedo && !model.busy) { Text("重做") }
                Spacer(Modifier.weight(1f))
                TextButton({ panel = "编码" }, enabled = !model.busy) { Text(model.encoding, color = Palette.Muted, fontSize = 13.sp) }
            }
            if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (panel == "查找") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(search, { search = it; missed = false }, modifier = Modifier.weight(1f),
                        label = { Text(if (missed) "未找到" else "查找") }, singleLine = true, isError = missed)
                    TextButton({
                        missed = !model.find(search)
                        if (!missed) requester.requestFocus()
                    }, enabled = search.isNotEmpty()) { Text("下一个") }
                    GlyphButton(Glyph.Close, "关闭查找") { panel = "" }
                }
            }
            BasicTextField(model.field, model::input,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp, vertical = 22.dp)
                    .focusRequester(requester).testTag("editor-text"),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = Palette.Ink, fontSize = size.sp, lineHeight = (size + 8).sp),
                cursorBrush = SolidColor(Palette.Blue), readOnly = model.busy)
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(source.folder, Modifier.weight(1f), color = Palette.Muted, fontSize = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(when { model.dirty -> "未保存"; model.justSaved -> "已保存"; else -> "可编辑" },
                    color = Palette.Blue, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
        when (panel) {
            "另存为" -> SaveCopy(ui, source.entry, { panel = "" }) { panel = ""; model.save(it) }
            "退出" -> EditorDialog("保存对文件的修改？", "${source.entry.name} 含有未保存的更改。",
                "保存", "放弃更改", finish, { panel = "" }) { panel = ""; model.save(exit = true) }
            "字号" -> ActionDialog({ panel = "" }) {
                Text("字号", fontSize = 20.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ size -= 2 }, enabled = size > 10) { Text("A−") }
                    Text("$size sp", Modifier.weight(1f), fontSize = size.sp)
                    TextButton({ size += 2 }, enabled = size < 40) { Text("A＋") }
                }
                Primary("完成", Modifier.fillMaxWidth()) { panel = "" }
            }
            "编码" -> ActionDialog({ panel = "" }) {
                Text("保存编码", fontSize = 20.sp)
                listOf("UTF-8", "UTF-16LE", "UTF-16BE", "GB18030", "ISO-8859-1").forEach {
                    ActionRow(if (it == model.encoding) Glyph.Check else Glyph.Document, it) {
                        model.encoding = it
                        panel = ""
                    }
                }
            }
        }
        model.error?.let {
            EditorDialog("未能保存", it, "另存为", onCancel = { model.error = null }) {
                model.error = null
                panel = "另存为"
            }
        }
    }
}

@Composable
private fun ExternalEditor(ui: UiController, file: FileEntry, model: EditorModel, finish: () -> Unit) {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        model.returned(it.resultCode == Activity.RESULT_OK)
    }
    val uri = model.launchUri
    LaunchedEffect(uri) {
        if (uri == null) return@LaunchedEffect
        model.launched()
        val edit = Intent(Intent.ACTION_EDIT).apply {
            setDataAndType(uri, file.mime)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(EditProvider.flags)
        }
        try {
            if (edit.resolveActivity(context.packageManager) == null) model.unavailable()
            else launcher.launch(Intent.createChooser(edit, "使用其他应用编辑"))
        } catch (_: ActivityNotFoundException) { model.unavailable() }
          catch (_: SecurityException) { model.unavailable() }
    }
    var saveCopy by rememberSaveable { mutableStateOf(false) }
    when {
        model.busy -> LoadingEditor()
        model.waitingForEditor -> Unit
        model.noHandler -> EditorDialog("未找到可用的应用", "此设备上没有支持编辑该格式的应用。原文件已保留。",
            "知道了", cancel = null, onCancel = finish, onAccept = finish)
        saveCopy -> SaveCopy(ui, file, { saveCopy = false }) { saveCopy = false; model.saveExternal(it) }
        model.confirmExternalSave -> EditorDialog("保存对文件的修改？",
            model.error ?: "请确认是否将外部编辑的更改写入「${file.name}」。",
            if (model.error != null) "另存为" else "保存", "放弃更改", finish, onDismiss = {}) {
            if (model.error != null) saveCopy = true else model.saveExternal()
        }
        model.error != null -> EditorDialog("无法编辑", model.error.orEmpty(), "知道了", onCancel = finish, onAccept = finish)
        else -> EditorDialog("允许编辑此文件？",
            "仅向所选应用临时授予「${file.name}」的读写权限。" +
                if (ui.app.repo.isWorkspace(file.id)) "其他工作区文件保持私有。" else "其他文件不受影响。",
            "选择应用", onCancel = finish) { model.prepare(file) }
    }
}
