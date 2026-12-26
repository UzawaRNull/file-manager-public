@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,androidx.compose.foundation.ExperimentalFoundationApi::class)
package dev.filemanager.downloadprobe.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
import dev.filemanager.downloadprobe.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.pager.*
import kotlinx.coroutines.launch

@Composable internal fun Tabs(ui:UiController) {
    val scroll=rememberScrollState()
    // Retain a closing tab only while its width collapses. Resolve every
    // action by the current key, never by the index of a retiring element.
    val initial=remember { ui.tabs.map { it.key }.toSet() }
    var displayed by remember { mutableStateOf(ui.tabs) }
    LaunchedEffect(ui.tabs) {
        val open=ui.tabs
        val next=open.toMutableList()
        displayed.forEachIndexed { i,old ->
            if (open.none { it.key == old.key }) next.add(i.coerceAtMost(next.size),old)
        }
        displayed=next
    }
    val active=ui.tabs.indexOfFirst{it.key==ui.active}
    // Reserve four full-width characters and the close target at larger system font scales.
    val tabWidth=with(LocalDensity.current){maxOf(126.dp, 14.sp.toDp()*4 + 60.dp)}
    val width=with(LocalDensity.current){tabWidth.roundToPx()}
    val offset by animateDpAsState(if(active<0) 11.dp else 86.dp+tabWidth*active,Motion.time(),label="标签指示器")
    val barWidth by animateDpAsState(if(active<0) 64.dp else tabWidth,Motion.time(),label="标签宽度")
    LaunchedEffect(active,scroll.maxValue){scroll.animateScrollTo(if(active<0)0 else (active*width).coerceAtMost(scroll.maxValue))}
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.weight(1f).horizontalScroll(scroll)) {
        Row {
            TextButton(enabled=ui.target==null || ui.canUseWorkspaceTarget(),
                onClick={ui.workspace(root=ui.inWorkspace)},contentPadding=PaddingValues(0.dp),modifier=Modifier.testTag("workspace-tab").width(86.dp).height(48.dp)){
                Text("工作区",maxLines=1,fontSize=14.sp,fontWeight=FontWeight.Medium,color=if(ui.inWorkspace && active<0)Palette.Blue else Palette.Muted)
            }
            displayed.forEach { tab->key(tab.key){
                val i=ui.tabs.indexOfFirst { it.key==tab.key }
                val visible=remember { MutableTransitionState(tab.key in initial) }
                visible.targetState=i>=0
                var delta by remember { mutableFloatStateOf(0f) }
                var dragging by remember { mutableStateOf(false) }
                val shift by animateFloatAsState(delta,if(dragging)snap() else Motion.time(),label="拖动标签")
                if(i<0 && !visible.currentState && visible.isIdle) LaunchedEffect(tab.key) {
                    displayed=displayed.filterNot { it.key==tab.key }
                }
                AnimatedVisibility(visible,Modifier.zIndex(if(dragging)1f else 0f).graphicsLayer{translationX=shift},
                    enter=expandHorizontally(Motion.time(Motion.Medium),Alignment.Start)+fadeIn(Motion.time()),
                    exit=shrinkHorizontally(Motion.time(),Alignment.Start)+fadeOut(Motion.time(Motion.Fast))) {
                Box(Modifier.background(if(dragging)Palette.High else Palette.Canvas)) {
                    Row(Modifier.width(tabWidth).height(48.dp).testTag(if(tab.kind==TabKind.RECENT && i>=0)"recent-tab" else "folder-tab-$i").clickable(enabled=i>=0){ui.tab(tab)}
                        .pointerInput(tab,i,ui.target,width){
                            if (i<0 || ui.target!=null)return@pointerInput
                            detectDragGesturesAfterLongPress(onDragStart={delta=0f;dragging=true},
                                onDragCancel={dragging=false;delta=0f},onDragEnd={
                                dragging=false
                                ui.reorderTab(tab.key,kotlin.math.round(delta/width).toInt())
                                delta=0f
                            }){change,amount->change.consume();delta+=amount.x}
                        },verticalAlignment=Alignment.CenterVertically){
                        Text(tab.name,Modifier.weight(1f).padding(start=6.dp),fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=if(i==active)Palette.Blue else Palette.Muted)
                        if(ui.target==null && i>=0) {
                            // Cancel a pending close when a long press becomes a drag.
                            IconButton(enabled=!dragging,onClick={
                                ui.tabs.indexOfFirst{it.key==tab.key}.takeIf{it>=0}?.let(ui::close)
                            },modifier=Modifier.size(48.dp)){
                                Symbol(Glyph.Close,label="关闭${tab.name}",size=18,color=Palette.Muted)
                            }
                        }
                    }
                }
            }}}
        }
        Spacer(Modifier.align(Alignment.BottomStart).offset { androidx.compose.ui.unit.IntOffset(offset.roundToPx(),0) }.width(barWidth).height(3.dp).background(Palette.Blue,RoundedCornerShape(2.dp)))
        }
        if(ui.target==null)GlyphButton(Glyph.Add,"新建标签页"){ui.landing()}
    }
    HorizontalDivider(color=Palette.Line)
}

