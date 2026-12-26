@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,androidx.compose.foundation.ExperimentalFoundationApi::class)
package dev.filemanager.downloadprobe.ui

import androidx.compose.ui.platform.testTag
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import android.Manifest
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.net.toUri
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
@Composable fun FileManagerApp(app:FmApplication,locateId:String?,onLocateHandled:()->Unit) {
    val vm: FmUiViewModel = viewModel(factory=remember(app) { object: ViewModelProvider.Factory { @Suppress("UNCHECKED_CAST") override fun <T: ViewModel> create(modelClass: Class<T>): T = FmUiViewModel(app) as T } });val ui=vm.ui;val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current
    var sheet by remember { mutableStateOf<String?>(null) }

    var excludeMonitor by remember { mutableStateOf(false) }
    var pickMonitor by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<String?>(null) }
    var confirmAction by remember { mutableStateOf<()->Unit>({}) }
    val tasks by app.operations.tasks.collectAsState()
    val issue by app.operations.problem.collectAsState()
    val conflict by app.operations.conflict.collectAsState()
    val snackbar=remember { SnackbarHostState() }
    val treePicker=rememberLauncherForActivityResult(LocalTreePicker()) { uri ->
        if(uri!=null) ui.runIo("文件夹已授权") {
            // SAF grants persist across restarts; access remains confined to user-selected trees.
            try { context.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            catch (_:SecurityException) { context.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            app.repo.addTree(uri)
            app.index.foreground()
        }
    }

    val notifyPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ui.readPermissions();ui.refresh()}
    val notify:()->Unit={
        if(Build.VERSION.SDK_INT>=33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName))
    }
    val requestStorage:()->Unit={context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:${context.packageName}")))}
    val tree:()->Unit={treePicker.launch(null)}
    val drawer=rememberDrawerState(DrawerValue.Closed)
    val scope=rememberCoroutineScope()
    val busy=tasks.any {it.status in listOf(TaskStatus.RUNNING,TaskStatus.QUEUED,TaskStatus.WAITING_CONFLICT)}
    LaunchedEffect(Unit) {
        if (ui.tabsRestored) return@LaunchedEffect
        ui.restoreTabs(onNotification = locateId != null)
        if(tasks.any{it.status==TaskStatus.INTERRUPTED} && locateId==null)ui.go(Screen.TASKS)
        ui.refresh()
    }
    LaunchedEffect(ui.query,ui.screen){if(ui.screen==Screen.SEARCH){delay(300);ui.refresh()}}
    LaunchedEffect(locateId,busy,ui.tabsRestored) {
        if (!ui.tabsRestored) return@LaunchedEffect
        if(busy && locateId!=null && !locateId.startsWith("__share__") && !locateId.startsWith("__stage__") && !locateId.startsWith("__queue__:stagedshare"))return@LaunchedEffect
        if (locateId == null) return@LaunchedEffect
        val alerts = DownloadAlerts(app)
        when {
            locateId.startsWith("__queue__:") -> {
                val command=locateId.split(':')[1]
                val token=locateId.substringAfterLast(':')
                val staged=withContext(Dispatchers.IO){app.catalog.queue()}
                val items=withContext(Dispatchers.IO){
                    staged.filter{it.available && (token=="all" || runCatching{app.catalog.resolve(token)}.getOrNull()==it.id)}.mapNotNull{app.repo.stat(it.id)}
                }
                when {
                    items.isEmpty()->ui.notice="暂存已过期或文件已失效"
                    command=="clear"->ui.ask="清空暂存区？原文件将保留。" to {ui.runIo{app.catalog.clearQueue()}}
                    command=="remove"->ui.runIo{app.catalog.removeQueue(items.single().id)}
                    command=="stagedshare"->{
                        if(token=="all" && items.size<staged.size)ui.ask="部分文件失效，仅分享 ${items.size} 项有效文件？" to {ui.share(context,items,staged=true)}
                        else ui.share(context,items,staged=true)
                    }
                    command=="stagedlocate"->{withContext(Dispatchers.IO){app.catalog.renew()};ui.locate(items.single().id)}
                    else->ui.go(Screen.QUEUE)
                }
            }
            locateId == "__tasks__" -> ui.go(Screen.TASKS)
            locateId == "__monitor__" -> {ui.go(Screen.SETTINGS);ui.setting="下载监测"}
            locateId == "__downloads__" -> { ui.openRecent(); alerts.dismiss(alerts.tokens()) }
            locateId.startsWith("__stage__:") || locateId.startsWith("__share__:") -> {
                val token = locateId.substringAfter(':')
                val tokens = alerts.tokens().filter { token == "all" || it == token }
                val items = withContext(Dispatchers.IO) {
                    tokens.mapNotNull { t -> runCatching { app.repo.stat(app.catalog.resolve(t)) }.getOrNull() }
                }
                if (items.isEmpty() || items.size != tokens.size) ui.notice = "文件已移动或不可读，请检查存储权限"
                else if (locateId.startsWith("__stage__")) ui.enqueue(items) { alerts.dismiss(tokens) }
                else ui.share(context, items,staged=false)
            }
            locateId.startsWith("__missing__:") -> ui.missing(locateId.removePrefix("__missing__:"),"原文件已改变或不可读取。可在源应用中保存副本到已授权目录。")
            else -> ui.locate(locateId,true)
        }
        onLocateHandled()
    }
    LaunchedEffect(ui.notice) { ui.notice?.let { snackbar.showSnackbar(it);ui.notice=null } }
    LaunchedEffect(tasks.map{it.id to it.status},ui.watchedTask){
        val task=tasks.firstOrNull{it.id==ui.watchedTask}
        if(busy && ui.screen!=Screen.TASKS)ui.go(Screen.TASKS)
        if(task!=null && !busy){
            ui.watchedTask=null
            ui.notice="${taskLabel(task.kind)}${statusLabel(task.status)} · ${task.completed}/${task.total}"
            if(task.status==TaskStatus.COMPLETED){
                val output=app.operations.latestOutput(task.id)
                if(ui.screen==Screen.TASKS)ui.back()
                when {
                    task.isWorkspaceExport -> {
                        val dir=task.destination
                        ui.exported=withContext(Dispatchers.IO){dir?.let(app.repo::stat)}
                    }
                    task.kind==TaskKind.COPY -> {
                        // Paste stays on the current tab, including the private pinned tab.
                        if(ui.parent==task.destination)ui.highlight=output
                        if(task.id==ui.menuImportTask && task.destination!=null){
                            val root=app.repo.workspaceId.toUri().path.orEmpty()
                            val relative=task.destination.toUri().path.orEmpty().removePrefix(root).trim('/')
                            ui.importedLocation=if(relative.isEmpty())"工作区" else "工作区 / "+relative.replace("/"," / ")
                            ui.notice=null
                        } else ui.notice=if(app.repo.isWorkspace(task.destination))"已导入 ${task.completed} 项" else "已粘贴 ${task.completed} 项"
                    }
                    output!=null && task.kind in listOf(TaskKind.MOVE,TaskKind.ZIP,TaskKind.UNZIP) -> ui.locate(output)
                }
            }
        }
        ui.refresh()
    }

    DisposableEffect(lifecycle){
        var refreshJob:kotlinx.coroutines.Job?=null
        val observerChanges=object:android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())){
            override fun onChange(selfChange:Boolean){
                if(!lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))return
                refreshJob?.cancel()
                refreshJob=scope.launch {
                    delay(180)
                    if (ui.screen == Screen.QUEUE) ui.refresh()
                    else {
                        ui.slots = withContext(Dispatchers.IO) { app.catalog.queue() }
                        ui.remaining = app.catalog.deadline
                    }
                }
            }
        }
        val uri=android.provider.DocumentsContract.buildChildDocumentsUri(DeliveryDocumentsProvider.AUTHORITY,"queue")
        context.contentResolver.registerContentObserver(uri,true,observerChanges)
        onDispose{refreshJob?.cancel();context.contentResolver.unregisterContentObserver(observerChanges)}
    }
    DisposableEffect(lifecycle){
        val storage=context.getSystemService(android.os.storage.StorageManager::class.java)
        val volumes=object:android.os.storage.StorageManager.StorageVolumeCallback(){
            override fun onStateChanged(volume:android.os.storage.StorageVolume){ui.storageChanged()}
        }
        storage.registerStorageVolumeCallback(context.mainExecutor,volumes)
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_RESUME){
                ui.readPermissions()
                if(ui.prefs.getBoolean("dismissed",false)){
                    ui.prefs.edit().remove("dismissed").apply()
                    ui.notice="可在设置中的文件暂存区关闭暂存通知"
                }
                app.stageAlerts.update()
                ui.storageChanged();ui.resumeMonitor()
            }
            if(event==Lifecycle.Event.ON_STOP && ui.tabsRestored)ui.saveTabs()
        }
        lifecycle.lifecycle.addObserver(observer);onDispose{lifecycle.lifecycle.removeObserver(observer);storage.unregisterStorageVolumeCallback(volumes)}
    }
    fun showConfirm(message:String,action:()->Unit){confirm=message;confirmAction=action}
    fun menu(files:List<FileEntry>){ui.actionFiles=files;sheet="file"}
    fun open(f:FileEntry){
        if(ui.selecting){ui.toggle(f);return}
        if(ui.screen==Screen.SEARCH && ui.query.isNotBlank() && ui.prefs.getBoolean("history",true)){
            val history=(listOf(ui.query.trim())+ui.prefs.getString("queries","")!!.lines()).distinct().take(10)
            ui.prefs.edit().putString("queries",history.joinToString("\n")).apply()
        }
        if(ui.screen==Screen.QUEUE)scope.launch(Dispatchers.IO){app.catalog.renew()}
        if(f.isDirectory)ui.folder(f)
        else if(f.isArchive())ui.go(Screen.ARCHIVE,file=f)
        else if(f.mime=="application/pdf" || f.mime.startsWith("image/") || isText(f))ui.go(Screen.PREVIEW,file=f)
        else ui.share(context,listOf(f),true)
    }
    val queue=ui.screen==Screen.QUEUE
    // Both the anchored menu and the multi-selection sheet use the same
    // permission checks, task submission and irreversible-action confirmations.
    @Composable fun FileCommands(list:List<FileEntry>,dismiss:()->Unit){
        val single=list.singleOrNull()
        fun action(run:()->Unit){dismiss();run()}
        @Composable fun command(code:String,title:String,detail:String="",danger:Boolean=false,
                                enabled:Boolean=true,execute:()->Unit){
            val ink=if(!enabled)Palette.Muted.copy(alpha=.45f) else if(danger)Palette.Red else Palette.Ink
            DropdownMenuItem(
                text={Column { Text(title,color=ink,fontSize=15.sp)
                    if(detail.isNotEmpty())Text(detail,color=Palette.Muted,fontSize=12.sp) }},
                leadingIcon={Symbol(code,size=20,color=ink)},enabled=enabled,onClick=execute)
        }
        @Composable fun importCommand(){
            ImportAction(ui,list){enabled,start->
                command(Glyph.Import,"导入到工作区",enabled=enabled){action(start)}
            }
        }
        if(single==null)importCommand()
        if(single!=null){
            command(Glyph.View,"打开"){action{ui.leaveSelection();open(single)}}
            if(!single.isDirectory){
                // A scoped search retains its parent but still needs the location command.
                if(ui.screen in listOf(Screen.HOME,Screen.CATEGORY,Screen.SEARCH,Screen.QUEUE)){
                    command(Glyph.Folder,"打开文件目录"){action{ui.locate(single.id)}}
                }
                if(!queue)importCommand()
                command(Glyph.Share,"分享"){action{ui.share(context,list)}}
                if(queue)importCommand()
                if(!queue){
                    command(Glyph.Edit,"编辑",enabled=single.canWrite){action{ui.leaveSelection();ui.editing=single}}
                    command(Glyph.Queue,"暂存"){action{ui.enqueue(list)}}
                    command(Glyph.Open,"打开方式"){action{ui.share(context,list,true)}}
                    if(single.isArchive()){
                        command(Glyph.Zip,"解压"){action{ui.submit(TaskKind.UNZIP,listOf(single.id),single.parentId)}}
                        command(Glyph.Zip,"解压到…"){action{ui.archiveNames=emptyMap();ui.beginTarget(TaskKind.UNZIP)}}
                    }
                }
            }else {
                command(Glyph.Add,"在新标签页打开"){action{ui.addTab(single,true)}}
                if(app.repo.internal(single.id))command("\uE838",if(single.id in ui.favorites)"取消收藏" else "添加到收藏夹"){action{ui.pin(single.id)}}
            }

        }
        command(Glyph.Info,"详情"){dismiss();sheet="detail"}
        if(queue)command(Glyph.Close,"移除","保留原文件"){action{ui.runIo{list.forEach{app.catalog.removeQueue(it.id)}}}}
        else {
            command(Glyph.Copy,"复制"){action{ui.copy(list)}}
            command(Glyph.Move,"移动",enabled=list.all{it.canWrite}){action{ui.beginTarget(TaskKind.MOVE)}}
            command(Glyph.Edit,if(single!=null)"重命名" else "批量重命名",enabled=list.all{it.canWrite}){if(single!=null){dismiss();sheet="rename"} else action{ui.go(Screen.BATCH)}}
            command(Glyph.Zip,"压缩为 ZIP"){action{ui.go(Screen.ZIP)}}
            command(Glyph.Trash,"删除",danger=true,enabled=list.all{it.canWrite}){action{
                val external=list.count{app.repo.removable(it.id)}
                val message=if(external==0)"将 ${list.size} 项移入回收站？" else "内部 ${list.size-external} 项移入回收站，外部 $external 项将永久删除，无法撤销。"
                showConfirm(message){ui.submit(TaskKind.TRASH,list.map{it.id})}
            }}
        }
    }
    @Composable fun EntryMenu(file:FileEntry){
        // A refreshed/replaced row cannot inherit a popup or the action list of its predecessor.
        var expanded by remember(ui.pageKey,file){mutableStateOf(false)}
        Box {
            GlyphButton(Glyph.More,"${file.name}的操作"){ui.actionFiles=listOf(file);expanded=true}
            DropdownMenu(expanded,{expanded=false},modifier=Modifier.width(228.dp),
                shape=androidx.compose.foundation.shape.RoundedCornerShape(16.dp),containerColor=Palette.Canvas){
                FileCommands(listOf(file)){expanded=false}
            }
        }
    }
    var pageMenu by remember(ui.pageKey,ui.selecting,ui.target){mutableStateOf(false)}
    val normal=ui.target==null && ui.showsTabs
    val picker=ui.screen==Screen.FOLDERS && ui.parent==null
    val selection=remember(ui.files, ui.selected) { ui.selection() }
    var now by remember {mutableLongStateOf(System.currentTimeMillis())}
    LaunchedEffect(ui.remaining){
        while(ui.remaining>0){
            now=System.currentTimeMillis()
            if(now>=ui.remaining){ui.refresh();break}
            delay(1000)
        }
    }
    val title=when {
        ui.selecting -> "已选 ${ui.selected.size} 项"
        // Remove the animated label itself on tabbed routes, including behind overlays.
        ui.showsTabs -> null
        ui.screen==Screen.SETTINGS -> ui.setting.ifEmpty{"设置"}
        else->ui.screen.title
    }
    Palette.dark=when(ui.theme){1->false;2->true;else->isSystemInDarkTheme()}
    val darkBars=Palette.dark
    val hostView=androidx.compose.ui.platform.LocalView.current
    SideEffect {
        (context as? android.app.Activity)?.window?.let{window->
            val controller=androidx.core.view.WindowCompat.getInsetsController(window,hostView)
            controller.isAppearanceLightStatusBars=!darkBars
            controller.isAppearanceLightNavigationBars=!darkBars
        }
    }
    // Child handlers (archive folders, preview, modal drawer) take precedence.
    val gesture = backGesture(
        enabled=!ui.workspaceHome || ui.selecting || drawer.isOpen || ui.target!=null,
        animate=!drawer.isOpen && !busy && !ui.selecting
    ) {
        when {
            drawer.isOpen -> scope.launch { drawer.close() }
            busy -> ui.notice="任务进行中"
            ui.target!=null -> ui.cancelTarget()
            else -> ui.back()
        }
    }
    FmTheme {
        // Edge-to-edge insets must also paint behind transparent system bars.
        ModalNavigationDrawer(modifier=Modifier.fillMaxSize().background(Palette.Canvas),drawerContent={Drawer(ui){scope.launch{drawer.close()}}},drawerState=drawer,gesturesEnabled=drawer.isOpen || (normal && !ui.selecting && !busy)){
            Scaffold(containerColor=Palette.Canvas,snackbarHost={SnackbarHost(snackbar)},modifier=Modifier.fillMaxSize().drawWithContent {
                    drawContent()
                    if(pageMenu && ui.screen==Screen.HOME) drawRect(Color(0xFF101929).copy(alpha=.44f))
                }.safeDrawingPadding().imePadding(),
                topBar={
                    if(ui.screen !in listOf(Screen.SETUP,Screen.PREVIEW,Screen.ARCHIVE) && (ui.screen!=Screen.SEARCH || ui.selecting)) {
                        // The theme itself is already animated. Only interpolate selection here
                        // to avoid a second animation lagging behind the window background.
                        val selectedTint by animateFloatAsState(if(ui.selecting)1f else 0f,Motion.time(),label="多选栏")
                        val bar=androidx.compose.ui.graphics.lerp(Palette.Canvas,Palette.Pale,selectedTint)
                        Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.fillMaxWidth().heightIn(min=56.dp).background(bar).padding(horizontal=4.dp)){
                            when{
                                ui.target!=null->GlyphButton(Glyph.Back,"取消选择位置"){ui.cancelTarget()}
                                ui.selecting->GlyphButton(Glyph.Close,"取消选择"){ui.leaveSelection()}
                                picker->GlyphButton(Glyph.Back,"返回"){ui.back()}
                                normal->GlyphButton("\uE5D2","侧栏"){scope.launch{drawer.open()}}
                                !busy->GlyphButton(Glyph.Back,"返回"){ui.back()}
                            }
                            if(title==null) Spacer(Modifier.weight(1f))
                            else Box(Modifier.weight(1f).padding(start=8.dp)){
                                MovingLabel(title){Text(it,fontSize=21.sp,lineHeight=30.sp,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.MiddleEllipsis)}
                            }
                            if(ui.selecting){
                                if(ui.screen !in listOf(Screen.HOME,Screen.CATEGORY))Checkbox(ui.files.isNotEmpty()&&selection.size==ui.files.size,{ui.selected=if(it)ui.files.map{it.id}.toSet() else emptySet()},modifier=Modifier.testTag("select-all"),enabled=!ui.loading)
                            } else if(normal){
                                if(!picker && ui.copied.isNotEmpty()){
                                    TextButton({ui.requestImport(paste=true)},enabled=ui.canPaste,modifier=Modifier.testTag("paste-action")){
                                        Text("粘贴 (${ui.copied.size})",maxLines=1)
                                    }
                                } else if(ui.inWorkspace && (!ui.workspaceHome || ui.files.isNotEmpty())){
                                    TextButton({ui.requestImport()},Modifier.testTag("workspace-import")){Text("导入")}
                                }
                                if(!picker)GlyphButton(Glyph.Search,"搜索文件"){ui.go(Screen.SEARCH)}
                                BrowserMenu(ui,pageMenu,{pageMenu=it}){sheet=it}
                            } else if(queue){
                                if(ui.remaining>0)Text("%02d:%02d".format((ui.remaining-now).coerceAtLeast(0)/60000,(ui.remaining-now).coerceAtLeast(0)/1000%60),color=Palette.Blue)
                                GlyphButton(Glyph.More,"暂存设置"){ui.go(Screen.SETTINGS);ui.setting="文件暂存区"}
                            }
                        }
                    }
                },
                bottomBar={
                    androidx.compose.animation.AnimatedVisibility(ui.selecting,enter=Motion.rise,exit=Motion.fall){
                    Row(Modifier.fillMaxWidth().heightIn(min=64.dp).background(Palette.High)) {
                        @Composable fun button(code:String,label:String,enabled:Boolean=selection.isNotEmpty(),click:()->Unit) {
                            Column(Modifier.weight(1f).clickable(enabled=enabled,onClick=click).padding(vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally){
                                val color=if(enabled)Palette.Blue else Palette.Muted.copy(alpha=.45f)
                                Symbol(code,color=color);Text(label,fontSize=12.sp,color=color)
                            }
                        }
                        if(!queue)button(Glyph.Queue,"暂存",selection.any{!it.isDirectory}){
                            val byId = selection.associateBy { it.id }
                            ui.enqueue(ui.selected.mapNotNull(byId::get))
                        }
                        button(Glyph.Share,"分享",selection.any{!it.isDirectory}){ui.share(context,selection)}
                        if(queue){
                            ImportAction(ui,selection){enabled,start->button(Glyph.Import,"导入到工作区",enabled,start)}
                            button(Glyph.Close,"移除"){ui.runIo{selection.forEach{app.catalog.removeQueue(it.id)}};ui.leaveSelection()}
                        }
                        else {
                            button(Glyph.Copy,"复制"){ui.copy(selection)}
                            button(Glyph.Move,"移动",selection.isNotEmpty()&&selection.all{it.canWrite}){ui.actionFiles=selection;ui.beginTarget(TaskKind.MOVE)}
                            button(Glyph.More,"更多"){menu(selection)}
                        }
                    }}
                    if(!ui.selecting && ui.target!=null){
                        val kind=ui.target!!
                        BottomActions(confirm="${taskLabel(kind)}到此处",enabled=!ui.loading&&ui.parent!=null&&ui.screen==Screen.FOLDERS&&ui.crumbs.lastOrNull()?.let{it.id==ui.parent && it.canWrite}==true,
                            onCancel={ui.cancelTarget()},onConfirm=ui::confirmTarget)
                    } else if(!ui.selecting && ui.screen==Screen.TRASH && ui.trashTrail.isEmpty())TextButton({showConfirm("永久删除 ${ui.trash.size} 项，共 ${fileSize(ui.trash.sumOf{it.size})}？无法撤销。"){ui.submit(TaskKind.DELETE,ui.trash.map{it.id})}},Modifier.padding(16.dp).fillMaxWidth().heightIn(min=48.dp),colors=ButtonDefaults.textButtonColors(containerColor=Palette.Alert),enabled=ui.trash.isNotEmpty()){Text("清空回收站",color=Palette.Red)}
                }
            ){insets->
                val route=when(ui.screen){
                    Screen.HOME,Screen.CATEGORY,Screen.FOLDERS -> "browse"
                    Screen.SETTINGS -> "settings:"+ui.setting
                    else -> ui.screen.name
                }
                Box(Modifier.padding(insets).fillMaxSize().then(gesture).travel(route,ui.navigatingBack,ui.screen==Screen.PREVIEW)){
                    when(ui.screen){
                        Screen.SETUP->Welcome(ui,requestStorage,tree,notify)
                        Screen.SETTINGS,Screen.STORAGE->Preferences(ui,requestStorage,tree,notify){excludeMonitor=it;pickMonitor=true}
                        Screen.MISSING->InfoCard("无法打开原文件",ui.missingName+" · "+ui.missingReason,warning=true)
                        Screen.TRASH->TrashScreen(ui){entry,permanent->if(permanent)showConfirm("永久删除 1 项「${entry.name}」，共 ${fileSize(entry.size)}？此操作无法撤销。"){ui.submit(TaskKind.DELETE,listOf(entry.id))} else ui.submit(TaskKind.RESTORE,listOf(entry.id))}
                        Screen.TASKS->TasksScreen(ui,tasks.filter{it.status!=TaskStatus.COMPLETED})
                        Screen.PREVIEW->ui.focus?.let{PreviewScreen(ui,it,ui.restrictedPreview)}
                        Screen.DETAILS->ui.focus?.let{DetailSheet(ui,listOf(it),ui::back)}
                        Screen.ARCHIVE->ui.focus?.let{ArchiveBrowser(ui,it)}
                        Screen.BATCH,Screen.ZIP->BatchScreen(ui,ui.actionFiles)
                        else->Browser(ui,::open,{EntryMenu(it)},{sheet="filters"},requestStorage,tree)
                    }
                    androidx.compose.animation.AnimatedVisibility(normal && ui.slots.isNotEmpty() && !ui.selecting,
                        enter=scaleIn(Motion.time(Motion.Medium,Motion.emphasized),initialScale=.88f)+fadeIn(Motion.time()),
                        exit=scaleOut(Motion.time(Motion.Fast),targetScale=.88f)+fadeOut(Motion.time(Motion.Fast))){FloatingStage(ui)}
                }
            }
        }
        if(sheet=="detail")DetailSheet(ui,ui.actionFiles){sheet=null}
        else if(sheet in listOf("newFolder","newText","rename")){
            val mode=requireNotNull(sheet)
            ActionDialog({sheet=null}){
                Text(when(mode){"rename"->"重命名";"newFolder"->"新建文件夹";else->"新建空文件"},fontSize=18.sp,fontWeight=FontWeight.Medium)
                NameSheet(ui,mode,ui.actionFiles.firstOrNull()){sheet=null}
            }
        }
        else if(sheet=="filters")FilterPanel(ui,{sheet=null}){sheet=it}
        else if(sheet!=null)ModalBottomSheet(onDismissRequest={sheet=null},containerColor=Palette.Canvas,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                fun action(run:()->Unit){sheet=null;run()}
                when(sheet){
                    "sort"->SortSheet(ui){sheet=null}
                    "类型","大小","时间"->Column(Modifier.testTag("filters")){FilterSheet(ui,requireNotNull(sheet)){sheet=null}}
                    "file"->{
                        val title=ui.actionFiles.singleOrNull()?.name ?: if(ui.actionFiles.any{
                            !it.isDirectory && !app.repo.isWorkspace(it.id)
                        })"更多操作" else "已选 ${ui.actionFiles.size} 项"
                        Text(title,fontWeight=FontWeight.Medium)
                        FileCommands(ui.actionFiles){sheet=null}
                    }
                }
            }
        }
        WorkspaceDialogs(ui,tree)
        ui.editing?.let { file -> EditorHost(ui,file){ui.editing=null;ui.refresh()} }
        if(pickMonitor)DirectoryPicker(ui,if(excludeMonitor)"排除监测目录" else "选择下载监测目录",false,onDismiss={pickMonitor=false},onGrant=tree){id->
            pickMonitor=false
            if(app.repo.internal(id)){
                val excluded=ui.prefs.getStringSet("excluded",emptySet()).orEmpty()
                if(excludeMonitor)ui.prefs.edit().putStringSet("excluded",excluded+id).apply()
                else {
                    ui.monitorIds=ui.monitorIds+id
                    ui.prefs.edit().putStringSet("monitor_ids",ui.monitorIds).putStringSet("excluded",excluded-id).apply()
                }
                ui.resumeMonitor()
            }else ui.notice="仅支持内部存储"
        }
        if(ui.lowSpace && ui.workspaceHome)AlertDialog(onDismissRequest={ui.lowSpace=false},
            title={Text("手机存储空间不足")},text={Text("回收站占用 ${fileSize(ui.trash.sumOf{it.size})}，可以查看并手动清理。")},
            confirmButton={TextButton({ui.lowSpace=false;ui.go(Screen.TRASH)}){Text("查看回收站")}},
            dismissButton={TextButton({ui.lowSpace=false}){Text("暂不处理")}})
        val prompt=ui.ask
        if(confirm!=null || prompt!=null){
            val message=confirm?:prompt!!.first
            val destructive=message.contains("永久删除") || message.contains("无法撤销")
            val dismiss={confirm=null;ui.ask=null}
            val run=if(confirm!=null)confirmAction else prompt!!.second
            ActionDialog(dismiss){
                Text(if(destructive)"永久删除？" else "确认操作",fontSize=18.sp,fontWeight=FontWeight.Medium)
                Text(message,fontSize=14.sp,color=Palette.Muted)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                    TextButton(dismiss){Text("取消")}
                    Button({dismiss();run()},Modifier.heightIn(min=48.dp),colors=ButtonDefaults.buttonColors(containerColor=if(destructive)Palette.Red else Palette.Blue)){Text("继续")}
                }
            }
        }
        if(ui.ask==null)issue?.let{ProblemDialog(ui,it)}
        conflict?.let {c->ConflictSheet(ui,c)}
    }
}
@Composable internal fun Breadcrumb(crumbs:List<FileEntry>,onClick:(String?)->Unit) {
    val scroll=rememberScrollState()
    LaunchedEffect(crumbs,scroll.maxValue){scroll.animateScrollTo(scroll.maxValue,Motion.time(Motion.Medium))}
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).background(Palette.Soft).horizontalScroll(scroll).padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
        crumbs.forEachIndexed {index,f->
            if(index>0)Symbol(Glyph.Chevron,size=16,color=Palette.Blue)
            Text(f.name,Modifier.clickable(enabled=index!=crumbs.lastIndex){onClick(f.id)}.padding(horizontal=4.dp,vertical=12.dp),
                fontSize=14.sp,lineHeight=20.sp,color=Palette.Blue,fontWeight=FontWeight.Medium)
        }
    }
}




internal class FmUiViewModel(app:FmApplication):ViewModel() {
    val ui=UiController(app,viewModelScope)
}
/** Restrict system tree discovery to local providers to preserve offline-only file management. */
internal class LocalTreePicker:ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(context:Context,input:Uri?):Intent = super.createIntent(context,input).putExtra(Intent.EXTRA_LOCAL_ONLY,true)
}
