@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,androidx.compose.foundation.ExperimentalFoundationApi::class)
package dev.filemanager.downloadprobe.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.runtime.saveable.rememberSaveable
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

@Composable internal fun BatchScreen(ui:UiController,files:List<FileEntry>){
    val zip=ui.screen==Screen.ZIP
    var stem by rememberSaveable{mutableStateOf(if(zip)"压缩文件_"+java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")) else "")}
    var prefix by rememberSaveable{mutableStateOf("")}
    var suffix by rememberSaveable{mutableStateOf("")}
    var find by rememberSaveable{mutableStateOf("")}
    var replacement by rememberSaveable{mutableStateOf("")}
    var start by rememberSaveable{mutableStateOf("1")}
    var step by rememberSaveable{mutableStateOf("1")}
    var digits by rememberSaveable{mutableStateOf("2")}
    var separator by rememberSaveable{mutableStateOf("_")}
    var numbering by rememberSaveable{mutableIntStateOf(0)}
    var destination by remember{mutableStateOf<String?>(null)}
    var choose by remember{mutableStateOf(false)}
    var preview by remember{mutableStateOf(emptyMap<String,String>())}
    LaunchedEffect(Unit){
        destination=if(files.map{it.parentId}.distinct().size==1)files.firstOrNull()?.parentId
            else Uri.fromFile(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)).toString()
    }
    val numberingValid=numbering==0 || (start.toIntOrNull()!=null && step.toIntOrNull()!=null && (digits.toIntOrNull()?:0) in 1..12)
    LaunchedEffect(stem,prefix,suffix,find,replacement,start,step,digits,separator,numbering,destination){
        val names=mutableMapOf<String,MutableSet<String>>()
        preview=emptyMap()
        if(!numberingValid)return@LaunchedEffect
        preview=withContext(Dispatchers.IO){
            (if(zip)files.take(1) else files).mapIndexedNotNull{i,f->
                val parent=(if(zip)destination else f.parentId)?:return@mapIndexedNotNull null
                val reserved=names.getOrPut(parent){runCatching{ui.app.repo.list(parent).map{it.name}.toMutableSet()}.getOrDefault(mutableSetOf())}
                val ext=if(zip)".zip" else if(f.isDirectory || '.' !in f.name)"" else "."+f.name.substringAfterLast('.')
                val base=stem.ifEmpty{f.name.removeSuffix(ext)}
                val value=prefix+(if(find.isEmpty())base else base.replace(find,replacement))+suffix
                val seq=((start.toLongOrNull()?:1L)+i*(step.toLongOrNull()?:1L)).toString().padStart((digits.toIntOrNull()?:2).coerceIn(1,12),'0')
                val numbered=when(numbering){1->seq+separator+value;2->value+separator+seq;else->value}
                var candidate=numbered+ext
                var k=1
                while(!reserved.add(candidate)){candidate="$numbered (${k++})$ext"}
                (if(zip)"archive" else f.id) to candidate
            }.toMap()
        }
    }
    Column(Modifier.fillMaxSize().padding(16.dp)){
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).animateContentSize(Motion.time()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            FormField(if(zip)"名称（.zip）" else "统一主名（留空保留）",stem,{stem=it})
            if(zip)ActionRow(Glyph.Folder,"压缩到",shortPath(destination)){choose=true}
            else{
                FormField("前缀",prefix,{prefix=it});FormField("后缀",suffix,{suffix=it})
                FormField("查找",find,{find=it});FormField("替换为",replacement,{replacement=it})
                Row{listOf("不编号","编号在前","编号在后").forEachIndexed{i,s->Choice(s,numbering==i){numbering=i}}}
                if(numbering!=0){
                    FormField("起始",start,{start=it});FormField("步长",step,{step=it})
                    FormField("位数",digits,{digits=it});FormField("分隔符",separator,{separator=it})
                }
            }
            if(!numberingValid)Text("起始和步长需为整数，位数为 1 至 12",color=Palette.Red)
            Section("实时预览",if(zip)"ZIP" else "按显示顺序")
            preview.values.forEachIndexed{i,value->
                Column(Modifier.fillMaxWidth().padding(vertical=4.dp)){
                    Text(value,fontSize=15.sp,fontWeight=FontWeight.Medium)
                    if(!zip)Text(files[i].name,color=Palette.Muted,fontSize=13.sp)
                }
            }
        }
        BottomActions(confirm=if(zip)"开始压缩" else "确认重命名",enabled=numberingValid && preview.size==(if(zip)1 else files.size) && preview.isNotEmpty() && (!zip || stem.isNotBlank()),onCancel=ui::back,onConfirm={
            ui.submit(if(zip)TaskKind.ZIP else TaskKind.RENAME_BATCH,files.map{it.id},if(zip)destination else null,preview)
        })
    }
    if(choose)DirectoryPicker(ui,"压缩到",true,{choose=false},{choose=false;ui.go(Screen.STORAGE)}){destination=it;choose=false}
}