@Composable private fun Favorites(ui:UiController,close:()->Unit) {
    Text("收藏夹", Modifier.padding(horizontal=16.dp,vertical=8.dp),
        color=Palette.Blue,fontSize=14.sp,fontWeight=FontWeight.Medium)
    if(ui.favorites.isNotEmpty()){
        val entries by produceState<Map<String,FileEntry?>>(emptyMap(),ui.favorites,ui.roots,ui.screen){
            value=withContext(Dispatchers.IO){ui.favorites.associateWith{id->runCatching{ui.app.repo.stat(id)?.takeIf{it.isDirectory}}.getOrNull()}}
        }
        val clipboard=LocalContext.current.getSystemService(android.content.ClipboardManager::class.java)
        var edit by remember{mutableStateOf<String?>(null)}
        var version by remember{mutableIntStateOf(0)}
        val labels=remember(ui.favorites,entries,version){ui.favorites.associateWith{id->
            ui.prefs.getString("alias:$id",null) ?: entries[id]?.name ?: shortPath(id)
        }}
        ui.favorites.forEachIndexed {i,id->key(id){
            val entry=entries[id]
            var menu by remember{mutableStateOf(false)}
            Row(Modifier.fillMaxWidth().heightIn(min=56.dp),verticalAlignment=Alignment.CenterVertically){
                var offset by remember{mutableFloatStateOf(0f)}
                Box(Modifier.size(48.dp,56.dp).testTag("favorite-drag-$i")
                    .graphicsLayer{translationY=offset}
                    .pointerInput(ui.favorites){
                        detectDragGestures(onDragStart={offset=0f},onDragCancel={offset=0f},onDragEnd={
                            val to=(i+kotlin.math.round(offset/size.height).toInt()).coerceIn(ui.favorites.indices)
                            offset=0f
                            if(i!=to)ui.reorderFavorite(i,to)
                        }){p,d->p.consume();offset+=d.y}
                    },contentAlignment=Alignment.Center) {
                    Symbol("\uE945",label="拖动排序",color=Palette.Blue)
                }
                Column(Modifier.weight(1f).clickable(enabled=entry!=null){entry?.let{ui.addTab(it)};close()}
                    .padding(horizontal=8.dp,vertical=14.dp)){
                    Text(labels.getValue(id),maxLines=1,overflow=TextOverflow.Ellipsis,color=if(entry==null)Palette.Muted else LocalContentColor.current)
                    if(entry==null || labels.values.count{it==labels[id]}>1)Text(if(entry==null)"不可用" else shortPath(id),fontSize=12.sp,color=Palette.Muted)
                }
                Box{
                    GlyphButton(Glyph.More,"收藏操作"){menu=true}
                    if(menu)ModalBottomSheet(onDismissRequest={menu=false},containerColor=Palette.Canvas){
                        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal=16.dp)){
                            Text(labels.getValue(id),fontWeight=FontWeight.Medium,fontSize=18.sp)
                            ActionRow(Glyph.Folder,"在新标签页打开",enabled=entry!=null){menu=false;entry?.let{ui.addTab(it,true)};close()}
                            ActionRow(Glyph.Edit,"设置别名"){menu=false;edit=id}
                            ActionRow(Glyph.Copy,"复制路径"){
                                menu=false
                                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("路径",Uri.decode(id).removePrefix("file://")))
                            }
                            ActionRow(Glyph.Close,"移除收藏",danger=true){menu=false;ui.pin(id)}
                        }
                    }
                }
            }
        }}
        edit?.let{id->
            var alias by remember(id){mutableStateOf(labels[id].orEmpty())}
            fun save(value:String?){ui.prefs.edit().putString("alias:$id",value).apply();version++;edit=null}
            AlertDialog(onDismissRequest={edit=null},title={Text("设置别名")},text={OutlinedTextField(alias,{alias=it},singleLine=true)},
                dismissButton={Row{TextButton({save(null)}){Text("恢复原名")};TextButton({edit=null}){Text("取消")}}},confirmButton={TextButton({save(alias.trim())},enabled=alias.isNotBlank()){Text("保存")}})
        }
    }
    else Text("暂无收藏",Modifier.padding(16.dp),fontSize=14.sp,color=Palette.Muted)
}
internal fun shortPath(id:String?)=id.orEmpty().let { if ('%' in it) Uri.decode(it) else it }.substringAfterLast("/document/").removePrefix("file://").split('/').takeLast(2).joinToString(" / ")

