@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,androidx.compose.foundation.ExperimentalFoundationApi::class)
package dev.filemanager.downloadprobe.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.shape.CircleShape
import dev.filemanager.downloadprobe.R
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import android.Manifest
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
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
import androidx.compose.ui.platform.testTag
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

// The MCP export paints opaque white around the transparent illustration group.
// Use its child bounds for clipping, so the theme circle shows through on both themes.
private fun Modifier.artworkMask(page:Int)=drawWithCache {
    val path=Path()
    val sx=size.width/264f
    val sy=size.height/216f
    fun panel(x:Int,y:Int,w:Int,h:Int,r:Int){
        path.addRoundRect(RoundRect(x*sx,y*sy,(x+w)*sx,(y+h)*sy,CornerRadius(r*sx,r*sy)))
    }
    panel(200,6,56,56,28)
    when(page){
        0->panel(20,28,216,178,20)
        1->{panel(12,52,112,138,12);panel(128,26,112,138,12);panel(112,118,30,4,2)}
        2->panel(12,42,232,140,20)
        3->{panel(52,36,152,152,76);panel(166,138,56,48,0)}
        4->{panel(28,94,200,94,20);panel(46,33,41,54,6);panel(102,32,56,56,8);panel(174,33,41,54,6)}
    }
    onDrawWithContent{clipPath(path){this@onDrawWithContent.drawContent()}}
}

internal fun setupAction(storage:Boolean, notifications:Boolean, tree:Boolean) =
    if(storage || notifications || tree) "开始使用" else "暂不授权，开始使用"

@Composable internal fun Welcome(ui:UiController,all:()->Unit,tree:()->Unit,notify:()->Unit) {
    var grants by rememberSaveable {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val pager=rememberPagerState {5}
    val artwork=listOf(R.drawable.intro_0,R.drawable.intro_1,R.drawable.intro_2,R.drawable.intro_3,R.drawable.intro_4)
    val titles=listOf("最近文件，按来源找","两个目录，来回切换","下载完成，一点就到","选择适合你的监测方式","暂存一次，随处取用")
    val texts=listOf("刚下载的文档、照片和录音都在这里。按时间和来源分组，展开就能看全。","打开多个标签页，在不同文件夹间复制和移动，保留原来的位置。","点通知进入文件目录，也可以直接暂存或分享。","实时监测会显示状态通知，可在系统通知渠道中隐藏。轻量监测可能延迟或遗漏。","从悬浮入口、通知或系统文件选择器访问暂存区。暂存只保存引用。")
    Column(Modifier.fillMaxSize().padding(horizontal=if(grants)0.dp else 24.dp,vertical=12.dp),horizontalAlignment=Alignment.CenterHorizontally){
        if(!grants){
            val lastPage=pager.currentPage==pager.pageCount-1
            Box(Modifier.fillMaxWidth().height(48.dp),contentAlignment=Alignment.CenterEnd){
                if(!lastPage)TextButton({grants=true}){Text("跳过")}
            }
            HorizontalPager(pager,Modifier.weight(1f)){i->
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),horizontalAlignment=Alignment.CenterHorizontally){
                    Box(Modifier.size(264.dp,256.dp).offset(x=4.dp)){
                        Spacer(Modifier.size(256.dp).background(Palette.Pale,CircleShape))
                        Image(painterResource(artwork[i]),null,Modifier.padding(top=16.dp).size(264.dp,216.dp).artworkMask(i))
                    }
                    Spacer(Modifier.height(56.dp))
                    Text(titles[i],textAlign=androidx.compose.ui.text.style.TextAlign.Center,fontSize=24.sp,fontWeight=FontWeight.Bold)
                    Text(texts[i],Modifier.padding(16.dp),textAlign=androidx.compose.ui.text.style.TextAlign.Center,color=Palette.Muted,lineHeight=26.sp)
                }
            }
            Row(Modifier.padding(bottom=32.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)){repeat(5){i->val width by animateDpAsState(if(i==pager.currentPage)16.dp else 7.dp,Motion.time(),label="引导页码");Spacer(Modifier.size(width,7.dp).background(if(i==pager.currentPage)Palette.Blue else Palette.Line,RoundedCornerShape(4.dp)))}}
            Primary(if(lastPage)"开始设置" else "下一步",Modifier.fillMaxWidth().padding(bottom=4.dp)){
                val next=pager.currentPage+1
                if(next==pager.pageCount)grants=true else if(!pager.isScrollInProgress)scope.launch{pager.animateScrollToPage(next,animationSpec=Motion.time(Motion.Standard))}
            }
        }else{
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())){
                Text("权限设置",Modifier.padding(horizontal=20.dp,vertical=20.dp),fontSize=26.sp,fontWeight=FontWeight.Bold)
                Text("按需授权，稍后也可以在设置中调整。",Modifier.padding(horizontal=20.dp),color=Palette.Muted)
                Spacer(Modifier.height(32.dp))
                PermissionRows(ui,all,tree,notify)
            }
            val label=setupAction(ui.allFilesGranted, ui.notificationsGranted, ui.roots.any { it.id.startsWith("content:") })
            Primary(label,Modifier.padding(start=20.dp,end=20.dp,bottom=12.dp).fillMaxWidth(),onClick=ui::finishSetup)
        }
    }
}
@Composable private fun PermissionRows(ui:UiController,all:()->Unit,tree:()->Unit,notify:()->Unit){
    ActionRow(Glyph.Folder,"所有文件访问权限",if(ui.allFilesGranted)"已授权" else "浏览、搜索、整理和监测本地文件",onClick=all)
    ActionRow("\uE32A","仅授权指定文件夹","已授权 ${ui.roots.count{it.id.startsWith("content:")}} 个文件夹",onClick=tree)
    Section("通知")
    ActionRow(Glyph.Notification,"允许通知",if(ui.notificationsGranted)"已允许" else "接收下载完成、暂存和任务提醒",onClick=notify)
}

