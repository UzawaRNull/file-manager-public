@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.filemanager.downloadprobe.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import android.provider.DocumentsContract
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.filemanager.downloadprobe.*
import dev.filemanager.downloadprobe.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val mb=1048576L
private val sizeChoices=listOf("小于 1 MB","1–10 MB","10–100 MB","100 MB–1 GB","1 GB 以上")
private val bounds=listOf(0L,mb,10*mb,100*mb,1024*mb)
private fun sizeChoice(min:Long?,max:Long?)=bounds.indices.firstOrNull {
    min==bounds[it] && max==bounds.getOrNull(it+1)?.minus(1)
}

private fun dateSummary(from:Long?,until:Long?):String? {
    if(from==null && until==null)return null
    val first=from?.let(::day)
    val last=until?.let{day(it-1)}
    val today=java.time.LocalDate.now()
    if(last==today && first!=null)when(first) {
        today -> return "今天"
        today.minusDays(6) -> return "近 7 天"
        today.minusDays(29) -> return "近 30 天"
        today.minusMonths(6).plusDays(1) -> return "近半年"
        today.minusYears(1).plusDays(1) -> return "近一年"
    }
    if(first==last && last==today.minusDays(1))return "昨天"
    return listOf(first ?: "不限",last ?: "不限").joinToString(" – ")
}

@Composable internal fun FilterPanel(ui:UiController,dismiss:()->Unit,open:(String)->Unit) {
    val size=sizeChoice(ui.minBytes,ui.maxBytes)?.let{sizeChoices[it]} ?:
        if(ui.minBytes==null && ui.maxBytes==null)null
        else listOf(ui.minBytes,ui.maxBytes).joinToString(" – "){it?.let(::fileSize) ?: "不限"}
    androidx.compose.ui.window.Dialog(dismiss,properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.padding(horizontal=20.dp).widthIn(max=320.dp),shape=RoundedCornerShape(24.dp),color=Palette.Canvas){
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal=12.dp,vertical=12.dp)){
                Row(Modifier.heightIn(min=60.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("筛选",Modifier.weight(1f).padding(start=10.dp),fontSize=18.sp,fontWeight=FontWeight.Medium)
                    GlyphButton(Glyph.Close,"关闭筛选",dismiss)
                }
                @Composable fun entry(icon:String,title:String,value:String?) {
                    Row(Modifier.fillMaxWidth().heightIn(min=56.dp).clickable{open(title)}
                        .padding(horizontal=12.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                        if(icon==Glyph.Document)Box(Modifier.size(20.dp),contentAlignment=Alignment.Center){
                            OutlineGlyph(R.drawable.fm_type,Modifier.size(14.dp,18.dp),Palette.Blue)
                        } else Symbol(icon,size=20)
                        Text(title,Modifier.padding(start=16.dp),fontSize=15.sp,fontWeight=FontWeight.Medium)
                        Text(value ?: "不限",Modifier.weight(1f).padding(horizontal=12.dp),fontSize=14.sp,
                            color=if(value==null)Palette.Muted else Palette.Blue,
                            textAlign=androidx.compose.ui.text.style.TextAlign.End,
                            maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Symbol(Glyph.Chevron,color=Palette.Muted,size=18)
                    }
                }
                entry(Glyph.Document,"类型",ui.formats.takeIf{it.isNotEmpty()}?.joinToString("、"))
                entry(Glyph.Storage,"大小",size)
                entry(Glyph.Recent,"时间",dateSummary(ui.from,ui.until))
            }
        }
    }
}