@Composable internal fun Drawer(ui:UiController,close:()->Unit) {
    var categories by remember { mutableStateOf(true) }
    val counts = ui.counts
    ModalDrawerSheet(drawerShape=RoundedCornerShape(topEnd=20.dp,bottomEnd=20.dp),drawerContainerColor=Palette.Canvas,modifier=Modifier.width(316.dp).testTag("navigation-drawer")) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal=8.dp)) {
            Text(stringResource(R.string.app_name),Modifier.padding(16.dp),fontSize=21.sp,fontWeight=FontWeight.Medium)
            @Composable fun item(name:String,icon:String,detail:String="",selected:Boolean=false,modifier:Modifier=Modifier,click:()->Unit) {
                val bg by animateColorAsState(if(selected)Palette.Pale else Palette.Canvas,Motion.time(),label="侧栏选中")
                Row(modifier.fillMaxWidth().heightIn(min=48.dp).clip(RoundedCornerShape(24.dp)).background(bg)
                    .clickable{click()}.padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
                    Symbol(icon);Text(name,Modifier.weight(1f).padding(start=20.dp),fontSize=15.sp);Text(detail,fontSize=13.sp,color=Palette.Muted)
                }
            }
            item("最近文件",Glyph.Recent,selected=ui.screen==Screen.HOME,modifier=Modifier.testTag("drawer-recent")){ui.openRecent();close()}
            item("回收站",Glyph.Trash,fileSize(ui.trash.sumOf{it.size})){ui.go(Screen.TRASH);close()}
            item("文件分类",if(categories)"\uE5CE" else "\uE5CF"){categories=!categories}
            androidx.compose.animation.AnimatedVisibility(categories,enter=expandVertically(Motion.time())+fadeIn(Motion.time()),exit=shrinkVertically(Motion.time())+fadeOut(Motion.time())){
                Column { Discovery.categories.forEachIndexed{i,type->
                item(type,listOf(Glyph.Document,Glyph.Image,Glyph.Video,"\uE405",Glyph.Zip,"\uE859")[i],if(ui.counting)"…" else (counts[type]?:0).toString(),selected=ui.screen==Screen.CATEGORY && ui.category==type){
                    ui.addTab(FileEntry("category:$type",type,null,"",0,0,false,false));close()
                }
            }}}
            Favorites(ui,close)
            item("设置",Glyph.Settings){ui.go(Screen.SETTINGS);close()}
        }
    }
}