@Composable internal fun Preferences(ui:UiController,all:()->Unit,tree:()->Unit,notify:()->Unit,monitor:(Boolean)->Unit){
    val p=ui.prefs
    val context=LocalContext.current
    val appName = stringResource(R.string.app_name)
    val catalog=ui.app.catalog
    var revision by remember {mutableIntStateOf(0)}
    val listPosition=rememberSaveable(ui.setting,saver=ScrollState.Saver){ScrollState(0)}
    val insetRows = ui.setting == "文件暂存区" || ui.setting == "隐私设置"
    Column(Modifier.fillMaxSize().verticalScroll(listPosition).padding(horizontal=if(ui.setting=="" || insetRows)0.dp else 16.dp)){
        @Composable fun toggle(label:String,key:String,default:Boolean=true,detail:String="",change:(Boolean)->Unit={}) {
            var enabled by remember(key,revision){mutableStateOf(p.getBoolean(key,default))}
            Row(Modifier.fillMaxWidth().heightIn(min=56.dp).padding(end=if(insetRows)16.dp else 0.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f).padding(horizontal=16.dp,vertical=8.dp)){
                    Text(label,fontSize=15.sp,fontWeight=FontWeight.Medium)
                    if(detail.isNotEmpty())Text(detail,fontSize=13.sp,color=Palette.Muted)
                }
                Switch(enabled,{enabled=it;p.edit().putBoolean(key,it).apply();change(it);ui.refresh()})
            }
        }
        when(ui.setting){
            ""->{
                val icons=listOf("\uE51C",Glyph.Folder,"\uE8D8","\uF090",Glyph.Queue,"\uE32A","\uE897","\uE16C",Glyph.Info)
                val summaries=listOf(listOf("跟随系统","浅色","深色")[ui.theme],"列表、排序与隐藏文件","启动行为",if(ui.monitoring)"已启用" else "已关闭",if(catalog.duration==0L)"永不过期" else "${catalog.duration/60000} 分钟","文件与通知","搜索历史","管理临时文件","$appName ${BuildConfig.VERSION_NAME}")
                listOf("外观设置","文件浏览","标签页设置","下载监测","文件暂存区","权限管理","隐私设置","缓存管理","关于软件").forEachIndexed{i,label->
                    ActionRow(icons[i],label,summaries[i]){ui.navigatingBack=false;ui.setting=label}
                }
                Button({ui.ask="恢复默认设置？文件、收藏、历史、授权、监测开关和当前暂存期限都会保留。" to {
                    val edit=p.edit()
                    p.all.keys.filter{it.startsWith("grid")||it.startsWith("asc:")||it.startsWith("sort:")||it in listOf("theme","hidden","startup","stageNotifications","light","muted_types")}.forEach{edit.remove(it)}
                    edit.apply();ui.theme=0;ui.hidden=false;revision++;ui.runIo{catalog.setDuration(600000,true)};ui.resumeMonitor()
                }},Modifier.padding(16.dp).fillMaxWidth().heightIn(min=48.dp),colors=ButtonDefaults.buttonColors(containerColor=Palette.Red)){Text("恢复默认设置")}
            }
            "外观设置"->{
                listOf("跟随系统","浅色","深色").forEachIndexed{i,s->
                    Row(Modifier.fillMaxWidth().heightIn(min=52.dp).clickable{ui.theme=i;p.edit().putInt("theme",i).apply()},
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)){
                        RadioButton(ui.theme==i,null)
                        Text(s,fontSize=15.sp)
                    }
                }
                Text("文字大小跟随系统设置。",Modifier.padding(vertical=12.dp),color=Palette.Muted,fontSize=13.sp)
            }
            "文件浏览"->{
                Row(Modifier.fillMaxWidth().heightIn(min=56.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("显示隐藏文件",Modifier.weight(1f))
                    Switch(ui.hidden,ui::changeHidden)
                }
                toggle("文件夹网格视图","grid",false)
                Text("排序",Modifier.padding(top=12.dp),fontSize=15.sp)
                Text("文件夹分别记忆，默认按名称升序",color=Palette.Muted,fontSize=13.sp)
                Text("分类独立记忆视图。隐藏项目不会出现在最近文件或分类中。",Modifier.padding(vertical=16.dp),color=Palette.Muted,fontSize=14.sp)
            }
            "标签页设置"->listOf("恢复标签页，打开工作区","恢复上次标签页","仅打开工作区").forEachIndexed{i,s->ActionRow(if(p.getInt("startup",0)==i)Glyph.Check else Glyph.Grid,s){p.edit().putInt("startup",i).apply();ui.setting=""}}
            "权限管理"->{
                PermissionRows(ui,all,tree,notify)
                ui.app.contentResolver.persistedUriPermissions.forEach{g->ActionRow(Glyph.Close,"撤销授权",Uri.decode(g.uri.toString())){
                    ui.ask="撤销此文件夹的授权？" to {
                        ui.runIo {
                            val flags=Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                (if(g.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                            ui.app.contentResolver.releasePersistableUriPermission(g.uri,flags)
                            ui.app.index.foreground()
                        }
                    }
                }}
            }
            "下载监测"->{
                toggle("下载监测","monitoring"){ui.monitoring=it;if(it)ui.resumeMonitor() else MonitorService.stop(context)}
                Text(if(ui.roots.isEmpty())"待授权" else p.getString("monitor_error","").orEmpty(),color=Palette.Muted)
                toggle("轻量监测（可能延迟或遗漏）","light",false){context.stopService(Intent(context,MonitorService::class.java));ui.resumeMonitor()}
                ActionRow(Glyph.Notification,"通知渠道","可在系统中隐藏监测状态通知",onClick=notify)
                ActionRow(Glyph.Notification,"监测状态通知","设置静默常驻通知的可见性"){
                    val intent=Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID,MonitorService.MONITOR_CHANNEL)
                    runCatching{context.startActivity(intent)}.onFailure{notify()}
                }
                ActionRow(Glyph.Add,"添加监测目录"){monitor(false)}
                ActionRow(Glyph.Folder,"排除监测目录","仅影响下载通知，最近文件仍可查找"){monitor(true)}
                val excluded=p.getStringSet("excluded",emptySet()).orEmpty()
                excluded.forEach{id->
                    ActionRow(Glyph.Close,shortPath(id),"已排除，点按恢复监测范围"){
                        p.edit().putStringSet("excluded",excluded-id).apply()
                        revision++
                        ui.resumeMonitor()
                    }
                }
                ui.monitorIds.forEach { id->
                    val available by produceState<Boolean?>(null,id,ui.roots,revision){
                        value=withContext(Dispatchers.IO){ui.app.repo.stat(id)?.isDirectory==true}
                    }
                    ActionRow(Glyph.Close,shortPath(id),if(available==false)"路径不存在或未授权，点按移除" else "点按移除此目录"){ui.monitorIds=ui.monitorIds-id;p.edit().putStringSet("monitor_ids",ui.monitorIds).apply();ui.resumeMonitor()}
                    Choice("包含子目录",id !in p.getStringSet("shallow",emptySet()).orEmpty()){
                        val shallow=p.getStringSet("shallow",emptySet()).orEmpty()
                        p.edit().putStringSet("shallow",if(id in shallow)shallow-id else shallow+id).apply();revision++;ui.resumeMonitor()
                    }
                }
                Section("通知类型")
                (Discovery.categories+"其他").forEach {type->
                    val muted=p.getStringSet("muted_types",emptySet()).orEmpty()
                    ActionRow(if(type in muted)Glyph.Close else Glyph.Check,type){p.edit().putStringSet("muted_types",if(type in muted)muted-type else muted+type).apply();revision++;ui.resumeMonitor()}
                }
            }
            "文件暂存区"->{
                var duration by remember { mutableLongStateOf(catalog.duration) }
                var choosing by rememberSaveable { mutableStateOf(false) }
                ActionRow(Glyph.Recent, "暂存有效期", durationLabel(duration)) { choosing=true }
                if (choosing) StageDuration(duration, { choosing=false }) { millis ->
                    choosing=false
                    ui.runIo {
                        catalog.setDuration(millis)
                        withContext(Dispatchers.Main) { duration=millis }
                    }
                }
                toggle("暂存通知","stageNotifications"){ui.app.stageAlerts.update()}
                val invalid=ui.slots.filterNot { it.available }
                ActionRow("\uE16C", "清除失效文件", "${invalid.size} 项", enabled=invalid.isNotEmpty()) {
                    ui.ask="清除 ${invalid.size} 项失效引用？原文件不受影响。" to {
                        ui.runIo("已移除失效引用，原文件不受影响") {
                            // A removable device may have reconnected while awaiting confirmation.
                            val requested=invalid.map { it.id }.toSet()
                            catalog.queue().filter { !it.available && it.id in requested }
                                .forEach { catalog.removeQueue(it.id) }
                        }
                    }
                }
                Text("清理只移除失效引用，原文件不受影响。",Modifier.padding(16.dp),color=Palette.Muted,fontSize=13.sp)
            }
            "隐私设置"->{
                var managing by rememberSaveable { mutableStateOf(false) }
                fun clearSearch() {
                    p.edit().remove("queries").apply()
                    ui.queryHistory=emptyList()
                    revision++
                }
                toggle("记录搜索历史","history",detail="关闭立即清空已有搜索记录"){if(!it) clearSearch()}
                ActionRow(Glyph.Recent,"管理搜索历史","最多 10 条"){managing=true}
                if (managing) ActionDialog({managing=false}) {
                    Text("管理搜索历史",fontSize=18.sp,fontWeight=FontWeight.Medium)
                    val rows=remember(revision){p.getString("queries","").orEmpty().lines().filter(String::isNotBlank)}
                    if (rows.isEmpty()) Text("暂无搜索历史",color=Palette.Muted)
                    rows.forEach { term ->
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text(term,Modifier.weight(1f))
                            GlyphButton(Glyph.Close,"移除搜索记录 $term"){ui.removeQuery(term);revision++}
                        }
                    }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                        TextButton(::clearSearch,enabled=rows.isNotEmpty()){Text("清空搜索历史")}
                        TextButton({managing=false}){Text("完成")}
                    }
                }
            }
            "缓存管理"->CachePanel(ui)
            "关于软件"->{
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Image(painterResource(R.drawable.ic_app), contentDescription = null, modifier = Modifier.size(48.dp))
                    Text("$appName ${BuildConfig.VERSION_NAME} · ${BuildConfig.VERSION_CODE}")
                }
                Text("文件和历史记录仅保存在本机。应用没有网络权限。分享或上传由接收应用完成。")
                Text("存储权限用于访问和整理本地文件，通知用于下载、暂存和任务提醒。聊天内不支持系统选择器时，请从暂存区主动分享。")
                listOf("material_icons","noto_sans_sc").forEach{license->
                    var body by remember{mutableStateOf("")}
                    ActionRow(Glyph.Info,license){ui.runIo{body=context.assets.open("licenses/$license.txt").bufferedReader().use{it.readText()}}}
                    if(body.isNotEmpty())Text(body)
                }
            }
        }
    }
}