@Composable internal fun FilterSheet(ui:UiController,dimension:String,onDone:()->Unit) {
    var types by remember{mutableStateOf(ui.formats)}
    var min by remember{mutableStateOf(ui.minBytes)}
    var max by remember{mutableStateOf(ui.maxBytes)}
    var start by remember{mutableStateOf(ui.from)}
    var end by remember{mutableStateOf(ui.until)}
    val today=java.time.LocalDate.now()
    fun midnight(day:java.time.LocalDate)=day.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    if(dimension=="类型"){
        Section("文件类型")
        Choice("不限",types.isEmpty()){types=emptySet()}
        Row(Modifier.horizontalScroll(rememberScrollState())){(Discovery.categories+listOf("其他","文件夹","PDF","Word","Excel","PPT","TXT","JPG","PNG","GIF","WebP","HEIC")).forEach{t->Choice(t,t in types){types=if(t in types)types-t else types+t}}}
    }
    val savedCustom=sizeChoice(min,max)==null && (min!=null || max!=null)
    var customSize by remember{mutableStateOf(savedCustom)}
    // Preserve exact byte bounds when reopening a custom range, including fractional MB.
    fun asMb(n:Long?)=if(savedCustom && n!=null)n.toBigDecimal().divide(mb.toBigDecimal()).stripTrailingZeros().toPlainString() else ""
    var unit by remember{mutableStateOf("MB")}
    var loSize by remember{mutableStateOf(asMb(min))}
    var hiSize by remember{mutableStateOf(asMb(max))}
    val scale=when(unit){"GB"->mb*1024;"KB"->1024L;else->mb}
    fun bytes(v:String)=v.toBigDecimalOrNull()?.takeIf{it.signum()>=0}?.multiply(scale.toBigDecimal())?.let{runCatching{it.longValueExact()}.getOrNull()}
    if(dimension=="大小"){
        Section("大小")
        Row(Modifier.horizontalScroll(rememberScrollState())){
            Choice("不限",min==null && max==null && !customSize){min=null;max=null;customSize=false}
            Choice("自定义",customSize){customSize=true}
            sizeChoices.forEachIndexed{i,s->
                Choice(s,!customSize && sizeChoice(min,max)==i){customSize=false;min=bounds[i];max=bounds.getOrNull(i+1)?.minus(1)}
            }
        }
        if(customSize){
            Row{listOf("KB","MB","GB").forEach{v->Choice(v,unit==v){unit=v}}}
            Row{
                OutlinedTextField(loSize,{loSize=it},Modifier.weight(1f),singleLine=true,label={Text("最小")})
                OutlinedTextField(hiSize,{hiSize=it},Modifier.weight(1f),singleLine=true,label={Text("最大")})
            }
        }
    }
    val low=if(customSize)bytes(loSize) else min
    val high=if(customSize)bytes(hiSize) else max
    val sizeOk=(!customSize || (loSize.isBlank()||low!=null) && (hiSize.isBlank()||high!=null)) && (low==null || high==null || low<=high)
    if(!sizeOk)Text("请检查大小范围",color=Palette.Red)
    if(dimension=="时间"){
        Section("修改日期")
        Row(Modifier.horizontalScroll(rememberScrollState())){
            Choice("不限",start==null&&end==null){start=null;end=null}
            listOf(1 to "今天",2 to "昨天",7 to "过去 7 天",30 to "过去 30 天",183 to "半年",365 to "一年").forEach{(d,s)->
            val lo=midnight(when(d){183->today.minusMonths(6).plusDays(1);365->today.minusYears(1).plusDays(1);else->today.minusDays(d-1L)})
            Choice(s,start==lo){start=lo;end=midnight(if(d==2)today else today.plusDays(1))}
        }}
        val context=LocalContext.current
        fun pick(first:Boolean){
            val date=(if(first)start else end?.minus(1))?.let(::day) ?: today
            android.app.DatePickerDialog(context,{_,y,m,d->
                val chosen=java.time.LocalDate.of(y,m+1,d)
                if(first)start=midnight(chosen) else end=midnight(chosen.plusDays(1))
            },date.year,date.monthValue-1,date.dayOfMonth).show()
        }
        Row{
            TextButton({pick(true)}){Text(start?.let{day(it).toString()} ?: "开始日期")}
            TextButton({pick(false)}){Text(end?.let{day(it-1).toString()} ?: "结束日期")}
        }
    }
    val datesOk=start==null || end==null || start!!<end!!
    if(!datesOk)Text("结束日期不能早于开始日期",color=Palette.Red)
    BottomActions("重置","应用筛选",enabled=sizeOk&&datesOk,onCancel={customSize=false;loSize="";hiSize="";types=emptySet();min=null;max=null;start=null;end=null},onConfirm={ui.formats=types;ui.minBytes=low;ui.maxBytes=high;ui.from=start;ui.until=end;ui.searchChanged();ui.refresh();onDone()})
}
@Composable internal fun NameSheet(ui:UiController,kind:String,file:FileEntry?,onDone:()->Unit) {
    val rename=kind=="rename"
    val directory=if(rename)file?.isDirectory==true else kind=="newFolder"
    val destination=if(rename)file?.parentId else ui.parent
    val requester=remember{androidx.compose.ui.focus.FocusRequester()}
    val siblings by produceState<Set<String>?>(null,destination){
        value=withContext(Dispatchers.IO){runCatching{ui.app.repo.list(requireNotNull(destination)).filterNot{rename && it.id==file?.id}.map{it.name}.toSet()}.getOrNull()}
    }
    val occupied=siblings
    if(occupied==null){Text("正在读取目录，请确认文件夹可访问");Secondary("取消",onClick=onDone);return}
    fun cut(name:String)=if(directory)name.length else name.lastIndexOf('.').takeIf{it>0} ?: name.length
    fun available(name:String):String{
        val stem=name.take(cut(name));val ext=name.drop(stem.length)
        var result=name;var i=1
        while(result in occupied)result="$stem (${i++})$ext"
        return result
    }
    val default=if(rename)file?.name.orEmpty() else available(if(directory)"新建文件夹" else "新建文件.txt")
    var input by remember(kind,default){mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(default,androidx.compose.ui.text.TextRange(0,cut(default))))}
    val name=input.text
    val candidate=available(name)
    LaunchedEffect(Unit){requester.requestFocus()}
    OutlinedTextField(input,{input=it},Modifier.fillMaxWidth().focusRequester(requester),label={Text(if(rename)"新名称" else "名称")},singleLine=true)
    if(candidate!=name)Text("同名项目已存在，将使用 $candidate",color=Palette.Blue)
    else if(!directory && !rename)Text("只创建空文件，扩展名不会生成对应格式的内容。")
    val verb=if(rename)"重命名" else "创建"
    BottomActions(confirm=if(name!=candidate)"继续$verb" else verb,enabled=runCatching{FileRepository.validateName(candidate)}.isSuccess && (!rename || candidate!=default),onCancel=onDone,onConfirm={
        fun commitName(){
            if(rename && file!=null)ui.submit(TaskKind.RENAME_BATCH,listOf(file.id),names=mapOf(file.id to candidate),navigate=false)
            else if(destination!=null)ui.runIo("已创建"){
                val created=ui.app.repo.create(destination,candidate,if(directory)DocumentsContract.Document.MIME_TYPE_DIR else FileRepository.mime(candidate))
                withContext(Dispatchers.Main){ui.highlight=created.id}
            }
        }
        onDone()
        if(rename && !directory && default.drop(cut(default))!=candidate.drop(cut(candidate)))
            ui.ask="更改扩展名可能导致文件无法打开。仍要改为 $candidate？" to ::commitName
        else commitName()
    })
}
@Composable internal fun DirectoryPicker(ui:UiController,title:String,writable:Boolean,onDismiss:()->Unit,onGrant:()->Unit,onPick:(String)->Unit) {
    var parent by remember {mutableStateOf<String?>(null)};var folders by remember {mutableStateOf<List<FileEntry>>(emptyList())};var current by remember{mutableStateOf<FileEntry?>(null)}
    var error by remember{mutableStateOf<String?>(null)};var loading by remember{mutableStateOf(false)};var refresh by remember{mutableIntStateOf(0)};var create by remember{mutableStateOf(false)};var newName by remember{mutableStateOf("")}
    LaunchedEffect(parent,ui.roots,refresh){
        val id=parent
        current=null
        folders=emptyList()
        loading=true
        error=null
        try {
            if(id!=null){
                val (directory,entries)=withContext(Dispatchers.IO){
                    val dir=ui.roots.firstOrNull { it.id==id } ?: ui.app.repo.stat(id)
                    dir to ui.app.repo.list(id).filter{it.isDirectory}.sortedBy{it.name.lowercase()}
                }
                current=directory
                folders=entries
            }
        } catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){error=e.message ?: "此目录暂时不可用"}
        finally{loading=false}
    }
    ModalBottomSheet(onDismissRequest=onDismiss,containerColor=Palette.Canvas,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.9f)) {
            TopBar(title,onDismiss)
            Column(Modifier.padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                InfoCard("选择目标文件夹",current?.name ?: "已授权位置")
                Row(verticalAlignment=Alignment.CenterVertically){Text(if(writable)"可写入文件夹" else "可访问文件夹",Modifier.weight(1f),fontSize=12.sp,color=Palette.Muted)
                    if(parent!=null)GlyphButton(Glyph.Up,"上一级"){parent=if(ui.roots.any{it.id==parent})null else current?.parentId}
                    if(current?.canWrite==true)GlyphButton(Glyph.NewFolder,"新建文件夹"){create=true}
                }
                if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let{InfoCard("无法打开此位置",it,warning=true)}
            }
            LazyColumn(Modifier.weight(1f).padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                if(parent==null)item{LocationChoices(ui,onGrant,writable){parent=it.id}}
                else items(folders,key={it.id}){f->ActionRow(Glyph.Folder,f.name,if(f.canWrite)"可读写" else "只读${if(writable)" · 无法作为目标" else ""}",enabled=!writable||f.canWrite){parent=f.id}}
            }
            BottomActions(confirm="选择此文件夹",enabled=!loading&&current!=null&&current?.id==parent&&(!writable||current!!.canWrite),onCancel=onDismiss,onConfirm={parent?.let(onPick)})
        }
        if(create)AlertDialog(onDismissRequest={create=false},title={Text("新建文件夹")},text={FormField("名称",newName,{newName=it})},confirmButton={TextButton(onClick={val target=parent;if(target!=null)ui.runIo{ui.app.repo.create(target,newName,DocumentsContract.Document.MIME_TYPE_DIR);withContext(Dispatchers.Main){refresh++}};create=false},enabled=newName.isNotBlank()){Text("创建")}},dismissButton={TextButton(onClick={create=false}){Text("取消")}})
    }
}
@Composable internal fun ConflictSheet(ui:UiController,conflict:TaskConflict) {
    var applyAll by remember(conflict) {mutableStateOf(false)};var replace by remember(conflict){mutableStateOf(false)};var cancel by remember{mutableStateOf(false)}
    fun resolve(choice:ConflictChoice){ui.runIo{ui.app.operations.resolveConflict(conflict.taskId,choice,applyAll)}}
    ActionDialog({cancel=true}){
        Text(if(conflict.kind=="folders")"文件夹已存在" else "目标位置有同名项目",fontSize=20.sp,fontWeight=FontWeight.Medium)
        @Composable fun entry(title:String,name:String,f:FileEntry?){
            Column(Modifier.fillMaxWidth().background(Palette.Canvas,RoundedCornerShape(12.dp)).padding(12.dp)){
                Text(title,fontSize=13.sp,color=Palette.Muted)
                Text(name,fontSize=14.sp,color=Palette.Blue)
                f?.let{Text("${fileSize(it.size)} · ${date(it.modified)}",fontSize=12.sp,color=Palette.Muted)}
            }
        }
        entry("传入项目",conflict.sourceName,conflict.source)
        entry("目标位置已有",conflict.targetName,conflict.target)
        Row(Modifier.fillMaxWidth().clickable{applyAll=!applyAll},verticalAlignment=Alignment.CenterVertically){
            Checkbox(applyAll,{applyAll=it});Text("对剩余同类冲突执行相同操作",fontSize=14.sp)
        }
        Primary("保留两者",Modifier.fillMaxWidth()){resolve(ConflictChoice.KEEP_BOTH)}
        if(conflict.kind=="folders")Secondary("合并文件夹",Modifier.fillMaxWidth()){resolve(ConflictChoice.MERGE)}
        if(conflict.canReplace)Button({replace=true},Modifier.fillMaxWidth().heightIn(min=48.dp),colors=ButtonDefaults.buttonColors(containerColor=Palette.Alert,contentColor=Palette.Red)){Text("替换")}
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly){
            TextButton({cancel=true}){Text("取消此任务")}
            TextButton({resolve(ConflictChoice.SKIP)}){Text("跳过")}
        }
    }
    if(replace)AlertDialog(onDismissRequest={replace=false},title={Text("替换目标文件？")},text={Text("${if(conflict.external)"外部设备上的原文件将永久删除，无法撤销。" else "目标文件将先移入回收站。"}${if(applyAll)"此选择也应用到剩余冲突。" else ""}")},confirmButton={TextButton(onClick={replace=false;resolve(ConflictChoice.REPLACE)}){Text("替换")}},dismissButton={TextButton(onClick={replace=false}){Text("取消")}})
    if(cancel)AlertDialog(onDismissRequest={cancel=false},title={Text("取消任务？")},text={Text("已完成的文件保留，未完成的项目停止处理。")},confirmButton={TextButton(onClick={cancel=false;ui.runIo{ui.app.operations.cancel(conflict.taskId)}}){Text("取消任务")}},dismissButton={TextButton(onClick={cancel=false}){Text("继续处理")}})
}
@Composable internal fun TrashScreen(ui:UiController,onAction:(TrashEntry,Boolean)->Unit) {
    LazyColumn(Modifier.fillMaxSize().travel(ui.trashTrail.lastOrNull()?.id.orEmpty(),ui.navigatingBack),contentPadding=PaddingValues(bottom=20.dp)) {
        item{
            ui.trashTrail.lastOrNull()?.let{TextButton(ui::trashBack){Text("上一级 · "+it.name)}}
            Section("已删除文件","${ui.trashItems.size} 项 · ${fileSize(ui.trashItems.sumOf{it.size})}")
            if(ui.trashItems.isEmpty())EmptyCard("回收站是空的","",Glyph.Trash)}
        items(ui.trashItems,key={it.id}){entry->
            val file by produceState<FileEntry?>(null,entry.id){value=withContext(Dispatchers.IO){ui.app.repo.stat(entry.id)}}
            val mime=FileRepository.mime(entry.name)
            val folder=file?.isDirectory==true
            val preview=mime.startsWith("image/") || mime=="application/pdf"
            var menu by remember{mutableStateOf(false)}
            fun open(){
                if(folder){ui.navigatingBack=false;ui.trashTrail=ui.trashTrail+entry;ui.refresh()}
                else file?.let{ui.go(Screen.PREVIEW,file=it.copy(name=entry.name,mime=mime))}
            }
            Row(Modifier.animateItem().fillMaxWidth().heightIn(min=92.dp).clickable{
                if(file!=null && (folder || preview))open() else menu=true
            }.padding(start=16.dp),verticalAlignment=Alignment.CenterVertically){
                file?.let{FileBadge(it.copy(name=entry.name,mime=mime),ui.app.repo)} ?: Symbol(Glyph.Document)
                Column(Modifier.weight(1f).padding(start=16.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
                    Text(entry.name,fontSize=15.sp,lineHeight=22.sp,fontWeight=FontWeight.Medium,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.MiddleEllipsis)
                    Text("${if(folder)"文件夹" else fileSize(entry.size)} · ${date(entry.deletedAt)} 删除",fontSize=12.sp,lineHeight=18.sp,color=Palette.Muted)
                    Text(shortPath(entry.originalParentId),fontSize=12.sp,lineHeight=18.sp,color=Palette.Muted,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.MiddleEllipsis)
                }
                Box {
                    GlyphButton(Glyph.More,"${entry.name}的操作"){menu=true}
                    DropdownMenu(menu,{menu=false}){
                        if(file!=null && (folder||preview))DropdownMenuItem({Text(if(folder)"打开文件夹" else "只读预览")},{menu=false;open()})
                        DropdownMenuItem({Text("恢复")},{menu=false;onAction(entry,false)})
                        DropdownMenuItem({Text("永久删除",color=Palette.Red)},{menu=false;onAction(entry,true)})
                    }
                }
            }
        }
    }
}
@Composable internal fun TasksScreen(ui:UiController,tasks:List<FileTask>) {
    var selected by remember{mutableStateOf<String?>(null)}
    LazyColumn(Modifier.testTag("task-list").fillMaxSize().padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(bottom=20.dp)) {
        if(tasks.isEmpty())item{
            // Place the empty state above mid-screen while allowing it to scroll on short windows.
            Box(Modifier.fillParentMaxHeight(.8f).fillMaxWidth(),contentAlignment=Alignment.Center){
                EmptyCard("暂无后台任务","复制、移动、压缩等操作的进度会显示在这里。",Glyph.Task)
            }
        }
        listOf("进行中" to setOf(TaskStatus.QUEUED,TaskStatus.RUNNING,TaskStatus.WAITING_CONFLICT),"需处理" to setOf(TaskStatus.FAILED,TaskStatus.PARTIAL,TaskStatus.INTERRUPTED),"已取消" to setOf(TaskStatus.CANCELLED)).forEach{(label,statuses)->
            val group=tasks.filter{it.status in statuses}
            if(group.isNotEmpty())item{Section(label,"${group.size} 项")}
            items(group,key={it.id}){task->Column(Modifier.testTag("task-${task.id}").fillMaxWidth().animateContentSize(Motion.time(Motion.Medium)).background(Palette.Canvas,RoundedCornerShape(14.dp)).padding(12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                val operation=when{
                    task.isWorkspaceExport -> "导出工作区"
                    task.kind==TaskKind.COPY && ui.app.repo.isWorkspace(task.destination) -> "导入工作区"
                    else -> taskLabel(task.kind)
                }
                ActionRow(Glyph.Task,"${operation} ${task.total} 项","${statusLabel(task.status)} · ${task.completed}/${task.total}"){selected=if(selected==task.id)null else task.id}
                if(task.status==TaskStatus.RUNNING){
                    val fraction=when{
                        task.bytesTotal>0->task.bytesDone.toDouble()/task.bytesTotal
                        task.total>0->task.completed.toDouble()/task.total
                        else->null
                    }
                    Column(Modifier.fillMaxWidth().background(Palette.Soft).padding(16.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
                        if(fraction==null)LinearProgressIndicator(Modifier.fillMaxWidth())
                        else{
                            val progress= fraction.toFloat().coerceIn(0f,1f)
                            val displayed by animateFloatAsState(progress,Motion.time(Motion.Fast),label="任务进度")
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                                Text("${(fraction*100).toInt().coerceIn(0,100)}%",fontSize=32.sp,lineHeight=40.sp,color=Palette.Blue)
                                Text("${task.completed} / ${task.total} 项",color=Palette.Muted,fontSize=13.sp)
                            }
                            LinearProgressIndicator(progress={displayed},modifier=Modifier.fillMaxWidth().height(6.dp))
                        }
                    }
                }
                if(task.status==TaskStatus.RUNNING)Secondary("取消任务"){ui.ask="已完成 ${task.completed}/${task.total} 项。取消将保留已完成的更改。" to {ui.runIo{ui.app.operations.cancel(task.id)}}}
                if(selected==task.id || task.status!=TaskStatus.RUNNING) {
                    if(task.kind==TaskKind.RESTORE && task.message.contains("无法恢复原位置") && task.sources.size==1){
                        Secondary("恢复到其他位置"){
                            ui.actionFiles=listOf(FileEntry(task.sources.single(),"恢复",null,"",0,0,false,false))
                            ui.beginTarget(TaskKind.RESTORE)
                        }
                    }
                    if(task.message.isNotBlank())Text(task.message,fontSize=12.sp,color=Palette.Muted)
                    if(task.status==TaskStatus.RUNNING){
                        val since=remember(task.id){android.os.SystemClock.elapsedRealtime()}
                        val initialBytes=remember(task.id){task.bytesDone}
                        val elapsed=android.os.SystemClock.elapsedRealtime()-since
                        if(elapsed>500 && task.bytesDone>initialBytes){
                            val speed=(task.bytesDone-initialBytes)*1000/elapsed
                            val eta=if(speed>0 && task.bytesTotal>task.bytesDone)" · 预计剩余 ${(task.bytesTotal-task.bytesDone)/speed+1} 秒" else ""
                            Text("${fileSize(speed)}/秒$eta",fontSize=12.sp,color=Palette.Muted)
                        }
                        task.sources.getOrNull(task.completed)?.let{Text("来源 ${shortPath(it)}",fontSize=12.sp,color=Palette.Muted)}
                    }
                    Text("已处理 ${fileSize(task.bytesDone)}${if(task.bytesTotal>0)" / ${fileSize(task.bytesTotal)}" else ""}",fontSize=12.sp,color=Palette.Muted)
                    task.destination?.let{Text("目标 $it",fontSize=12.sp,color=Palette.Muted)}
                    if(task.status in setOf(TaskStatus.QUEUED,TaskStatus.WAITING_CONFLICT))Secondary("取消任务"){ui.ask="已完成 ${task.completed}/${task.total} 项。取消将保留已完成的更改。" to {ui.runIo{ui.app.operations.cancel(task.id)}}}
                    if(task.status in setOf(TaskStatus.FAILED,TaskStatus.PARTIAL,TaskStatus.CANCELLED,TaskStatus.INTERRUPTED)){
                        Primary(if(task.status==TaskStatus.INTERRUPTED)"继续处理" else if(task.isWorkspaceExport)"重试剩余项" else "重试未完成项目"){
                            ui.watchedTask=task.id
                            ui.runIo{ui.app.operations.retry(task.id,interactive=true)}
                        }
                        Secondary("放弃剩余任务"){ui.ask="放弃剩余任务？已完成的更改会保留。" to {ui.runIo{ui.app.operations.abandon(task.id)}}}
                    }
                }
            }}
        }
    }
}
@Composable internal fun SortSheet(ui:UiController,onDone:()->Unit) {
    var sort by remember {mutableStateOf(if(ui.sort=="默认")"名称" else ui.sort)}
    var ascending by remember {mutableStateOf(ui.ascending)}
    Section("排序")
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf("名称","大小","修改时间","类型").forEach{value->Choice(if(value=="修改时间")"日期" else value,sort==value){sort=value}}}
    Section("排序方向")
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){Choice("升序",ascending){ascending=true};Choice("降序",!ascending){ascending=false}}
    Primary("完成",Modifier.fillMaxWidth()){ui.sort=sort;ui.prefs.edit().putString("sort:${ui.parent}",sort).putBoolean("asc:${ui.parent}",ascending).apply();ui.ascending=ascending;ui.refresh();onDone()}
}


