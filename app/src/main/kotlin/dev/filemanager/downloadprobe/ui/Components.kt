@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.ui.text.ExperimentalTextApi::class)
package dev.filemanager.downloadprobe.ui

import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import android.graphics.Bitmap
import androidx.compose.animation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.lerp
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.filemanager.downloadprobe.*
import dev.filemanager.downloadprobe.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

internal object Palette {
    var dark by mutableStateOf(false)
    var fraction by mutableFloatStateOf(0f)
    private fun shade(day:Long, night:Long) = lerp(Color(day),Color(night),fraction)
    val Canvas get()=shade(0xffffffff,0xff171d27)
    val Ink get()=shade(0xff18243a,0xffe3eaf6)
    val Blue get()=shade(0xff2457a7,0xffaac9ff)
    val OnBlue get()=shade(0xffffffff,0xff082e63)
    val Muted get()=shade(0xff526178,0xffb2bfd3)
    val Soft get()=shade(0xfff6f8fd,0xff10141c)
    val High get()=shade(0xffedf2fa,0xff222b39)
    val Pale get()=shade(0xffdeeaff,0xff213f6b)
    val OnPale get()=shade(0xff123e7f,0xffd6e6ff)
    val Line get()=shade(0xffd9e2ef,0xff354256)
    val Warning get()=shade(0xfffff0d5,0xff47321d)
    val Amber get()=shade(0xff915315,0xffffc780)
    val Red get()=shade(0xff9b352f,0xffffb4ac)
    val Alert get()=shade(0xffffebe8,0xff502925)
    val Folder get()=shade(0xfff4b446,0xfffbc76d)
    val Document get()=shade(0xff3476d7,0xff79afff)
    val Pdf get()=shade(0xffd44a44,0xfff57c75)
    val Sheet get()=shade(0xff138564,0xff54cca8)
    val Slides get()=shade(0xffdb662d,0xfff99868)
}
internal object Glyph {
    const val Folder="\uE2C7"; const val Search="\uE8B6"; const val More="\uE5D4"; const val Back="\uE5C4"
    const val Close="\uE5CD"; const val Add="\uE145"; const val Grid="\uE8F0"; const val List="\uE896"
    const val Sort="\uE164"; const val Recent="\uE8B5"; const val Zip="\uEB81"; const val Image="\uE3F4"
    const val Import="\uE168"
    const val Copy="\uE14D"; const val Move="\uE675"; const val Edit="\uE3C9"; const val Info="\uE88E"
    const val Open="\uE89E"; const val Trash="\uE872"; const val Share="\uE80D"; const val Queue="\uE156"
    const val Chevron="\uE5CC"; const val Phone="\uE32C"; const val Download="\uE2C4"; const val Check="\uE86C"
    const val View="\uE417"; const val Document="\uE873"; const val Video="\uE04B"; const val Notification="\uE7F4"
    const val Settings="\uE8B8"; const val Task="\uE85D"; const val Restore="\uE8B3"; const val Up="\uE5D8"
    const val NewFolder="\uE2CC"; const val Storage="\uE1DB"
}
@Composable internal fun FmTheme(content:@Composable ()->Unit) {
    // The variable resource defaults to its minimum axis; select real Noto weights explicitly.
    val face=remember { FontFamily(
        Font(R.font.noto_sans_sc,weight=FontWeight.Normal,variationSettings=FontVariation.Settings(FontVariation.weight(400))),
        Font(R.font.noto_sans_sc,weight=FontWeight.Medium,variationSettings=FontVariation.Settings(FontVariation.weight(500))),
        Font(R.font.noto_sans_sc,weight=FontWeight.SemiBold,variationSettings=FontVariation.Settings(FontVariation.weight(600))),
        Font(R.font.noto_sans_sc,weight=FontWeight.Bold,variationSettings=FontVariation.Settings(FontVariation.weight(700)))
    ) }
    val type=Typography().let { t -> t.copy(
        bodyLarge=t.bodyLarge.copy(fontFamily=face),bodyMedium=t.bodyMedium.copy(fontFamily=face),bodySmall=t.bodySmall.copy(fontFamily=face),
        titleLarge=t.titleLarge.copy(fontFamily=face),titleMedium=t.titleMedium.copy(fontFamily=face),titleSmall=t.titleSmall.copy(fontFamily=face),
        labelLarge=t.labelLarge.copy(fontFamily=face),labelMedium=t.labelMedium.copy(fontFamily=face),labelSmall=t.labelSmall.copy(fontFamily=face),
        headlineSmall=t.headlineSmall.copy(fontFamily=face),headlineMedium=t.headlineMedium.copy(fontFamily=face)) }
    val tone by animateFloatAsState(if(Palette.dark)1f else 0f,Motion.time(Motion.Slow),label="主题")
    Palette.fraction=tone
    val base = if(Palette.dark) darkColorScheme() else lightColorScheme()
    MaterialTheme(colorScheme=base.copy(primary=Palette.Blue,onPrimary=Palette.OnBlue,
        secondary=Palette.Blue,secondaryContainer=Palette.Pale,onSecondaryContainer=Palette.OnPale,
        primaryContainer=Palette.Pale,onPrimaryContainer=Palette.OnPale,
        background=Palette.Canvas,surface=Palette.Canvas,surfaceContainer=Palette.High,
        surfaceContainerHigh=Palette.High,surfaceVariant=Palette.Soft,onSurfaceVariant=Palette.Muted,
        onSurface=Palette.Ink,onBackground=Palette.Ink,outline=Palette.Muted,outlineVariant=Palette.Line,
        error=Palette.Red,errorContainer=Palette.Alert),typography=type,content=content)
}
// These Figma text-layer exports include the solid canvas behind the glyph.
// Ordinary source-in tint would paint a rectangle. Map the two red levels
// (ink and canvas) to coverage so antialiased edges follow the theme too.
@Composable internal fun OutlineGlyph(resource:Int,modifier:Modifier,color:Color,label:String?=null) {
    val filter=remember(resource,color){
        val (ink,canvas)=when(resource){
            R.drawable.fm_filter -> 0f to 222f
            R.drawable.fm_type -> 36f to 255f
            R.drawable.fm_import -> 24f to 219f
            else -> error("Missing Figma glyph colors")
        }
        val gain=255f*color.alpha/(canvas-ink)
        ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
            0f,0f,0f,0f,255f*color.red,
            0f,0f,0f,0f,255f*color.green,
            0f,0f,0f,0f,255f*color.blue,
            -gain,0f,0f,0f,gain*canvas
        )))
    }
    Image(painterResource(resource),label,modifier,colorFilter=filter)
}

