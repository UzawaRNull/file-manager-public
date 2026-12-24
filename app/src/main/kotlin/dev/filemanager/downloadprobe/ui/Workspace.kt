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

internal data class ImportPrompt(val destination:String, val files:List<FileEntry>, val batch:WorkspaceImport?=null)

// Keep the initial identity while the user navigates. A staging entry can expire or
// be replaced even when a file with the same name remains readable.
internal data class WorkspaceImport(
    val files:List<FileEntry>, val staged:Boolean, val versions:List<String>, val root:FileEntry
) {
    fun verify(app:FmApplication, destination:String) {
        val repo=app.repo
        require(repo.isWorkspace(destination) && repo.stat(destination)?.let{it.isDirectory && it.canWrite}==true){
            "工作区目标目录不可写"
        }
        require(versions==readVersions(app,files,staged)){"原文件已改变，请重新选择"}
    }

    companion object {
        fun prepare(app:FmApplication,files:List<FileEntry>,staged:Boolean)=
            WorkspaceImport(files,staged,readVersions(app,files,staged),app.repo.workspaceRoot())

        private fun readVersions(app:FmApplication,files:List<FileEntry>,staged:Boolean):List<String> {
            val valid=if(staged)app.catalog.queue().filter{it.available}.map{it.id}.toSet() else null
            require(files.isNotEmpty())
            return files.map { file ->
                require(!file.isDirectory && !app.repo.isWorkspace(file.id) && (valid==null || file.id in valid)){
                    "文件已失效或无法导入"
                }
                val now=app.repo.stat(file.id)
                require(now!=null && !now.isDirectory && now.name==file.name &&
                    now.size==file.size && now.modified==file.modified){"原文件已改变，请重新选择"}
                // Local observedVersion opens a read descriptor. SAF metadata alone cannot prove access.
                if(file.id.startsWith("content:"))app.repo.openRead(file.id).use{it.read()}
                app.catalog.observedVersion(now)
            }
        }
    }
}

@Composable internal fun ImportAction(ui:UiController,files:List<FileEntry>,content:@Composable (Boolean,()->Unit)->Unit) {
    val staged=ui.screen==Screen.QUEUE
    val complete=!ui.selecting || ui.selected.size==files.size
    val eligible=remember(files){files.map{!it.isDirectory && !ui.app.repo.isWorkspace(it.id)}}
    if(eligible.none{it})return
    val batch=key(files,staged,complete){
        produceState<WorkspaceImport?>(null){
            if(complete && eligible.all{it}) {
                value=try {
                    runInterruptible(Dispatchers.IO){WorkspaceImport.prepare(ui.app,files,staged)}
                }catch(e:CancellationException){throw e}
                catch(_:Exception){null}
            }
        }.value
    }
    content(batch!=null){if(batch!=null)ui.requestWorkspaceImport(batch)}
}

internal class TransferPicker(val into:String?=null,val stats:WorkspaceStats?=null,val batch:WorkspaceImport?=null) {
    val exporting get()=stats!=null
    val backupName="工作区备份_"+SimpleDateFormat("yyyyMMdd_HHmmss",Locale.ROOT).format(Date())
    var trail by mutableStateOf(listOfNotNull(batch?.root))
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
        AlertDialog(onDismissRequest=dismiss,
            containerColor=if(prompt.batch!=null)Palette.Canvas else AlertDialogDefaults.containerColor,
            title={Text("导入到工作区")},text={
            Text("这里保存的是独立副本，编辑不会改变原文件。卸载应用会删除工作区文件，请提前全部导出。")
        },dismissButton={TextButton(dismiss){Text("取消")}},confirmButton={
            Primary(when { prompt.batch!=null -> "选择位置"; prompt.files.isEmpty() -> "选择文件"; else -> "继续粘贴" },
                if(prompt.batch!=null)Modifier.widthIn(min=142.dp) else Modifier){
                ui.prefs.edit().putBoolean("workspace_notice_seen",true).apply()
                ui.continueImport(prompt)
            }
        })
    }
    ui.importedLocation?.let { location ->
        val done={ui.importedLocation=null}
        Dialog(onDismissRequest=done,properties=DialogProperties(usePlatformDefaultWidth=false)){
            Surface(Modifier.padding(horizontal=20.dp).widthIn(max=320.dp),
                shape=androidx.compose.foundation.shape.RoundedCornerShape(24.dp),color=Palette.Canvas){
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement=Arrangement.spacedBy(18.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    Symbol(Glyph.Check,size=36)
                    Text("导入完成",fontSize=20.sp,fontWeight=FontWeight.Medium)
                    Text(location,fontSize=14.sp)
                    Primary("完成",Modifier.widthIn(min=142.dp),onClick=done)
                }
            }
        }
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
                require(repo.isWorkspace(dir.id)==(p.batch!=null)){"无法访问此位置"}
                (repo.stat(dir.id)?.canWrite==true) to repo.list(dir.id).filter {
                    (it.isDirectory || (!p.exporting && p.batch==null)) &&
                        (p.batch==null || repo.isWorkspace(it.id)) && (ui.hidden || !it.name.startsWith("."))
                }
            }
            writable=canWrite
            files=rows
        } catch(e:Exception){if(e is CancellationException)throw e;problem=e.message ?: "无法读取目录"}
    }
    val dismiss={ui.transfer=null}
    fun back(){if(dir==null || (p.batch!=null && p.trail.size==1))dismiss() else p.trail=p.trail.dropLast(1)}
    fun choose(entry:FileEntry) {
        if(entry.isDirectory)p.trail=p.trail+entry
        else p.selected=if(entry.id in p.selected)p.selected-entry.id else p.selected+entry.id
    }
    Dialog(onDismissRequest=::back,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)){
        BackHandler{back()}
        Column(Modifier.fillMaxSize().background(Palette.Canvas).safeDrawingPadding()){
            Row(Modifier.heightIn(min=56.dp),verticalAlignment=Alignment.CenterVertically){
                GlyphButton(Glyph.Back,"返回",::back)
                Text(when {p.batch!=null -> "选择导入位置"; p.exporting -> "选择备份位置"; else -> "选择文件"},fontSize=21.sp,fontWeight=FontWeight.Medium)
            }
            if(dir!=null)Breadcrumb(p.trail){id->
                val index=p.trail.indexOfFirst{it.id==id}
                if(index>=0)p.trail=p.trail.take(index+1)
            }
            if(dir!=null && files==null && problem==null) LinearProgressIndicator(Modifier.fillMaxWidth())
            problem?.let{Text(it,Modifier.padding(16.dp),color=Palette.Red)}
            LazyColumn(Modifier.weight(1f)){
                if(dir==null && p.batch==null)item { LocationChoices(ui,grant,p.exporting,::choose) }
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
                Text(p.stats?.let{fileSize(it.bytes)} ?: "已选 ${p.batch?.files?.size ?: p.selected.size} 项",Modifier.weight(1f),fontSize=13.sp)
                if(p.batch!=null) Primary("导入到此处",Modifier.widthIn(min=140.dp),enabled=dir!=null && writable){
                    if(dir!=null){
                        dismiss()
                        ui.submit(TaskKind.COPY,p.batch.files.map{it.id},dir.id,workspaceImport=p.batch)
                    }
                } else if(p.exporting) Primary("导出到此处",enabled=dir!=null && writable){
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