private fun durationLabel(millis: Long): String = when {
    millis == 0L -> "永不过期"
    millis % 3_600_000L == 0L -> "${millis / 3_600_000L} 小时"
    else -> "${millis / 60_000L} 分钟"
}

@Composable private fun StageDuration(current: Long, dismiss: () -> Unit, apply: (Long) -> Unit) {
    ActionDialog(dismiss) {
        Text("暂存有效期",fontSize=18.sp,fontWeight=FontWeight.Medium)
        Column {
            listOf(5,10,30,60,360,1440,0).forEach { minutes ->
                val option=minutes * 60_000L
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable { apply(option) },
                    verticalAlignment=Alignment.CenterVertically) {
                    RadioButton(current==option,null)
                    Text(durationLabel(option),Modifier.padding(start=12.dp))
                }
            }
        }
        var custom by rememberSaveable { mutableStateOf("") }
        var unit by rememberSaveable { mutableIntStateOf(0) }
        FormField("自定义时长",custom,{custom=it.filter(Char::isDigit).take(15)})
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf("分钟","小时","天").forEachIndexed { i,label -> Choice(label,unit==i){unit=i} }
        }
        val millis=durationMillis(custom,unit)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {
            TextButton(dismiss){Text("取消")}
            TextButton({millis?.let(apply)},enabled=millis!=null){Text("应用")}
        }
    }
}

