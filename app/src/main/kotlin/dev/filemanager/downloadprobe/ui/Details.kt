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

import kotlinx.coroutines.ensureActive
import android.media.MediaMetadataRetriever
import android.graphics.pdf.PdfRenderer
import androidx.exifinterface.media.ExifInterface

@Composable internal fun DetailSheet(ui:UiController,entries:List<FileEntry>,dismiss:()->Unit) {
    val context=LocalContext.current
    val repo=ui.app.repo
    val fields by produceState<Map<String,String>?>(null,entries){
        value=withContext(Dispatchers.IO){
            val data=linkedMapOf<String,String>()
            val single=entries.singleOrNull()
            fun stamp(ms:Long)=java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.getDefault()).format(java.util.Date(ms))
            if(single!=null){
                data["名称"]=single.name
                data["类型"]=if(single.isDirectory)"文件夹" else single.mime
                data["完整路径"]=Uri.decode(single.id).removePrefix("file://")
                if(single.modified>0)data["修改时间"]=stamp(single.modified)
                if(single.id.startsWith("file:"))runCatching{
                    val path=java.io.File(Uri.parse(single.id).path!!).toPath()
                    val created=java.nio.file.Files.readAttributes(path,java.nio.file.attribute.BasicFileAttributes::class.java).creationTime().toMillis()
                    if(created>0)data["创建时间"]=stamp(created)
                }
                runCatching{
                    when {
                        single.mime=="application/pdf"->repo.openDescriptor(single.id).use{fd->PdfRenderer(fd).use{data["页数"]=it.pageCount.toString()}}
                        single.mime.startsWith("image/")->repo.openRead(single.id).use{input->
                            val exif=ExifInterface(input)
                            val w=exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH,0)
                            val h=exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH,0)
                            if(w>0 && h>0)data["分辨率"]="$w × $h"
                            exif.getAttribute(ExifInterface.TAG_MODEL)?.let{data["拍摄设备"]=it}
                            exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let{data["拍摄时间"]=it}
                        }
                        single.mime.startsWith("audio/") || single.mime.startsWith("video/")->repo.openDescriptor(single.id).use{fd->
                            val media=MediaMetadataRetriever()
                            try{
                                media.setDataSource(fd.fileDescriptor)
                                listOf("时长（毫秒）" to MediaMetadataRetriever.METADATA_KEY_DURATION,"宽度" to MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH,"高度" to MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT,"帧率" to MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE,"艺术家" to MediaMetadataRetriever.METADATA_KEY_ARTIST,"专辑" to MediaMetadataRetriever.METADATA_KEY_ALBUM).forEach{(k,v)->media.extractMetadata(v)?.let{data[k]=it}}
                            }finally{media.release()}
                        }
                        single.name.endsWith(".apk",true) && single.id.startsWith("file:")->{
                            val path=Uri.parse(single.id).path!!
                            val pm=context.packageManager
                            pm.getPackageArchiveInfo(path,0)?.let{info->
                                data["包名"]=info.packageName
                                info.versionName?.let{data["版本"]=it}
                                info.applicationInfo?.let{it.sourceDir=path;it.publicSourceDir=path;data["应用名称"]=it.loadLabel(pm).toString()}
                            }
                        }
                    }
                }
            }else{
                data["已选"]="${entries.size} 项"
                data["来源目录"]=entries.mapNotNull{it.parentId}.distinct().size.toString()
            }
            var bytes=0L;var folders=0;var files=0;var errors=0
            val seen=hashSetOf<String>()
            val pending=java.util.ArrayDeque(entries)
            while(pending.isNotEmpty()){
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val item=pending.removeFirst()
                if(!seen.add(item.id))continue
                if(item.isDirectory){
                    folders++
                    try{pending.addAll(repo.operationChildren(item.id))}catch(_:Exception){errors++}
                }else{files++;bytes+=item.size}
            }
            if(single==null || single.isDirectory)data["统计"]="$files 个文件 · $folders 个文件夹"
            data["大小"]="${fileSize(bytes)}（$bytes 字节）"
            if(errors>0)data["统计限制"]="$errors 个目录无法读取"
            data
        }
    }
    ModalBottomSheet(onDismissRequest=dismiss,containerColor=Palette.Canvas){
        Column(Modifier.verticalScroll(rememberScrollState()).fillMaxWidth().padding(20.dp)){
            Section("文件详情")
            if(fields==null)Text("正在计算…")
            fields?.forEach{(label,value)->
                fun copy(){context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText(label,value));ui.notice="已复制$label"}
                Row(Modifier.fillMaxWidth().combinedClickable(onClick={copy()},onLongClick={copy()},hapticFeedbackEnabled=false).padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text(label,fontSize=12.sp,color=Palette.Muted)
                        Text(value,fontSize=15.sp)
                    }
                    if(label=="完整路径")GlyphButton(Glyph.Copy,"复制路径",::copy)
                }
            }
        }
    }
}