@Composable internal fun Symbol(code:String, modifier:Modifier=Modifier, color:Color=Palette.Blue, size:Int=22, label:String?=null) {
    // Figma exports the outlined import glyph tightly cropped, without the font cell.
    if(code==Glyph.Import){
        Box(modifier.size(size.dp),contentAlignment=Alignment.Center){
            OutlineGlyph(R.drawable.fm_import,Modifier.size(16.dp),color,label)
        }
        return
    }
    val vector=when(code){
        "\uE838" -> R.drawable.fm_star
        "\uE5CE" -> R.drawable.fm_expand_less
        "\uE5CF" -> R.drawable.fm_expand_more
        "\uE405" -> R.drawable.fm_music
        "\uE859" -> R.drawable.fm_android
        "\uE2C7" -> R.drawable.fm_folder
        "\uE8B6" -> R.drawable.fm_search
        "\uE5D4" -> R.drawable.fm_more
        "\uE5C4" -> R.drawable.fm_back
        "\uE5CD" -> R.drawable.fm_close
        "\uE145" -> R.drawable.fm_add
        "\uE164" -> R.drawable.fm_sort
        "\uE8B5" -> R.drawable.fm_recent
        "\uE3F4" -> R.drawable.fm_image
        "\uE14D" -> R.drawable.fm_copy
        "\uE675" -> R.drawable.fm_move
        "\uE3C9" -> R.drawable.fm_edit
        "\uE88E" -> R.drawable.fm_info
        "\uE872" -> R.drawable.fm_trash
        "\uE80D" -> R.drawable.fm_share
        "\uE156" -> R.drawable.fm_inbox
        "\uE5CC" -> R.drawable.fm_chevron
        "\uE2C4" -> R.drawable.fm_download
        "\uE86C" -> R.drawable.fm_check
        "\uE873" -> R.drawable.fm_document
        "\uE04B" -> R.drawable.fm_video
        "\uE7F4" -> R.drawable.fm_notification
        "\uE8B8" -> R.drawable.fm_settings
        "\uE5D2" -> R.drawable.fm_menu
        "\uE51C" -> R.drawable.fm_theme
        "\uE897" -> R.drawable.fm_lock
        "\uE32A" -> R.drawable.fm_shield
        "\uE324" -> R.drawable.fm_phone
        "\uE419" -> R.drawable.fm_rotate
        "\uE5D0" -> R.drawable.fm_fullscreen
        "\uE8D8" -> R.drawable.fm_tabs
        "\uF090" -> R.drawable.fm_monitor
        "\uE16C" -> R.drawable.fm_clean
        else -> null
    }
    if(vector!=null) {
        Icon(painterResource(vector),label,modifier.size(size.dp),tint=color)
        return
    }
    // Commands absent from the Figma library retain the bundled Material glyph font.
    val fixed=with(LocalDensity.current){size.dp.toSp()}
    Text(code,modifier.then(if(label!=null) Modifier.semantics { contentDescription=label } else Modifier),color=color,
        fontFamily=FontFamily(Font(R.font.material_icons_round)),fontWeight=FontWeight.Normal,fontSize=fixed,lineHeight=fixed,maxLines=1)
}
@Composable internal fun GlyphButton(code:String,label:String,onClick:()->Unit) {
    val source=remember{MutableInteractionSource()}
    IconButton(onClick=onClick,interactionSource=source,modifier=Modifier.size(48.dp).pressScale(source)) {
        Symbol(code,color=Palette.Ink,label=label,size=24)
    }
}
@Composable internal fun TopBar(title:String,back:(()->Unit)?=null,selected:Boolean=false,actions:@Composable RowScope.()->Unit={}) {
    Row(Modifier.fillMaxWidth().heightIn(min=56.dp).background(if(selected) Palette.Pale else Palette.Canvas).padding(horizontal=4.dp),verticalAlignment=Alignment.CenterVertically) {
        if(back!=null) GlyphButton(if(selected) Glyph.Close else Glyph.Back,if(selected) "取消选择" else "返回",back)
        else Box(Modifier.size(48.dp),contentAlignment=Alignment.Center){Symbol(Glyph.Folder)}
        Text(title,Modifier.weight(1f),fontSize=21.sp,fontWeight=FontWeight.Medium,lineHeight=29.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
        actions()
    }
}
@Composable internal fun Section(title:String,detail:String="") {
    Row(Modifier.fillMaxWidth().background(Palette.Soft).padding(horizontal=16.dp,vertical=8.dp),horizontalArrangement=Arrangement.SpaceBetween) {
        Text(title,color=Palette.Blue,fontSize=14.sp,fontWeight=FontWeight.Medium)
        if(detail.isNotBlank()) Text(detail,color=Palette.Muted,fontSize=12.sp)
    }
}
@Composable internal fun InfoCard(title:String,detail:String,modifier:Modifier=Modifier,warning:Boolean=false) {
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if(warning)Palette.Warning else Palette.Soft).padding(14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Symbol(Glyph.Info,color=if(warning)Palette.Amber else Palette.Blue,size=18)
        Column { Text(title,fontSize=14.sp,fontWeight=FontWeight.Bold,color=if(warning)Palette.Amber else Palette.Blue)
            if(detail.isNotBlank()) Text(detail,fontSize=12.sp,color=Palette.Muted,lineHeight=20.sp) }
    }
}
@Composable internal fun EmptyCard(title:String,detail:String,code:String=Glyph.Folder) {
    val tasks=code==Glyph.Task
    Column(Modifier.fillMaxWidth().padding(horizontal=if(tasks)8.dp else 20.dp,vertical=32.dp),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(if(tasks)14.dp else 10.dp)) {
        Box(Modifier.size(72.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Palette.Pale),contentAlignment=Alignment.Center){
            // Figma exports only the ink bounds inside the 36 dp symbol cell.
            if(tasks) Icon(painterResource(R.drawable.fm_tasks_empty),null,Modifier.size(27.dp,30.dp),tint=Palette.Blue)
            else Symbol(code,size=36)
        }
        Text(title,fontSize=18.sp,fontWeight=if(tasks)FontWeight.Medium else FontWeight.Bold)
        if(detail.isNotEmpty())Text(detail,color=Palette.Muted,fontSize=14.sp,lineHeight=if(tasks)20.sp else 22.sp,
            textAlign=if(tasks)TextAlign.Center else TextAlign.Unspecified)
    }
}
@Composable internal fun ActionRow(code:String,title:String,detail:String="",danger:Boolean=false,enabled:Boolean=true,onClick:()->Unit) {
    val source=remember{MutableInteractionSource()}
    Row(Modifier.fillMaxWidth().heightIn(min=if(detail.isEmpty())52.dp else 64.dp).clip(RoundedCornerShape(14.dp)).background(Palette.Canvas)
        .pressScale(source).clickable(interactionSource=source,indication=LocalIndication.current,enabled=enabled,onClick=onClick).padding(horizontal=16.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)) {
        Symbol(code,color=if(danger)Palette.Red else if(enabled)Palette.Blue else Palette.Muted,size=24)
        Column(Modifier.weight(1f)) {Text(title,color=if(danger)Palette.Red else if(enabled)Palette.Ink else Palette.Muted,fontSize=15.sp,fontWeight=FontWeight.Medium)
            if(detail.isNotBlank()) Text(detail,color=Palette.Muted,fontSize=13.sp,lineHeight=19.sp) }
        Symbol(Glyph.Chevron,color=Palette.Muted,size=18)
    }
}
@Composable internal fun Choice(label:String,selected:Boolean=false,code:String?=null,onClick:()->Unit) {
    val bg by animateColorAsState(if(selected)Palette.Pale else Palette.Canvas,Motion.time(),label="选项")
    Row(Modifier.heightIn(min=36.dp).clip(RoundedCornerShape(10.dp)).background(bg)
        .border(1.dp,if(selected)Palette.Pale else Palette.Line,RoundedCornerShape(10.dp)).clickable(onClick=onClick).padding(horizontal=12.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        if(code!=null) Symbol(code,color=if(selected)Palette.Blue else Palette.Muted,size=16)
        Text(label,color=if(selected)Palette.Blue else Palette.Ink,fontSize=12.sp,fontWeight=FontWeight.Medium)
    }
}
@Composable internal fun Primary(label:String,modifier:Modifier=Modifier,enabled:Boolean=true,code:String?=null,onClick:()->Unit) {
    val source=remember{MutableInteractionSource()}
    Button(onClick=onClick,interactionSource=source,modifier=modifier.pressScale(source).heightIn(min=48.dp),enabled=enabled,shape=RoundedCornerShape(26.dp),contentPadding=PaddingValues(horizontal=16.dp,vertical=10.dp)) {
        if(code!=null) {Symbol(code,color=Palette.OnBlue,size=20);Spacer(Modifier.width(8.dp))};Text(label,fontSize=14.sp,fontWeight=FontWeight.Bold)
    }
}
@Composable internal fun Secondary(label:String,modifier:Modifier=Modifier,onClick:()->Unit) {
    val source=remember{MutableInteractionSource()}
    FilledTonalButton(onClick=onClick,interactionSource=source,modifier=modifier.pressScale(source).heightIn(min=48.dp),shape=RoundedCornerShape(26.dp),contentPadding=PaddingValues(horizontal=16.dp,vertical=10.dp)) {Text(label,fontSize=14.sp,fontWeight=FontWeight.Bold)}
}
@Composable internal fun BottomActions(cancel:String="取消",confirm:String,enabled:Boolean=true,onCancel:()->Unit,onConfirm:()->Unit) {
    Row(Modifier.fillMaxWidth().background(Palette.Canvas).padding(horizontal=16.dp,vertical=10.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Secondary(cancel,Modifier.weight(1f),onCancel);Primary(confirm,Modifier.weight(2f),enabled,onClick=onConfirm)
    }
}
@Composable internal fun ActionDialog(dismiss:()->Unit,content:@Composable ColumnScope.()->Unit){
    val visible=remember{androidx.compose.animation.core.MutableTransitionState(false).apply{targetState=true}}
    androidx.compose.ui.window.Dialog(onDismissRequest=dismiss){
        AnimatedVisibility(visible,enter=scaleIn(Motion.time(),initialScale=.95f)+fadeIn(Motion.time())){
            Surface(shape=RoundedCornerShape(24.dp),color=Palette.Soft){
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement=Arrangement.spacedBy(16.dp),content=content)
            }
        }
    }
}

@Composable internal fun FormField(label:String,value:String,onChange:(String)->Unit,hint:String="") {
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Text(label,fontSize=12.sp,color=Palette.Muted,fontWeight=FontWeight.Medium)
        OutlinedTextField(value,onChange,modifier=Modifier.fillMaxWidth(),singleLine=true,shape=RoundedCornerShape(12.dp),textStyle=TextStyle(fontSize=15.sp,color=Palette.Ink,fontFamily=MaterialTheme.typography.bodyLarge.fontFamily),
            colors=OutlinedTextFieldDefaults.colors(unfocusedContainerColor=Palette.Canvas,focusedContainerColor=Palette.Canvas,unfocusedBorderColor=Palette.Line))
        if(hint.isNotBlank())Text(hint,fontSize=12.sp,color=Palette.Muted,lineHeight=20.sp)
    }
}
@Composable internal fun FileBadge(file:FileEntry,repo:FileRepository?=null,large:Boolean=false) {
    val context=androidx.compose.ui.platform.LocalContext.current
    // SharedTransitionLayout observes snapshots during measure. Returning from
    // an IO suspension through the Compose test interceptor can dispatch those
    // observers on the worker. Publish only from an explicit main dispatcher.
    val image = if(repo!=null && Thumbnails.supports(file)) {
        val bitmap by produceState<Bitmap?>(null,file.id,file.modified,file.size){
            launch(Thumbnails.dispatcher){
                val result=runCatching{Thumbnails.load(context,repo,file)}.getOrNull()
                withContext(Dispatchers.Main.immediate){value=result}
            }
        }
        bitmap
    } else null
    val ext=file.name.substringAfterLast('.',"").uppercase()
    val (label,color)=when(ext){
        "DOC","DOCX"->"W" to Palette.Document
        "XLS","XLSX"->"X" to Palette.Sheet
        "PPT","PPTX"->"P" to Palette.Slides
        "PDF"->"PDF" to Palette.Pdf
        "RAR","7Z","ZIP"->ext to Palette.Amber
        else->ext.take(3) to Palette.Muted
    }
    val factor=if(large)1.78f else 1f
    Box(Modifier.size(if(large)64.dp else 36.dp),contentAlignment=Alignment.Center) {
        val decoded=image
        when {
            decoded!=null->{Image(decoded.asImageBitmap(),file.name,Modifier.fillMaxSize().clip(RoundedCornerShape(5.dp)),
                contentScale=if(file.mime=="application/pdf" || ext=="APK")ContentScale.Fit else ContentScale.Crop)
                if(ext=="PDF")Text("PDF",Modifier.align(Alignment.BottomStart).background(Color(0xffd44a44),RoundedCornerShape(2.dp)).padding(horizontal=2.dp),fontSize=8.sp,lineHeight=12.sp,color=Color.White)
            }
            file.isDirectory->Symbol(Glyph.Folder,color=Palette.Folder,size=if(large)64 else 36)
            file.mime.startsWith("image/")->Symbol(Glyph.Image,size=26)
            file.mime.startsWith("video/")->Symbol(Glyph.Video,size=26)
            label.isBlank()->Symbol(Glyph.Document)
            else->Box(Modifier.size(26.dp*factor,34.dp*factor).background(color,RoundedCornerShape(4.dp)),contentAlignment=Alignment.Center){
                Box(Modifier.align(Alignment.TopEnd).size(10.dp*factor,9.dp*factor).background(Color.White.copy(alpha=.35f),RoundedCornerShape(2.dp)))
                Text(label,Modifier.padding(top=6.dp),fontSize=with(LocalDensity.current){((if(label.length==1)16.dp else 10.dp)*factor).toSp()},maxLines=1,fontWeight=FontWeight.Medium,color=Color.White)
            }
        }
    }
}
@Composable internal fun FileRow(file:FileEntry,repo:FileRepository?=null,selected:Boolean=false,selecting:Boolean=false,highlight:Boolean=false,detail:String?=null,onClick:()->Unit,onLongClick:()->Unit={},onMore:(()->Unit)?=null,icon:Modifier=Modifier,name:Modifier=Modifier,showHidden:Boolean=false,trailing:(@Composable ()->Unit)?=null) {
    val bg by androidx.compose.animation.animateColorAsState(if(selected||highlight)Palette.Pale else Palette.Canvas,Motion.time(),label="定位")
    val count = if(file.isDirectory && repo!=null) {
        val number by produceState<Int?>(null,file.id,file.modified,showHidden) {
            launch(Dispatchers.IO) {
                val result=runCatching {repo.list(file.id).count{showHidden||!it.name.startsWith(".")}}.getOrNull()
                withContext(Dispatchers.Main.immediate){ value=result }
            }
        }
        number
    } else null
    Row(Modifier.fillMaxWidth().heightIn(min=64.dp).background(bg).then(if(highlight) Modifier.semantics {contentDescription="已定位"} else Modifier)
        .combinedClickable(onClick=onClick,onLongClick=onLongClick,hapticFeedbackEnabled=false).padding(start=16.dp,end=0.dp,top=6.dp,bottom=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)) {
        Box(icon){FileBadge(file,repo)}
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Text(file.name,name,fontSize=15.sp,fontWeight=FontWeight.Medium,lineHeight=22.sp,maxLines=1,overflow=TextOverflow.MiddleEllipsis)
            Text(detail ?: if(file.isDirectory) count?.let{"$it 项"} ?: "…" else "${fileSize(file.size)}   ·   ${date(file.modified)}",fontSize=13.sp,color=Palette.Muted,lineHeight=19.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        if(selecting)Checkbox(selected,onCheckedChange={onClick()},colors=CheckboxDefaults.colors(checkedColor=Palette.Blue))
        else if(trailing!=null)trailing()
        else if(onMore!=null)GlyphButton(Glyph.More,"${file.name}的操作",onMore)
        else if(file.isDirectory)Symbol(Glyph.Chevron,Modifier.padding(end=12.dp),Palette.Muted,18)
    }
}



@Composable internal fun FileGridItem(file:FileEntry,repo:FileRepository,modifier:Modifier=Modifier,selected:Boolean=false,onClick:()->Unit,onLongClick:()->Unit,icon:Modifier=Modifier,name:Modifier=Modifier) {
    val bg by animateColorAsState(if(selected)Palette.Pale else Palette.Canvas,Motion.time(),label="网格选择")
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(bg)
        .combinedClickable(onClick=onClick,onLongClick=onLongClick,hapticFeedbackEnabled=false)
        .padding(horizontal=6.dp,vertical=16.dp),horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Box(icon){FileBadge(file,repo,large=true)}
        GridName(file.name,name)
    }
}