@Composable internal fun ProblemDialog(ui:UiController,issue:OperationEngine.Problem){
    var similar by remember(issue){mutableStateOf(false)}
    var irreversible by remember(issue){mutableStateOf(false)}
    val engine=ui.app.operations
    val currentTasks by engine.tasks.collectAsState()
    val task=currentTasks.find{it.id==issue.id}
    AlertDialog(onDismissRequest={},title={Text(if(irreversible)"永久删除 1 项？" else "操作未完成")},text={
        Column{
            Text(issue.message)
            if(irreversible)Text("移入回收站失败。永久删除原文件及其内容将无法撤销。",color=Palette.Red)
            else {
                Row(verticalAlignment=Alignment.CenterVertically){Checkbox(similar,{similar=it});Text("跳过后续同类错误")}
                if(issue.canDelete)TextButton({irreversible=true}){Text("改为永久删除…",color=Palette.Red)}
                TextButton({ui.ask="取消任务？已完成 ${task?.completed}/${task?.total} 项，更改会保留。" to {engine.cancel(issue.id)}}){Text("取消任务")}
            }
        }
    },confirmButton={TextButton({engine.resolveError(issue.id,if(irreversible)OperationEngine.Resolution.DELETE else OperationEngine.Resolution.RETRY)}){Text(if(irreversible)"永久删除" else "重试")}},
    dismissButton={TextButton({if(irreversible)irreversible=false else engine.resolveError(issue.id,OperationEngine.Resolution.SKIP,similar)}){Text(if(irreversible)"取消" else "跳过")}})
}
