@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,androidx.compose.foundation.ExperimentalFoundationApi::class)
package dev.filemanager.downloadprobe.ui

import android.Manifest
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.filemanager.downloadprobe.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.pager.*
import kotlinx.coroutines.launch

// Never use an archive member path as a filesystem path. The owner must
// dispose the unique scratch file on failure, cancellation or preview exit.
internal fun extractPreview(app:FmApplication, archive:FileEntry, path:String):java.io.File {
    val cache=java.io.File(app.cacheDir,"preview-work").apply { mkdirs() }
    val suffix=if(FileRepository.mime(path)=="application/pdf")".pdf" else ".img"
    val tmp=java.io.File.createTempFile("member-",suffix,cache)
    try {
        var found=false
        app.repo.visitArchive(archive){member,reader->
            if(!found && !member.directory && member.path==path){
                android.os.ParcelFileDescriptor.open(tmp,android.os.ParcelFileDescriptor.MODE_WRITE_ONLY).use{
                    me.zhanghai.android.libarchive.Archive.readDataIntoFd(reader,it.fd)
                }
                found=true
            }
        }
        require(found){"压缩包内容已改变"}
        return tmp
    } catch (failure:Throwable) {
        tmp.delete()
        throw failure
    }
}

@Composable internal fun ArchiveBrowser(ui:UiController,file:FileEntry){
    var error by remember(file.id){mutableStateOf<String?>(null)}
    var preview by remember(file.id){mutableStateOf<FileEntry?>(null)}
    var pdf by remember(file.id){mutableStateOf<String?>(null)}
    var dir by remember{mutableStateOf("")}
    var selected by remember{mutableStateOf(emptySet<String>())}
    val entries by produceState<List<Member>?>(null,file.id){
        value=withContext(Dispatchers.IO){runCatching{
            buildList {ui.app.repo.visitArchive(file){member,_->add(member)}}
        }.getOrElse {error=it.message?:"无法识别压缩包";emptyList()}}
    }
    val rows=remember(entries,dir){
        entries.orEmpty().filter{it.path.startsWith(dir)&&it.path!=dir}.map{e->
            val name=e.path.removePrefix(dir).substringBefore('/')
            if(e.path==dir+name)e else Member(dir+name,true,0)
        }.distinctBy{it.path}.sortedBy{!it.directory}
    }
    val current=preview
    if(current!=null){
        val images=remember(rows){
            rows.filter { !it.directory && FileRepository.mime(it.path).startsWith("image/") }
                .map { FileEntry(it.path,it.path.substringAfterLast('/'),null,FileRepository.mime(it.path),it.size,0L,false,false) }
        }
        PreviewScreen(ui,current,restricted=true,archive=file,archiveImages=images){ preview=null }
        return
    }
    val document=pdf
    if(document!=null){
        BackHandler{pdf=null}
        var ready by remember(document){mutableStateOf<FileEntry?>(null)}
        LaunchedEffect(document){
            var scratch:java.io.File?=null
            try {
                ready=kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                    val tmp=extractPreview(ui.app,file,document)
                    scratch=tmp
                    requireNotNull(ui.app.repo.stat(Uri.fromFile(tmp).toString())).copy(name=document.substringAfterLast('/'))
                }
                kotlinx.coroutines.awaitCancellation()
            } catch(cancelled:kotlinx.coroutines.CancellationException){
                throw cancelled
            } catch(failure:Exception){
                ui.notice=failure.message?:"预览失败，请先解压"
                pdf=null
            } finally { scratch?.delete() }
        }
        ready?.let { PreviewScreen(ui,it,restricted=true){pdf=null} } ?: LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    fun view(entry:Member) {
        val mime=FileRepository.mime(entry.path)
        when {
            mime=="application/pdf" -> pdf=entry.path
            mime.startsWith("image/") -> preview=FileEntry(entry.path,entry.path.substringAfterLast('/'),null,mime,entry.size,0L,false,false)
            else -> ui.notice="请先解压后打开"
        }
    }
    fun up(){
        if(dir.isEmpty()){ui.back();return}
        ui.navigatingBack=true
        dir=dir.trimEnd('/').substringBeforeLast('/',"").let{if(it.isEmpty())"" else "$it/"}
    }
    BackHandler(dir.isNotEmpty()){up()}
    Column(Modifier.fillMaxSize()){
        TopBar(file.name,::up)
        Section(dir.ifEmpty{"压缩包根目录"},"只读")
        if(entries==null)LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let{InfoCard("无法打开压缩包",it,warning=true)}
        LazyColumn(Modifier.weight(1f).travel(dir,ui.navigatingBack)){
            items(rows,key={it.path}){m->
                val name=m.path.substringAfterLast('/')
                val member=FileEntry(m.path,name,null,FileRepository.mime(name),m.size,0L,m.directory,false)
                val checked=m.path in selected
                fun toggle(){selected=if(checked)selected-m.path else selected+m.path}
                var menu by remember{mutableStateOf(false)}
                fun open(){if(m.directory){ui.navigatingBack=false;dir=m.path+"/"}else view(m)}
                Box {
                    FileRow(member,selected=checked,selecting=selected.isNotEmpty(),
                        detail=if(m.directory)"文件夹" else fileSize(m.size),
                        onClick={if(selected.isEmpty())open() else toggle()},onLongClick=::toggle,onMore={menu=true})
                    Box(Modifier.align(Alignment.CenterEnd)){
                        DropdownMenu(menu,{menu=false}){
                            DropdownMenuItem({Text("选择")},{menu=false;toggle()})
                            if(m.directory||member.mime=="application/pdf"||member.mime.startsWith("image/"))
                                DropdownMenuItem({Text(if(m.directory)"打开文件夹" else "只读预览")},{menu=false;open()})
                        }
                    }
                }
            }
        }
        if(!entries.isNullOrEmpty())Row(Modifier.padding(16.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)){
            val names=selected.associateWith{""}
            Primary(if(selected.isEmpty())"全部解压" else "解压 ${selected.size} 项",Modifier.weight(1f)){ui.submit(TaskKind.UNZIP,listOf(file.id),file.parentId,names)}
            Secondary("解压到…",Modifier.weight(1f)){ui.archiveNames=names;ui.actionFiles=listOf(file);ui.beginTarget(TaskKind.UNZIP)}
        }
    }
}