/** Compose middle ellipsis is single-line only. Measure the actual two-line grid slot. */
@Composable private fun GridName(name:String,modifier:Modifier){
    val measurer=rememberTextMeasurer()
    val style=MaterialTheme.typography.labelLarge.copy(fontSize=13.sp,lineHeight=19.sp,
        fontWeight=FontWeight.Medium,textAlign=TextAlign.Center)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width=constraints.maxWidth
        val shown=remember(name,width,style,measurer){
            fun fits(value:String)=!measurer.measure(value,style,maxLines=2,constraints=Constraints(maxWidth=width)).hasVisualOverflow
            if(fits(name))name else {
                val points=name.codePointCount(0,name.length)
                var low=1
                var high=points-1
                var best="…"
                val extension=name.substringAfterLast('.',"").length+1
                while(low<=high){
                    val keep=(low+high)/2
                    val tail=maxOf(keep/2,extension).coerceAtMost(keep-1)
                    val candidate=name.substring(0,name.offsetByCodePoints(0,keep-tail))+"…"+
                        name.substring(name.offsetByCodePoints(name.length,-tail))
                    if(fits(candidate)){best=candidate;low=keep+1}else high=keep-1
                }
                best
            }
        }
        Text(shown,Modifier.fillMaxWidth().clearAndSetSemantics{text=AnnotatedString(name)},
            style=style,minLines=2,maxLines=2)
    }
}

@Composable internal fun SearchField(value:String,onChange:(String)->Unit,back:(()->Unit)?=null) {
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp).background(Palette.High,RoundedCornerShape(26.dp)),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        if(back!=null)GlyphButton(Glyph.Back,"返回",back) else Spacer(Modifier.width(8.dp))
        val focus=androidx.compose.ui.platform.LocalFocusManager.current
        androidx.compose.foundation.text.BasicTextField(value,onChange,Modifier.weight(1f).padding(vertical=10.dp),singleLine=true,keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(imeAction=androidx.compose.ui.text.input.ImeAction.Search),keyboardActions=androidx.compose.foundation.text.KeyboardActions(onSearch={focus.clearFocus()}),textStyle=TextStyle(fontSize=15.sp,color=Palette.Ink,fontFamily=MaterialTheme.typography.bodyLarge.fontFamily),decorationBox={inner->if(value.isEmpty())Text("搜索文件或文件夹",color=Palette.Muted,fontSize=15.sp);inner()})
        if(value.isEmpty())Box(Modifier.size(48.dp),contentAlignment=Alignment.Center){Symbol(Glyph.Search,color=Palette.Muted)}
        else GlyphButton(Glyph.Close,"清除搜索"){onChange("")}
    }
}