@Composable internal fun FloatingStage(ui:UiController){
    val badge=stageBadge(ui.slots) ?: return
    BoxWithConstraints(Modifier.fillMaxSize()){
        val density=LocalDensity.current
        val w=with(density){maxWidth.toPx()-64.dp.toPx()}.coerceAtLeast(1f)
        val h=with(density){maxHeight.toPx()-52.dp.toPx()}.coerceAtLeast(1f)
        var side by remember{mutableFloatStateOf(ui.prefs.getFloat("edge",1f))}
        var x by remember(w){mutableFloatStateOf(side*w)}
        var y by remember(h){mutableFloatStateOf(ui.prefs.getFloat("height",.68f).coerceIn(0f,1f)*h)}
        var drag by remember{mutableStateOf(false)}
        // Figma k=650, c=42, m=1. Keep the 48 dp touch area inside the screen.
        val offset by animateFloatAsState(x,if(drag)snap() else spring(.824f,650f),label="悬浮贴边")
        val inset=with(density){13.dp.toPx()}
        fun settle(save:Boolean){
            if(save)side=if(x<w/2)0f else 1f
            x=side*w
            if(save)ui.prefs.edit().putFloat("edge",side).putFloat("height",y/h).apply()
        }
        Box(Modifier.offset{androidx.compose.ui.unit.IntOffset(offset.toInt(),y.toInt())}.size(64.dp,52.dp).testTag("stage-ball")
            .pointerInput(w,h){detectDragGestures(onDragStart={x=offset;drag=true},onDragCancel={drag=false;settle(false)},onDragEnd={
                drag=false
                settle(true)
            }){c,d->c.consume();x=(x+d.x).coerceIn(0f,w);y=(y+d.y).coerceIn(0f,h)}}
            .clickable{ui.go(Screen.QUEUE)}){
            Row(Modifier.fillMaxSize().offset{androidx.compose.ui.unit.IntOffset(if(drag)0 else ((side*2-1)*inset).toInt(),0)}
                .background(if(badge=="!")Palette.Muted else Palette.Blue,CircleShape)
                .padding(start=if(!drag && side==0f && badge.length>1)12.dp else 0.dp,
                    end=if(!drag && side==1f && badge.length>1)12.dp else 0.dp),
                horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically){
                Symbol(Glyph.Queue,color=Palette.OnBlue,size=20,label="打开文件暂存区")
                MovingLabel(badge){Text(it,color=Palette.OnBlue,fontSize=12.sp,maxLines=1)}
            }
        }
    }
}