// The pinned Compose BOM still marks sharedBounds experimental. Keep it local to the two file layouts.
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable internal fun Browser(ui:UiController,open:(FileEntry)->Unit,menu:@Composable (FileEntry)->Unit,filter:()->Unit,grant:()->Unit,tree:()->Unit) {
    val state=ui.positions.getOrPut(ui.pageKey){androidx.compose.foundation.lazy.LazyListState()}
    val context=LocalContext.current
    val home=ui.screen==Screen.HOME
    val category=ui.screen==Screen.CATEGORY
    val queue=ui.screen==Screen.QUEUE
    val folder=ui.screen==Screen.FOLDERS
    fun openEntry(f:FileEntry){if(ui.target==null || f.isDirectory)open(f)}
    fun selectEntry(f:FileEntry){if(ui.target==null)ui.toggle(f)}
    val page = ui.page
    val ambiguousNames = page.ambiguous
    val prefix = "${ui.active}:"
    val expanded = remember(ui.expanded.toMap(), prefix) {
        ui.expanded.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.removePrefix(prefix) }
    }
    val gridMode = ui.grid
    val grouped = key(page, gridMode, prefix) {
        val base = if (gridMode) page.gridDefaults else page.defaults
        val cached = page.layout?.takeIf { page.expansion == expanded && page.grid == gridMode }
        produceState(cached ?: base, expanded) {
            if (expanded.isEmpty()) value = base
            else if (cached == null) {
                val rows = withContext(Dispatchers.Default) {
                    page.rows(gridMode, expanded)
                }
                page.layout = rows
                page.expansion = expanded
                page.grid = gridMode
                value = rows
            }
        }
    }
    val files = ui.files
    val drag = if (home || category) grouped.value.drag else key(ui.pageKey, gridMode) {
        produceState(DragRows.Empty, files) {
            value = DragRows.Empty
            value = withContext(Dispatchers.Default) {
                DragRows(files.map { it.id }.chunked(if (gridMode) 3 else 1))
            }
        }.value
    }
    LaunchedEffect(ui.files,ui.highlight,ui.grid) {
        val id=ui.highlight ?: return@LaunchedEffect
        val at=ui.files.indexOfFirst{it.id==id}
        if(at>=0){
            withFrameNanos{}
            state.scrollToItem(if(ui.grid)at/3 else at,-state.layoutInfo.viewportSize.height/2)
            delay(3000);if(ui.highlight==id)ui.highlight=null
        }
    }
    Column {
        if(ui.showsTabs)Tabs(ui)
        if(folder && ui.parent!=null && ui.parent!=ui.app.repo.workspaceId)Breadcrumb(ui.crumbs){id->ui.crumbs.firstOrNull{it.id==id}?.let(ui::folder) ?: ui.go(Screen.FOLDERS,null)}
        if(folder && ui.parent==null){
            LazyColumn(Modifier.fillMaxSize()){
                item { LocationChoices(ui, tree) { ui.addTab(it) } }
            }
            return@Column
        }
        if(ui.screen==Screen.SEARCH && !ui.selecting){
            Column(Modifier.padding(horizontal=16.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                val searchShown=remember { MutableTransitionState(false).apply { targetState=true } }
                androidx.compose.animation.AnimatedVisibility(searchShown,
                    enter=expandHorizontally(Motion.time(Motion.Standard),Alignment.End)+fadeIn(Motion.time()),
                    exit=shrinkHorizontally(Motion.time(),Alignment.End)+fadeOut(Motion.time(Motion.Fast))) {
                    SearchField(ui.query,{ui.searchChanged();ui.query=it},ui::back)
                }
                var choosing by remember { mutableStateOf(false) }
                val global=if(ui.parent?.let(ui.app.repo::internal)==false && !ui.app.repo.isWorkspace(ui.parent))"本设备全部" else "全部可访问存储"
                val local=ui.scopeType.ifEmpty{"当前文件夹"}
                val canSwitch=ui.parent!=null || ui.scopeType.isNotEmpty()
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        Row(Modifier.fillMaxWidth().heightIn(min=48.dp)
                            .clickable(enabled=canSwitch){choosing=true}
                            .semantics { contentDescription="搜索范围" },
                            verticalAlignment=Alignment.CenterVertically) {
                            Symbol(Glyph.Search,size=20,color=Palette.Blue)
                            Box(Modifier.weight(1f).padding(horizontal=16.dp)){
                                MovingLabel(if(ui.localSearch)local else global){ Text(it,fontSize=15.sp) }
                            }
                            if(canSwitch)Symbol(if(choosing)"\uE5CE" else "\uE5CF",size=20,color=Palette.Blue)
                        }
                        DropdownMenu(choosing,{choosing=false}){
                            listOf(global,local).forEachIndexed { i,label ->
                                DropdownMenuItem({Text(label)},{
                                    choosing=false
                                    if(ui.localSearch!=(i==1)){ui.localSearch=i==1;ui.refresh()}
                                })
                            }
                        }
                    }
                    val active=ui.formats.isNotEmpty() || ui.minBytes!=null || ui.maxBytes!=null ||
                        ui.from!=null || ui.until!=null
                    IconButton(filter,Modifier.size(48.dp).semantics {
                        stateDescription=if(active)"已筛选" else "未筛选"
                    }) {
                        Box(Modifier.size(40.dp).background(if(active)Palette.Blue else Palette.Pale,
                            androidx.compose.foundation.shape.CircleShape),contentAlignment=Alignment.Center) {
                            OutlineGlyph(R.drawable.fm_filter,Modifier.size(17.dp,16.dp),
                                if(active)Palette.OnBlue else Palette.Blue,"筛选")
                        }
                    }
                }
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("显示隐藏文件",Modifier.weight(1f),fontSize=14.sp)
                    Switch(ui.hidden,ui::changeHidden)
                }
                if(!ui.searchEmpty)Section("${ui.files.size} 个结果")
            }
        }
        if(queue)Row(Modifier.fillMaxWidth().heightIn(min=52.dp).background(Palette.Soft).padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically){
            Text("${ui.files.size} / 20 有效    ·    ${ui.slots.count{!it.available}} 失效",Modifier.weight(1f),fontSize=13.sp)
            TextButton({
                val valid=ui.files
                if(ui.slots.any{!it.available})ui.ask="部分文件失效，仅分享 ${valid.size} 项有效文件？" to {ui.share(context,valid)}
                else ui.share(context,valid)
            },enabled=ui.files.isNotEmpty()){Text("全部分享")}
            TextButton({ui.ask="清空暂存区？原文件将保留。" to {ui.runIo{ui.app.catalog.clearQueue()}}},enabled=ui.slots.isNotEmpty()){Text("清空")}
        }
        LaunchedEffect(home, ui.pendingFiles, ui.selecting, state) {
            if (home && ui.pendingFiles != null && !ui.selecting) {
                snapshotFlow { state.canScrollBackward }.collect { if (!it) ui.acceptPending() }
            }
        }
        if(home && ui.pendingFiles!=null && !ui.selecting){
            TextButton({ui.acceptPending()},Modifier.fillMaxWidth()){Text("有新文件 ↑")}
        }
        if(ui.screen==Screen.SEARCH && ui.searchEmpty && ui.prefs.getBoolean("history",true) && ui.queryHistory.isNotEmpty()){
            LazyColumn {
                item{Section("搜索历史")}
                items(ui.queryHistory,key={it}) { term ->
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)){ActionRow(Glyph.Recent,term){ui.searchChanged();ui.query=term}}
                        GlyphButton(Glyph.Close,"移除搜索记录 $term"){ui.removeQuery(term)}
                    }
                }
            }
            return@Column
        }
        if(ui.loading && ui.files.isEmpty())LinearProgressIndicator(Modifier.fillMaxWidth())
        if(ui.error!=null)ActionRow(Glyph.Restore,"重试",ui.error.orEmpty()){ui.verifyFiles()}
        if(!ui.loading && ui.error==null && ui.files.isEmpty() && (!queue||ui.slots.isEmpty())){
            if(ui.emptyWorkspaceHome){
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                    EmptyCard("工作区为空","")
                    Primary("导入文件",Modifier.widthIn(min=140.dp)){ui.requestImport()}
                    Spacer(Modifier.height(48.dp))
                }
                return@Column
            }
            if(folder){
                Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){EmptyCard("空文件夹","")}
                return@Column
            }
            EmptyCard(if(ui.screen==Screen.SEARCH) (if(ui.searchEmpty)"输入文件名或选择筛选条件" else "没有匹配的文件或文件夹") else if(home&&ui.roots.isEmpty())"尚未授权" else if(queue)"暂存区是空的" else if(home)"还没有最近文件" else "暂无文件",if(home&&ui.roots.isEmpty()) "授权后可浏览文件，下载识别取决于访问权限" else "")
            if(home && ui.roots.isEmpty()){
                Primary("前往授权",Modifier.fillMaxWidth(),onClick=grant)
                Secondary("仅授权指定文件夹",Modifier.fillMaxWidth(),onClick=tree)
            }
        }
        val refreshing by ui.app.index.refreshing.collectAsState()
        val pulling=androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
        val busy=if(ui.indexed) refreshing else ui.loading && ui.files.isNotEmpty()
        androidx.compose.material3.pulltorefresh.PullToRefreshBox(busy,{if(!ui.selecting)ui.verifyFiles()},
            state=pulling,indicator={
                if(home && busy){
                    Surface(Modifier.align(Alignment.TopCenter).padding(top=6.dp).size(48.dp),
                        shape=androidx.compose.foundation.shape.CircleShape,color=Palette.Canvas,shadowElevation=4.dp){
                        Box(contentAlignment=Alignment.Center){
                            Icon(androidx.compose.ui.res.painterResource(R.drawable.fm_refresh),"正在刷新",
                                Modifier.size(16.dp),tint=Palette.Blue)
                        }
                    }
                }else androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.Indicator(
                    state=pulling,isRefreshing=busy,modifier=Modifier.align(Alignment.TopCenter))
            }){
            val route=ui.pageKey
            SharedTransitionLayout(Modifier.fillMaxSize().travel(route,ui.navigatingBack)){
                val shared=this
                AnimatedContent(ui.grid,transitionSpec={
                    fadeIn(Motion.time(Motion.Medium)).togetherWith(fadeOut(Motion.time(Motion.Normal)))
                },label="列表与网格") { grid ->
                val visibility=this
                // The retiring layout must never drive the active list's scroll position.
                val listState=if(grid==ui.grid)state else remember(state,grid) {
                    androidx.compose.foundation.lazy.LazyListState(state.firstVisibleItemIndex,state.firstVisibleItemScrollOffset)
                }
                @Composable fun sharedPart(id:String):Modifier = with(shared){
                    Modifier.sharedBounds(rememberSharedContentState(id),visibility,
                        boundsTransform={_,_-> Motion.time(Motion.Slow,Motion.emphasized)})
                }
                @Composable fun imageSlot(f:FileEntry):Modifier{
                    val sharedIcon=sharedPart("icon:"+f.id)
                    if(!f.mime.startsWith("image/") || grid!=ui.grid)return sharedIcon
                    DisposableEffect(f.id){onDispose{ui.visibleImages.remove(f.id)}}
                    return sharedIcon.onGloballyPositioned { position ->
                        val bounds=position.boundsInWindow()
                        if(!bounds.isEmpty)ui.visibleImages[f.id]=bounds
                    }
                }
                val visibleRows = when {
                    !home && !category -> FolderRows(files, grid)
                    grid == gridMode -> grouped.value.items
                    grid -> page.gridDefaults.items
                    else -> page.defaults.items
                }
                LazyColumn(Modifier.fillMaxSize().dragSelect(ui,listState,drag),state=listState) {
                items(visibleRows, key = { it.key }, contentType = { it.javaClass }) { entry ->
                    when (entry) {
                        is PageRow.Period -> Text(entry.text,Modifier.fillMaxWidth().background(Palette.Soft).padding(16.dp,8.dp),color=Palette.Blue,fontSize=14.sp)
                        is PageRow.Toggle -> {
                            val header = entry.header
                            TextButton({ui.expanded[prefix + header.id] = !header.open},Modifier.fillMaxWidth()){
                                Text(if(header.open)"收起" else "展开其余 ${entry.remaining} 项")
                            }
                        }
                        is PageRow.Header -> {
                            val group = entry.group
                            val first = group.first()
                            val key = prefix + entry.id
                            val expanded = entry.open
                            Row(Modifier.fillMaxWidth().heightIn(min=44.dp).padding(start=16.dp),verticalAlignment=Alignment.CenterVertically){
                                val parentName=shortPath(first.parentId).substringAfterLast(" / ")
                                val ambiguous=parentName in ambiguousNames
                                val label=when{
                                    home && first.source.isNotBlank()->first.source
                                    ambiguous->shortPath(first.parentId)
                                    else->parentName
                                }
                                Text(label,Modifier.weight(1f).clickable{ui.locate(first.id)},fontSize=15.sp,fontWeight=FontWeight.Medium,maxLines=1,overflow=TextOverflow.MiddleEllipsis)
                                Text("${group.size} 项",Modifier.padding(start=8.dp),fontSize=13.sp,color=Palette.Muted)
                                if(ui.selecting)Checkbox(group.all{it.id in ui.selected},{checked->
                                    ui.expanded[key]=true
                                    val ids=group.map{it.id}.toSet()
                                    ui.selected=if(checked)ui.selected+ids else ui.selected-ids
                                }, modifier = Modifier.testTag("group-select-${first.id}"))
                                else GlyphButton(if(expanded)"\uE5CE" else "\uE5CF","切换分组"){ui.expanded[key]=!expanded}
                            }
                        }
                        is PageRow.Files -> if(grid) {
                        val row = entry.grid()
                        Row(Modifier.animateItem(fadeInSpec=null,placementSpec=Motion.time(Motion.Standard)).fillMaxWidth().padding(horizontal=8.dp)) {
                            row.forEach { f->
                                Box(Modifier.weight(1f)){
                                    FileGridItem(f,ui.app.repo,Modifier.fillMaxWidth(),f.id in ui.selected || f.id==ui.highlight,{openEntry(f)},{selectEntry(f)},imageSlot(f),sharedPart("name:"+f.id))
                                    Box(Modifier.align(Alignment.TopEnd)){
                                        if(ui.selecting)Checkbox(f.id in ui.selected,{ui.toggle(f)}) else if(ui.target==null)menu(f)
                                    }
                                }
                            }
                            repeat(3-row.size){Spacer(Modifier.weight(1f))}
                        }
                    } else {
                        val f = entry.group[entry.start]
                        val detail=when{
                            home->fileSize(f.size)+"   ·   "+date(f.arrival).let { if(period(f.arrival) in listOf("今天","昨天"))it.takeLast(5) else it }
                            queue->fileSize(f.size)+"   ·   "+shortPath(f.parentId).substringAfterLast(" / ")
                            else->null
                        }
                        Column(Modifier.animateItem(fadeInSpec=null,placementSpec=Motion.time(Motion.Standard),fadeOutSpec=Motion.time(Motion.Fast))){
                        FileRow(f,ui.app.repo,f.id in ui.selected,ui.selecting,f.id==ui.highlight,detail,{openEntry(f)},{selectEntry(f)},null,imageSlot(f),sharedPart("name:"+f.id),ui.hidden,
                            trailing=if(ui.target==null){{menu(f)}}else null)
                        if(ui.screen==Screen.SEARCH)Text(shortPath(f.parentId),Modifier.fillMaxWidth().clickable{open(f)}.padding(start=68.dp,bottom=8.dp),fontSize=12.sp,color=Palette.Muted)
                        }
                    }
                    }
                }
                if(queue)items(ui.slots.filterNot{it.available},key={"invalid:"+it.id}){f->ActionRow(Glyph.Close,f.name,f.source+" · 移除引用"){ui.runIo{ui.app.catalog.removeQueue(f.id)}}}
                }
                }
            }
        }
    }
}
