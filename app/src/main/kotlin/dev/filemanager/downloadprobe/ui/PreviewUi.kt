@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,androidx.compose.foundation.ExperimentalFoundationApi::class)
package dev.filemanager.downloadprobe.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import android.Manifest
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription

internal fun isText(f:FileEntry)=f.mime.startsWith("text/") || f.name.substringAfterLast('.').lowercase() in listOf("txt","md","json","xml","log","csv")

@Composable internal fun PreviewScreen(ui:UiController,file:FileEntry,restricted:Boolean=false,
    archive:FileEntry?=null,archiveImages:List<FileEntry>?=null,close:()->Unit=ui::back) {
    if(isText(file)){TextReader(ui,file);return}
    val context=LocalContext.current
    val pdf=file.mime=="application/pdf"
    var full by remember{mutableStateOf(false)}
    var error by remember(file.id){mutableStateOf<String?>(null)}
    var detail by remember{mutableStateOf(false)}
    var retry by remember{mutableIntStateOf(0)}
    val images=archiveImages ?: remember(file.id){if(pdf||ui.gallery.none{it.id==file.id}) listOf(file) else ui.gallery}
    val pager=rememberPagerState(initialPage=images.indexOfFirst{it.id==file.id}.coerceAtLeast(0)){images.size}
    val current=images[pager.currentPage]
    var angle by remember(current.id){mutableFloatStateOf(0f)}
    val rotation by animateFloatAsState(angle,Motion.time(Motion.Standard),label="旋转图片")
    if(detail)DetailSheet(ui,listOf(current)){detail=false}
    val list=rememberLazyListState()
    val count by produceState(0,file.id,retry){
        if(pdf)try{value=withContext(Dispatchers.IO){ui.app.repo.openDescriptor(file.id).use{PdfRenderer(it).use{r->r.pageCount}}}}
        catch(e:Exception){error=e.message?:"PDF 不可读取"}
    }
    val window=(context as? android.app.Activity)?.window
    DisposableEffect(full) {
        val bars=android.view.WindowInsets.Type.systemBars()
        if(full)window?.insetsController?.hide(bars)
        onDispose{if(full)window?.insetsController?.show(bars)}
    }
    val anchored = ui.imageOrigins[current.id]?.takeIf{!restricted&&!pdf}
    var closing by remember{mutableStateOf(false)}
    val back by rememberUpdatedState(close)
    val progress=remember(file.id){Animatable(if(anchored==null)1f else 0f)}
    var viewer by remember{mutableStateOf(androidx.compose.ui.geometry.Rect.Zero)}
    LaunchedEffect(closing,viewer.isEmpty){
        if(viewer.isEmpty && !closing)return@LaunchedEffect
        if(closing){
            if(anchored!=null)progress.animateTo(0f,Motion.time(Motion.Medium,Motion.exit))
            back()
        } else if(progress.value!=1f)progress.animateTo(1f,Motion.time(Motion.Slow,Motion.emphasized))
    }
    fun leave(){if(full)full=false else if(!closing)closing=true}
    val gesture=backGesture(enabled=true,animate=!full&&!closing){leave()}
    Column(Modifier.fillMaxSize().then(gesture).background(if(pdf)Palette.Soft else Color(0xff101929))){
        androidx.compose.animation.AnimatedVisibility(!full,enter=slideInVertically(Motion.time()){ -it },exit=slideOutVertically(Motion.time()){ -it }){
        TopBar(current.name,::leave){
            if(!restricted)GlyphButton(Glyph.Open,"用其他应用打开"){ui.share(context,listOf(current),true)}
        }}
        val visiblePage by remember(list){derivedStateOf{list.firstVisibleItemIndex+1}}
        if(!full && pdf)Text("第 ${visiblePage} / $count 页",Modifier.padding(12.dp),color=Palette.Muted)
        val failure=error
        if(failure!=null){
            InfoCard("暂时无法预览",failure,warning=true)
            Primary("重试"){error=null;retry++}
            if(!restricted)Secondary("用其他应用打开"){ui.share(context,listOf(current),true)}
        }else if(pdf){
            LazyColumn(Modifier.weight(1f),state=list,verticalArrangement=Arrangement.spacedBy(8.dp)){
                items(count){page->
                    val bitmap by produceState<Bitmap?>(null,page,file.id,retry){
                        try{value=withContext(Thumbnails.dispatcher){ui.app.repo.openDescriptor(file.id).use { fd->
                            PdfRenderer(fd).use{renderer->renderer.openPage(page).use{p->
                                val factor=minOf(2.5f,1800f/maxOf(p.width,p.height))
                                Bitmap.createBitmap((p.width*factor).toInt().coerceAtLeast(1),(p.height*factor).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888).apply{
                                    eraseColor(android.graphics.Color.WHITE)
                                    p.render(this,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                }
                            }}
                        }}}catch(e:Exception){if(e !is kotlinx.coroutines.CancellationException)error=e.message?:"无法读取此页"}
                    }
                    val pageBitmap=bitmap
                    if(pageBitmap==null)Box(Modifier.fillMaxWidth().aspectRatio(.72f)){LinearProgressIndicator(Modifier.fillMaxWidth())}
                    else Zoom(Modifier.fillMaxWidth().aspectRatio(pageBitmap.width.toFloat()/pageBitmap.height),0f,{full=!full}){
                        Image(pageBitmap.asImageBitmap(),"${file.name} 第 ${page+1} 页",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                    }
                }
            }
        }else{
            HorizontalPager(pager,Modifier.weight(1f).onGloballyPositioned{viewer=it.boundsInWindow()}
                .graphicsLayer {
                    if(anchored!=null && !viewer.isEmpty){
                        val remaining=1f-progress.value
                        val factor=anchored.width/viewer.width
                        scaleX=1f-(1f-factor)*remaining
                        scaleY=scaleX
                        translationX=(anchored.center.x-viewer.center.x)*remaining
                        translationY=(anchored.center.y-viewer.center.y)*remaining
                    }
                },userScrollEnabled=!closing){index->
                val image=images[index]
                val drawable by produceState<android.graphics.drawable.Drawable?>(null,image.id,retry){
                    try{value=kotlinx.coroutines.runInterruptible(Thumbnails.dispatcher){
                        // The pager requests only visible or adjacent images, in the
                        // originating directory's order. Never extract the whole archive.
                        val tmp=archive?.let { extractPreview(ui.app,it,image.id) }
                        try {
                            val uri=Uri.parse(image.id)
                            val src=when {
                                tmp!=null -> ImageDecoder.createSource(tmp)
                                uri.scheme=="file" -> ImageDecoder.createSource(java.io.File(requireNotNull(uri.path)))
                                else -> ImageDecoder.createSource(context.contentResolver,uri)
                            }
                            ImageDecoder.decodeDrawable(src){decoder,info,_->
                                decoder.setTargetSampleSize(((maxOf(info.size.width,info.size.height)+2047)/2048).coerceAtLeast(1))
                            }
                        } finally { tmp?.delete() }
                    }}catch(e:Exception){if(e !is kotlinx.coroutines.CancellationException && index==pager.currentPage)error=e.message?:"无法解码图片"}
                }
                Zoom(Modifier.fillMaxSize(),if(index==pager.currentPage)rotation else 0f,{full=!full}){
                    val d=drawable
                    if(d==null)CircularProgressIndicator() else {
                        DisposableEffect(d){(d as? AnimatedImageDrawable)?.start();onDispose{(d as? AnimatedImageDrawable)?.stop()}}
                        AndroidView(factory={android.widget.ImageView(it)},modifier=Modifier.fillMaxSize().semantics { contentDescription=image.name },update={it.setImageDrawable(d)})
                    }
                }
            }
        }
        androidx.compose.animation.AnimatedVisibility(!full && !pdf,enter=Motion.rise,exit=Motion.fall){
            Row(Modifier.fillMaxWidth().background(Palette.Canvas),horizontalArrangement=Arrangement.SpaceEvenly){
                @Composable fun action(code:String,title:String,run:()->Unit){
                    Column(Modifier.weight(1f).clickable(onClick=run).padding(vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally){
                        Symbol(code,size=24)
                        Text(title,color=Palette.Blue,fontSize=12.sp,lineHeight=18.sp)
                    }
                }
                action("\uE419","旋转"){angle+=90f}
                if(!restricted){
                    if(ui.app.repo.internal(current.id)||ui.app.repo.removable(current.id))
                        action(Glyph.Queue,"暂存"){ui.enqueue(listOf(current))}
                    action(Glyph.Share,"分享"){ui.share(context,listOf(current))}
                    action(Glyph.Info,"详情"){detail=true}
                }
                action("\uE5D0","全屏"){full=true}
            }
        }
    }
}
@Composable private fun Zoom(modifier:Modifier,rotation:Float,tap:()->Unit,content:@Composable ()->Unit){
    var scale by remember{mutableFloatStateOf(1f)}
    var offset by remember{mutableStateOf(Offset.Zero)}
    var bounds by remember{mutableStateOf(androidx.compose.ui.unit.IntSize.Zero)}
    val state=rememberTransformableState{zoom,pan,_->
        scale=(scale*zoom).coerceIn(1f,6f)
        val limitX=bounds.width*(scale-1)/2
        val limitY=bounds.height*(scale-1)/2
        offset=Offset((offset.x+pan.x).coerceIn(-limitX,limitX),(offset.y+pan.y).coerceIn(-limitY,limitY))
    }
    val scope=rememberCoroutineScope()
    val currentTap by rememberUpdatedState(tap)
    Box(modifier.onSizeChanged{bounds=it}.clipToBounds().pointerInput(Unit){
        detectTapGestures(onTap={currentTap()},onDoubleTap={
            scope.launch{state.animateZoomBy(if(scale==1f)2.5f else 1f/scale,Motion.time(Motion.Medium))}
        })
    }
        .transformable(state,canPan={scale>1f}),contentAlignment=Alignment.Center){
        Box(Modifier.graphicsLayer{scaleX=scale;scaleY=scale;translationX=offset.x;translationY=offset.y;rotationZ=rotation},contentAlignment=Alignment.Center){content()}
    }
}
