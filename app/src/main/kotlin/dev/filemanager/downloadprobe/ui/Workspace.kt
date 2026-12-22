package dev.filemanager.downloadprobe.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.filemanager.downloadprobe.*
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.*

internal data class ImportPrompt(val destination:String, val files:List<FileEntry>)
internal class TransferPicker(val into:String?=null,val stats:WorkspaceStats?=null) {
    val exporting get()=stats!=null
    val backupName="工作区备份_"+SimpleDateFormat("yyyyMMdd_HHmmss",Locale.ROOT).format(Date())
    var trail by mutableStateOf(emptyList<FileEntry>())
    var selected by mutableStateOf(emptySet<String>())
}

private class LocalFiles : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context:Context,input:Array<String>):Intent =
        super.createIntent(context,input).putExtra(Intent.EXTRA_LOCAL_ONLY,true)
}

@Composable internal fun WorkspaceDialogs(ui:UiController,grant:()->Unit) {
    val repo=ui.app.repo
    val picker=rememberLauncherForActivityResult(LocalFiles()){uris->
        val dest=ui.importTo
        ui.importTo=null
        if(dest!=null && uris.isNotEmpty()){
            runCatching { uris.distinct().map(repo::pickedId) }
                .onSuccess{ui.submit(TaskKind.COPY,it,dest)}
                .onFailure{ui.notice="无法读取所选文件，请重新选择"}
        }
    }
    LaunchedEffect(ui.importTo) {
        val into=ui.importTo ?: return@LaunchedEffect
        // Explicit document selection still works when storage access was skipped.
        if(ui.roots.isEmpty()){
            try { picker.launch(arrayOf("*/*")) }
            catch(_:android.content.ActivityNotFoundException){ui.importTo=null;ui.notice="没有可用的文件选择器"}
        } else {
            ui.transfer=TransferPicker(into=into)
            ui.importTo=null
        }
    }
    ui.importPrompt?.let{ prompt->
        val dismiss={ui.importPrompt=null}
        AlertDialog(onDismissRequest=dismiss,title={Text("导入到工作区")},text={
            Text("这里保存的是独立副本，编辑不会改变原文件。卸载应用会删除工作区文件，请提前全部导出。")
        },dismissButton={TextButton(dismiss){Text("取消")}},confirmButton={
            Primary(if(prompt.files.isEmpty())"选择文件" else "继续粘贴"){
                ui.prefs.edit().putBoolean("workspace_notice_seen",true).apply()
                ui.continueImport(prompt)
            }
        })
    }
    ui.exportStats?.let{stats->
        val dismiss={ui.exportStats=null}
        AlertDialog(onDismissRequest=dismiss,title={Text("导出整个工作区？")},text={
            Text("${stats.folders} 个文件夹，${stats.files} 个文件，共 ${fileSize(stats.bytes)}。\n\n包含隐藏文件、隐藏文件夹和空目录。保留目录结构及工作区原件。")
        },dismissButton={TextButton(dismiss){Text("取消")}},confirmButton={
            Primary("选择位置"){dismiss();ui.transfer=TransferPicker(stats=stats)}
        })
    }
    ui.transfer?.let { state-> key(state) { TransferDialog(ui,state,grant) } }
    ui.exported?.let { entry->
        val dismiss={ui.exported=null}
        AlertDialog(onDismissRequest=dismiss,title={Text("工作区已导出")},text={
            Text("已保留目录结构和隐藏项目。\n\n${shortPath(entry.id)}")
        },dismissButton={TextButton(dismiss){Text("完成")}},confirmButton={
            Primary("查看文件夹"){dismiss();ui.addTab(entry)}
        })
    }
}

@Composable private fun TransferDialog(ui:UiController,p:TransferPicker,grant:()->Unit) {
    val repo=ui.app.repo
    val dir=p.trail.lastOrNull()
    var files by remember(dir){mutableStateOf<List<FileEntry>?>(null)}
    var problem by remember(dir){mutableStateOf<String?>(null)}
    var writable by remember(dir){mutableStateOf(false)}
    LaunchedEffect(dir,ui.hidden,ui.roots) {
        if(dir==null)return@LaunchedEffect
        problem=null
        writable=false
        files=null
        try {
            val (canWrite,rows)=runInterruptible(Dispatchers.IO){
                require(!repo.isWorkspace(dir.id))
                (repo.stat(dir.id)?.canWrite==true) to repo.list(dir.id).filter {
                    (it.isDirectory || !p.exporting) && (ui.hidden || !it.name.startsWith("."))
                }
            }
            writable=canWrite
            files=rows
        } catch(e:Exception){if(e is CancellationException)throw e;problem=e.message ?: "无法读取目录"}
    }
    val dismiss={ui.transfer=null}
    fun back(){if(dir==null)dismiss() else p.trail=p.trail.dropLast(1)}
    fun choose(entry:FileEntry) {
        if(entry.isDirectory)p.trail=p.trail+entry
        else p.selected=if(entry.id in p.selected)p.selected-entry.id else p.selected+entry.id
    }
    Dialog(onDismissRequest=::back,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)){
        BackHandler{back()}
        Column(Modifier.fillMaxSize().background(Palette.Canvas).safeDrawingPadding()){
            Row(Modifier.heightIn(min=56.dp),verticalAlignment=Alignment.CenterVertically){
                GlyphButton(Glyph.Back,"返回",::back)
                Text(if(p.exporting)"选择备份位置" else "选择文件",fontSize=21.sp,fontWeight=FontWeight.Medium)
            }
            if(dir!=null)Breadcrumb(p.trail){id->p.trail=p.trail.take(p.trail.indexOfFirst{it.id==id}+1)}
            if(dir!=null && files==null && problem==null) LinearProgressIndicator(Modifier.fillMaxWidth())
            problem?.let{Text(it,Modifier.padding(16.dp),color=Palette.Red)}
            LazyColumn(Modifier.weight(1f)){
                if(dir==null)item { LocationChoices(ui,grant,p.exporting,::choose) }
                items(files.orEmpty(),key={it.id}){entry->
                    Box(Modifier.testTag("transfer-${entry.id}")){
                        FileRow(entry,repo,entry.id in p.selected,!entry.isDirectory,onClick={choose(entry)},showHidden=ui.hidden)
                    }
                }
            }
            if(p.exporting)Column(Modifier.padding(16.dp)){
                Text("将在此处新建文件夹",fontSize=13.sp,color=Palette.Muted)
                Text(p.backupName,Modifier.padding(vertical=8.dp))
            }
            Row(Modifier.fillMaxWidth().background(Palette.High).padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                TextButton(dismiss){Text("取消")}
                Text(p.stats?.let{fileSize(it.bytes)} ?: "已选 ${p.selected.size} 项",Modifier.weight(1f),fontSize=13.sp)
                if(p.exporting) Primary("导出到此处",enabled=dir!=null && writable){
                    if(dir!=null) {
                        dismiss()
                        ui.submit(TaskKind.COPY,listOf(repo.workspaceId),dir.id,mapOf(repo.workspaceId to p.backupName))
                    }
                } else Primary("导入 (${p.selected.size})",Modifier.testTag("import-confirm"),enabled=p.selected.isNotEmpty()){
                    dismiss()
                    ui.submit(TaskKind.COPY,p.selected.toList(),requireNotNull(p.into))
                }
            }
        }
    }
}
