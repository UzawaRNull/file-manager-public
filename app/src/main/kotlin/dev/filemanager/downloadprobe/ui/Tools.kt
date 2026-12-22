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

@Composable internal fun TextReader(ui:UiController,file:FileEntry){
    var encoding by remember{mutableStateOf("自动")}
    var size by remember{mutableIntStateOf(16)}
    var query by remember{mutableStateOf("")}
    var wrap by remember{mutableStateOf(true)}
    val body by produceState("",encoding,file.id){
        value=withContext(Dispatchers.IO){runCatching{
            val bytes=ui.app.repo.openRead(file.id).use{input->
                val out=java.io.ByteArrayOutputStream()
                val buffer=ByteArray(8192)
                while(out.size()<=4*1024*1024){val n=input.read(buffer);if(n<0)break;out.write(buffer,0,n)}
                out.toByteArray()
            }
            val charset=if(encoding!="自动")charset(encoding) else when{
                bytes.take(2)==listOf((-1).toByte(),(-2).toByte()) || bytes.take(2)==listOf((-2).toByte(),(-1).toByte())->Charsets.UTF_16
                String(bytes,Charsets.UTF_8).contains('\uFFFD')->charset("GB18030")
                else->Charsets.UTF_8
            }
            String(bytes,charset)+if(bytes.size>4*1024*1024)"\n仅预览前 4 MB" else ""
        }.getOrElse{"无法预览：${it.message}"}}
    }
    Column {
        TopBar(file.name,ui::back){val context=LocalContext.current;GlyphButton(Glyph.Open,"用其他应用打开"){ui.share(context,listOf(file),true)}}
        SearchField(query,{query=it})
        Row(Modifier.horizontalScroll(rememberScrollState())){
            TextButton({size=(size-2).coerceAtLeast(10)}){Text("A−")}
            TextButton({size=(size+2).coerceAtMost(40)}){Text("A＋")}
            Choice("换行",wrap){wrap=!wrap}
            listOf("自动","UTF-8","GB18030","UTF-16","ISO-8859-1").forEach{v->Choice(v,encoding==v){encoding=v}}
        }
        androidx.compose.foundation.text.selection.SelectionContainer {
            LazyColumn(if(wrap)Modifier.fillMaxWidth() else Modifier.horizontalScroll(rememberScrollState())){
                items(body.lineSequence().filter{query.isBlank()||it.contains(query,true)}.toList()){Text(it,fontSize=size.sp,lineHeight=(size+8).sp)}
            }
        }
    }
}

internal fun cacheLimit(space:Long):Long {
    val gb=1024L*1024*1024
    return when{space<5*gb->100L;space<20*gb->200L;space<50*gb->300L;else->500L}*1024*1024
}
@Composable internal fun CachePanel(ui:UiController){
    val dirs=listOf("缩略图","预览","其他").associateWith{java.io.File(ui.app.cacheDir,it)}
    var sizes by remember{mutableStateOf(emptyMap<String,Long>())}
    var update by remember{mutableIntStateOf(0)}
    LaunchedEffect(update){sizes=withContext(Dispatchers.IO){dirs.mapValues{(_,dir)->dir.walkTopDown().filter{it.isFile}.sumOf{it.length()}}}}
    fun clear(keys:Set<String>){ui.runIo{keys.forEach{k->dirs.getValue(k).listFiles()?.filter{it.isFile}?.forEach{it.delete()}};update++}}
    Section("缓存总计",fileSize(sizes.values.sum()))
    sizes.forEach{(label,size)->ActionRow(Glyph.Trash,label,fileSize(size)){clear(setOf(label))}}
    Primary("全部清理"){clear(dirs.keys)}
}
