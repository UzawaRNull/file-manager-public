package dev.filemanager.downloadprobe.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import androidx.compose.runtime.*
import dev.filemanager.downloadprobe.*
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal enum class Screen(val title: String) {
    HOME("最近文件"), FOLDERS("文件夹"), CATEGORY("分类"), SEARCH("搜索文件"),
    QUEUE("文件暂存区"), TRASH("回收站"), TASKS("后台任务"), SETTINGS("设置"), STORAGE("存储访问"),
    SETUP("首次设置"), MISSING("打开下载位置"), PREVIEW("预览"), DETAILS("文件详情"), BATCH("批量重命名"), ARCHIVE("压缩包"), ZIP("压缩文件")
}
internal data class Route(val screen: Screen, val parent: String?, val focus: FileEntry?, val active:String?, val category:String)
internal class UiController(val app: FmApplication, private val scope: CoroutineScope) {
    val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    init {
        val removed = retiredNavigationKeys.filter(prefs::contains)
        if (removed.isNotEmpty()) {
            val editor = prefs.edit()
            removed.forEach { editor.remove(it) }
            editor.apply()
        }
    }
    var screen by mutableStateOf(if (prefs.getBoolean("setup_done", false)) Screen.FOLDERS else Screen.SETUP)
    var parent by mutableStateOf(if (screen == Screen.FOLDERS) app.repo.workspaceId else null)
    val showsTabs get() = screen == Screen.HOME || screen == Screen.CATEGORY || screen == Screen.FOLDERS
    val inWorkspace get() = screen == Screen.FOLDERS && app.repo.isWorkspace(parent)
    val workspaceHome get() = inWorkspace && parent == app.repo.workspaceId && active == null
    val emptyWorkspaceHome get() = workspaceHome && !selecting && target == null &&
        !loading && error == null && files.isEmpty()
    var editing by mutableStateOf<FileEntry?>(null)
    var copied by mutableStateOf<List<FileEntry>>(emptyList())
        private set
    var transfer by mutableStateOf<TransferPicker?>(null)
    var importTo by mutableStateOf<String?>(null)
    var importPrompt by mutableStateOf<ImportPrompt?>(null)
    var exportStats by mutableStateOf<WorkspaceStats?>(null)
    var exported by mutableStateOf<FileEntry?>(null)
    var workspaceLocation = app.repo.workspaceId
    private var activeClipboardJob: Job? = null

    // The engine reports each descendant by its exact old identity after committing the move.
    // Resolve live routes on the UI scope. Never infer a destination from matching basenames.
    private fun followWorkspaceMove(old:String, folder:FileEntry) {
        if (workspaceLocation == old) workspaceLocation = folder.id
        if (tabs.any { it.id == old }) tabs = tabs.map { if(it.id==old) it.copy(file=folder) else it }
        paths.values.forEach { path -> path.replaceAll { if(it.id==old) folder else it } }
        fun Route.updated() = if(parent==old) copy(parent=folder.id) else this
        history.replaceAll { it.updated() }
        returnRoute = returnRoute?.updated()
        targetRoute = targetRoute?.updated()
        if(parent==old) {
            parent=folder.id
            refresh()
        }
    }

    fun workspace(root: Boolean = true) {
        if (target != null && !canUseWorkspaceTarget()) return
        if (target == null) {
            history.clear()
            returnRoute=null
            locatedTab=null
        }
        active=null
        val destination=if(root)app.repo.workspaceId else workspaceLocation
        restore(Route(Screen.FOLDERS,destination,null,null,category))
        workspaceLocation=destination
        saveTabs()
    }
    fun canUseWorkspaceTarget() = target != TaskKind.MOVE || actionFiles.none { it.id == app.repo.workspaceId }

    fun changeHidden(value:Boolean) {
        hidden=value
        prefs.edit().putBoolean("hidden",value).apply()
        refresh()
    }

    fun copy(items:List<FileEntry>) {
        if(items.isEmpty()) return
        activeClipboardJob?.cancel()
        val snapshot=items.toList()
        val source=pageKey
        activeClipboardJob=scope.launch {
            val overlapping=withContext(Dispatchers.IO) {
                val dirs=snapshot.filter{it.isDirectory}
                dirs.any { parent -> snapshot.any { it.id!=parent.id && descendant(it,parent.id) } }
            }
            if(overlapping) { notice="请勿同时选择文件夹及其子项"; return@launch }
            copied=snapshot
            if(source==pageKey)leaveSelection()
            notice="已复制 ${items.size} 项"
        }
    }

    fun cancelCopy() {
        activeClipboardJob?.cancel()
        copied=emptyList()
        notice="已取消复制"
    }

    val canPaste get() = copied.isNotEmpty() && screen==Screen.FOLDERS &&
        crumbs.lastOrNull()?.let { it.id==parent && it.canWrite }==true

    fun requestImport(paste:Boolean=false) {
        if(paste && !canPaste)return
        val destination=parent ?: return
        val sources=if(paste)copied.toList() else emptyList()
        val prompt=ImportPrompt(destination,sources)
        if(inWorkspace && (sources.isEmpty() || sources.any { !app.repo.isWorkspace(it.id) })
            && !prefs.getBoolean("workspace_notice_seen",false)) importPrompt=prompt
        else continueImport(prompt)
    }

    var importedLocation by mutableStateOf<String?>(null)
    var menuImportTask:String?=null
        private set

    fun requestWorkspaceImport(batch:WorkspaceImport) {
        val prompt=ImportPrompt(batch.root.id,batch.files,batch)
        if(prefs.getBoolean("workspace_notice_seen",false))continueImport(prompt)
        else importPrompt=prompt
    }

    fun continueImport(prompt:ImportPrompt) {
        importPrompt=null
        if(prompt.batch!=null) transfer=TransferPicker(batch=prompt.batch)
        else if(prompt.files.isEmpty()) importTo=prompt.destination
        else submit(TaskKind.COPY,prompt.files.map { it.id },prompt.destination)
    }

    fun prepareBackup() {
        scope.launch {
            try {
                val stats=withContext(Dispatchers.IO){app.repo.workspaceStats()}
                if(stats.files+stats.folders==0)notice="工作区为空" else exportStats=stats
            } catch(e:Exception){if(e is CancellationException)throw e;notice=e.message ?: "工作区统计失败"}
        }
    }
    var gallery=emptyList<FileEntry>()
    // Store geometry only. Never retain a Bitmap, Activity or LayoutCoordinates in the view model.
    val visibleImages=mutableMapOf<String,androidx.compose.ui.geometry.Rect>()
    var imageOrigins=emptyMap<String,androidx.compose.ui.geometry.Rect>()
    var focus by mutableStateOf<FileEntry?>(null)
    var actionFiles by mutableStateOf<List<FileEntry>>(emptyList())
    var files by mutableStateOf<List<FileEntry>>(emptyList(), referentialEqualityPolicy())
    var allFilesGranted by mutableStateOf(android.os.Environment.isExternalStorageManager())
        private set
    var notificationsGranted by mutableStateOf(notificationsAllowed())
        private set
    private fun notificationsAllowed() =
        app.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()

    // Returning from system settings need not change the root list (notably notification access).
    fun readPermissions() {
        allFilesGranted = android.os.Environment.isExternalStorageManager()
        notificationsGranted = notificationsAllowed()
    }
    var roots by mutableStateOf<List<FileEntry>>(emptyList())
    var tabs by mutableStateOf<List<Tab>>(emptyList())
    var navigatingBack by mutableStateOf(false)
    var active by mutableStateOf<String?>(null)
    var crumbs by mutableStateOf<List<FileEntry>>(emptyList())
    var deliveries by mutableStateOf<List<DeliveryEntry>>(emptyList())
    var trashTrail by mutableStateOf(emptyList<TrashEntry>())
    var trashItems by mutableStateOf(emptyList<TrashEntry>())
    var lowSpace by mutableStateOf(false)
    var restrictedPreview=false
    fun trashBack(){navigatingBack=true;trashTrail=trashTrail.dropLast(1);refresh()}
    var trash by mutableStateOf<List<TrashEntry>>(emptyList())
    var selecting by mutableStateOf(false)
    var selected by mutableStateOf<Set<String>>(emptySet())
    var loading by mutableStateOf(screen == Screen.FOLDERS)
    var error by mutableStateOf<String?>(null)
    var notice by mutableStateOf<String?>(null)
    var watchedTask by mutableStateOf<String?>(null)
    var highlight by mutableStateOf<String?>(null)
    var missingName by mutableStateOf("文件")
    var missingReason by mutableStateOf("原文件已移动、删除或访问权限已改变。")
    val searchEmpty get() = query.isBlank() && formats.isEmpty() && minBytes==null && maxBytes==null && from==null && until==null
    var query by mutableStateOf("")
    var category by mutableStateOf("文档")
    var localSearch by mutableStateOf(false)
    var filterType by mutableStateOf("不限")
    var filterSize by mutableIntStateOf(0)
    var filterDays by mutableIntStateOf(0)
    var grid by mutableStateOf(false)
    var sort by mutableStateOf("默认")
    var hidden by mutableStateOf(prefs.getBoolean("hidden",false))
    var ascending by mutableStateOf(true)
    var monitoring by mutableStateOf(prefs.getBoolean("monitoring", true))
    var monitorIds by mutableStateOf(prefs.getStringSet("monitor_ids", emptySet())!!.toSet())
    var monitorCopyIds by mutableStateOf(prefs.getStringSet("monitor_copy_ids", emptySet())!!.toSet())
    var theme by mutableStateOf(prefs.getInt("theme",0))
    var favorites by mutableStateOf(prefs.getString("favorites","")!!.lines().filter(String::isNotEmpty))
    var ask by mutableStateOf<Pair<String,()->Unit>?>(null)
    var setting by mutableStateOf("")
    var expanded = mutableStateMapOf<String,Boolean>()
    var counting by mutableStateOf(true)
    var counts by mutableStateOf(emptyMap<String, Int>())
    var remaining by mutableLongStateOf(0)
    var formats by mutableStateOf(emptySet<String>())
    var minBytes by mutableStateOf<Long?>(null)
    var maxBytes by mutableStateOf<Long?>(null)
    var from by mutableStateOf<Long?>(null)
    var until by mutableStateOf<Long?>(null)
    var scopeType by mutableStateOf("")
    val positions = mutableMapOf<String,androidx.compose.foundation.lazy.LazyListState>()
    val pageKey get() = "$screen:$parent:${if(screen==Screen.CATEGORY)category else ""}:$active"
    private val history = mutableListOf<Route>()
    private val paths = mutableMapOf<String,MutableList<FileEntry>>()
    private fun current()=Route(screen,parent,focus,active,category)
    private var returnRoute:Route?=null
    private var targetRoute:Route?=null
    private var generated:String?=null
    private var loadJob: Job? = null
    private var locatedTab: String? = null
    var archiveNames=emptyMap<String,String>()
    var target by mutableStateOf<TaskKind?>(null)
    private var origin = emptySet<String>()
    var slots by mutableStateOf(emptyList<DeliveryEntry>())
    fun finishSetup() {
        prefs.edit().putBoolean("setup_done",true).apply()
        screen = Screen.FOLDERS
        parent=app.repo.workspaceId
        history.clear()
        resumeMonitor()
        refresh()
    }
    fun resumeMonitor() {
        if (!monitoring || !prefs.getBoolean("setup_done",false)) return
        scope.launch {
            val accessible = withContext(Dispatchers.IO) {
                if (!prefs.contains("monitor_ids")) {
                    val base = android.os.Environment.getExternalStorageDirectory()
                    val defaults = listOf("Download","Tencent/QQfile_recv","tencent/QQfile_recv","Tencent/MicroMsg/Download","QQBrowser","UCDownloads","Android/media/com.tencent.mobileqq/Tencent/QQfile_recv")
                    val ids = defaults.map { android.net.Uri.fromFile(java.io.File(base,it)).toString() }
                    val saf = app.repo.roots().filter { it.id.startsWith("content:") && app.repo.internal(it.id) && it.name.lowercase() in setOf("download","qqfile_recv","qqbrowser","ucdownloads") }
                    monitorIds = (ids+saf.map { it.id }).toSet()
                    prefs.edit().putStringSet("monitor_ids",monitorIds).apply()
                }
                monitorIds.any { app.repo.stat(it)?.isDirectory == true }.also { if(!it)prefs.edit().putString("monitor_error","待授权").apply() }
            }
            if (accessible && monitoring) runCatching { MonitorService.start(app) }
            else app.stopService(Intent(app,MonitorService::class.java))
        }
    }
    fun leaveSelection() {
        selected=emptySet()
        selecting=false
        if (indexed && pending != null && positions[pageKey]?.canScrollBackward != true) showIndex()
    }
    fun go(next: Screen, folder: String? = parent, file: FileEntry? = null) {
        if (next == Screen.HOME) { openRecent(); return }
        navigatingBack=false
        if (next==Screen.SEARCH && screen!=Screen.SEARCH) {
            queryHistory=prefs.getString("queries","").orEmpty().lines().filter{it.isNotBlank()}
            query=""; formats=emptySet(); minBytes=null;maxBytes=null;from=null;until=null
            scopeType=if(screen==Screen.CATEGORY)category else ""
            localSearch=screen==Screen.FOLDERS && folder!=null || scopeType.isNotEmpty()
            positions.remove("SEARCH:$folder::$active")
        }
        if(next==Screen.TRASH)trashTrail=emptyList()
        if(next==Screen.PREVIEW)restrictedPreview=screen==Screen.TRASH
        if(next==Screen.PREVIEW){
            imageOrigins=visibleImages.toMap()
            gallery=if(restrictedPreview)trashItems.mapNotNull { row ->
                val mime=FileRepository.mime(row.name)
                if(!mime.startsWith("image/"))null else FileEntry(row.id,row.name,null,mime,row.size,row.deletedAt,false,false)
            } else files.filter{it.mime.startsWith("image/")}
        }
        if (next==Screen.QUEUE) scope.launch(Dispatchers.IO) { app.catalog.renew() }
        if (next==Screen.SETTINGS) setting=""
        if (next==Screen.STORAGE) setting="权限管理"
        history.add(current())
        screen=next; parent=folder; focus=file
        resetContent()
        refresh()
    }
    var tabsRestored by mutableStateOf(false)
        private set

    // Resolve grants on IO once per ViewModel. A recreation must not replay cold-start
    // choices over a live tab, a destination selection, or a notification.
    suspend fun restoreTabs(onNotification: Boolean) {
        if (tabsRestored) return
        val startup = prefs.getInt("startup", 0)
        if (startup != 2 && workspaceHome) {
            val saved = prefs.getString("tabs", "").orEmpty().lines()
            val restored = withContext(Dispatchers.IO) {
                Tab.restore(saved) { id ->
                    runCatching { app.repo.stat(id)?.let { displayRoot(app, it) } }.getOrNull()
                }
            }
            if (tabs.isEmpty() && workspaceHome) {
                tabs = restored
                if (startup == 1 && !onNotification) {
                    val lastId = prefs.getString("last", null)
                    val last = restored.getOrNull(prefs.getInt("activeIndex", -1))?.takeIf { it.id == lastId }
                        ?: restored.firstOrNull { it.id == lastId }
                    val row = prefs.getInt("row", 0).coerceAtLeast(0)
                    val offset = prefs.getInt("offset", 0).coerceAtLeast(0)
                    val workspaceDir = prefs.getString("lastWorkspace", null)
                    when {
                        last != null -> tab(last)
                        // RC2 had no persisted recent tab. Only an explicit last-page
                        // preference may migrate an actual visit into an open tab.
                        prefs.getBoolean("lastRecent", false) -> openRecent()
                        workspaceDir != null && app.repo.isWorkspace(workspaceDir) -> {
                            workspaceLocation = workspaceDir
                            workspace(root = false)
                        }
                    }
                    if (last != null || (inWorkspace && workspaceDir == parent) || screen == Screen.HOME)
                        positions[pageKey] = androidx.compose.foundation.lazy.LazyListState(row, offset)
                }
            }
        }
        tabsRestored = true
    }
    fun saveTabs() {
        val ordinary=tabs.filterNot{it.key==generated || it.key==locatedTab || it.kind==TabKind.PICKER}
        val editor=prefs.edit().putString("tabs",ordinary.joinToString("\n"){it.id})
            .remove("lastRecent")
            .putString("lastWorkspace",parent.takeIf{inWorkspace && active==null})
            .putInt("activeIndex",ordinary.indexOfFirst{it.key==active}).putString("last",ordinary.find{it.key==active}?.id)
        val position=positions[pageKey]
        editor.putInt("row",position?.firstVisibleItemIndex ?: 0)
            .putInt("offset",position?.firstVisibleItemScrollOffset ?: 0)
        editor.apply()
    }
    fun reorderFavorite(from:Int,to:Int){
        favorites=favorites.toMutableList().apply{add(to,removeAt(from))}
        prefs.edit().putString("favorites",favorites.joinToString("\n")).apply()
    }
    fun pin(id:String) {
        if(id in favorites)prefs.edit().remove("alias:$id").apply()
        favorites=if(id in favorites) favorites-id else favorites+id
        prefs.edit().putString("favorites",favorites.joinToString("\n")).apply()
    }
    private fun restore(r:Route) {
        active=r.active; category=r.category; screen=r.screen; parent=r.parent; focus=r.focus
        resetContent()
        // Hot switches need neither a provider round trip nor a second staging/trash read.
        // Foreground, operation completion and grant callbacks still reload metadata.
        if (indexed && tabsRestored && pages.snapshot.ready) {
            generation++
            loadJob?.cancel()
            grid = screen == Screen.CATEGORY && prefs.getBoolean("grid:$category", category in listOf("图片","视频"))
            showIndex()
            return
        }
        refresh()
    }
    fun openRecent() {
        if (target == null) addTab(Tab.recent())
    }
    fun tab(tab: Tab) {
        if (target != null && (tab.kind == TabKind.CATEGORY || tab.kind == TabKind.RECENT)) {
            notice = "请选择可写入的文件夹"
            return
        }
        if (tab.key == active && screen in listOf(Screen.FOLDERS, Screen.CATEGORY, Screen.HOME)) return
        navigatingBack = tabs.indexOfFirst { it.key == tab.key } < tabs.indexOfFirst { it.key == active }
        if (target == null && returnRoute != null && active != tab.key && !locating) {
            returnRoute = null
            locatedTab = null
        }
        if (target == null && returnRoute == null) history.clear()
        val route = when (tab.kind) {
            TabKind.CATEGORY -> Route(Screen.CATEGORY, null, null, tab.key, tab.name)
            TabKind.RECENT -> Route(Screen.HOME, null, null, tab.key, category)
            TabKind.FOLDER -> Route(Screen.FOLDERS, tab.id, null, tab.key, category)
            TabKind.PICKER -> Route(Screen.FOLDERS, null, null, tab.key, category)
        }
        restore(route)
        saveTabs()
    }
    fun landing() {
        val t = Tab.picker()
        if (target != null) generated = t.key
        insert(t)
        tab(t)
    }
    private fun insert(t: Tab) {
        tabs = tabs.insertAfter(active, t)
    }
    fun reorderTab(key: String, displacement: Int) {
        if (target != null) return
        val reordered = tabs.reorder(key, displacement)
        if (reordered !== tabs) {
            tabs = reordered
            saveTabs()
        }
    }
    fun addTab(file: FileEntry, newFolderTab: Boolean = false) {
        val same = tabs.firstOrNull { it.id == file.id }
        val landing = tabs.firstOrNull { it.key == active && it.kind == TabKind.PICKER }
        when {
            same != null && !(newFolderTab && file.isDirectory) -> tab(same)
            !newFolderTab && landing != null && file.isDirectory -> replace(landing, file)
            else -> Tab(file).also { insert(it); tab(it) }
        }
    }
    private fun discard(key: String?) {
        if (key == null) return
        tabs = tabs.filterNot { it.key == key }
        paths.remove(key)
        expanded.keys.removeAll { it.startsWith("$key:") }
        positions.keys.removeAll { it.endsWith(":$key") }
        history.removeAll { it.active == key }
        if (returnRoute?.active == key || locatedTab == key) {
            returnRoute = null
            locatedTab = null
        }
    }
    fun close(index: Int) {
        if (target != null) return
        val key = tabs.getOrNull(index)?.key ?: return
        val fallback = tabs.replacement(active, setOf(key))
        discard(key)
        if (key == active) {
            returnRoute = null
            locatedTab = null
            fallback?.let(::tab) ?: workspace()
        }
        saveTabs()
    }
    private fun replace(t:Tab,file:FileEntry) {
        val updated=t.copy(file=file)
        tabs=tabs.map{if(it.key==t.key)updated else it}
        restore(Route(Screen.FOLDERS,file.id,null,t.key,category));saveTabs()
    }
    fun folder(file:FileEntry) {
        if(!file.isDirectory)return
        if(inWorkspace && active==null && app.repo.isWorkspace(file.id)){
            if(parent!=file.id){
                navigatingBack=crumbs.any{it.id==file.id}
                workspaceLocation=file.id
                restore(Route(Screen.FOLDERS,file.id,null,null,category))
                saveTabs()
            }
            return
        }
        val t=tabs.firstOrNull{it.key==active}
        if(screen==Screen.FOLDERS && t!=null){
            if(t.id==file.id)return
            navigatingBack=crumbs.any{it.id==file.id}
            paths.getOrPut(t.key){mutableListOf()}.add(t.file)
            replace(t,file)
        } else {
            if(screen==Screen.SEARCH)openLocation(file) else addTab(file)
        }
    }
    fun beginTarget(kind:TaskKind) {
        origin=selected;targetRoute=current();target=kind;landing()
    }
    fun cancelTarget() {
        discard(generated);generated=null;target=null
        targetRoute?.let(::restore);targetRoute=null
        selected=origin;selecting=origin.isNotEmpty();saveTabs()
    }
    fun confirmTarget() {
        val kind=target?:return
        val dir=parent?:return
        if(active!=generated)discard(generated)
        generated=null;targetRoute=null;target=null;returnRoute=null;locatedTab=null
        history.clear();saveTabs()
        submit(kind,actionFiles.map{it.id},dir,if(kind==TaskKind.UNZIP)archiveNames else emptyMap())
    }
    fun back() {
        navigatingBack=true
        if(selecting){ leaveSelection();return }
        if(screen==Screen.TRASH && trashTrail.isNotEmpty()){trashBack();return}
        if(screen==Screen.SETTINGS && setting.isNotEmpty()){setting="";return}
        if(screen==Screen.FOLDERS || screen==Screen.CATEGORY || screen==Screen.HOME){
            val t=tabs.firstOrNull{it.key==active}
            val previous=paths[active]?.takeIf{returnRoute==null || it.size>locationDepth}?.removeLastOrNull()
            if(t!=null && previous!=null && (returnRoute==null || paths[t.key]!!.size>=locationDepth)){
                replace(t,previous);return
            }
            returnRoute?.let{r->
                discard(locatedTab);locatedTab=null;returnRoute=null
                restore(r);saveTabs();return
            }
            if(inWorkspace && active==null) {
                workspaceLocation=crumbs.lastOrNull()?.parentId ?: app.repo.workspaceId
                workspace(root=false)
            } else workspace()
            navigatingBack=true;return
        }
        if(history.isNotEmpty())restore(history.removeAt(history.lastIndex)) else workspace()
    }
    private var locationDepth=0
    private var locating=false
    fun toggle(file: FileEntry) { selecting=true;selected = if (file.id in selected) selected - file.id else selected + file.id }
    fun selection(): List<FileEntry> = when {
        selected.isEmpty() -> emptyList()
        indexed -> page.selection(selected)
        else -> files.filter { it.id in selected }
    }
    fun runIo(success: String? = null, block: suspend () -> Unit) {
        scope.launch {
            try { withContext(Dispatchers.IO) { block() }; if(success != null) notice = success; refresh() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice = e.message ?: "操作未完成，请重试" }
        }
    }
    private val pages = DiscoveryPages()
    val indexed get() = screen == Screen.HOME || screen == Screen.CATEGORY
    var page by mutableStateOf(DiscoveryPage.Empty)
        private set
    private var pending by mutableStateOf<DiscoveryPage?>(null)
    val pendingFiles get() = pending?.files

    init {
        val moved:(String,FileEntry)->Unit = { old,folder -> scope.launch { followWorkspaceMove(old,folder) } }
        app.catalog.workspaceMoves.add(moved)
        scope.coroutineContext[Job]?.invokeOnCompletion { app.catalog.workspaceMoves.remove(moved) }
        scope.launch {
            pages.observe(app.index.state) { revoked ->
                counts = pages.snapshot.counts
                counting = !pages.snapshot.ready && pages.snapshot.loading
                if (revoked || pages.snapshot.error != null && !pages.snapshot.ready) {
                    expanded.clear()
                    if (indexed) resetContent()
                }
                if (indexed) showIndex()
            }
        }
    }

    private fun resetContent() {
        pending = null
        leaveSelection()
        highlight = null
        error = null
        page = DiscoveryPage.Empty
        crumbs = emptyList()
        if (!indexed) files = emptyList()
    }

    private fun showIndex(force: Boolean = false) {
        val snapshot = pages.snapshot
        val next = pages.page(category.takeIf { screen == Screen.CATEGORY })
        loading = !snapshot.ready && snapshot.error == null
        error = snapshot.error
        val scrolled = positions[pageKey]?.canScrollBackward == true
        if (next !== page && page.files.isNotEmpty() && !force && snapshot.error == null) {
            if (selecting) {
                val valid = selected.filterTo(mutableSetOf()) { it in next.byId }
                if (valid.size != selected.size) {
                    selected = valid
                    notice = "部分所选文件已失效"
                }
                pending = next
                return
            }
            if (screen == Screen.HOME && scrolled && next.hasNewerHead(page)) {
                pending = next
                return
            }
        }
        page = next
        files = next.files
        pending = null
    }

    fun acceptPending() {
        if (!indexed || selecting) return
        showIndex(force = true)
        val position = positions[pageKey]
        scope.launch { position?.scrollToItem(0) }
    }

    fun verifyFiles() {
        if (!indexed) return refresh()
        if (selecting) return
        // Only the explicit new-files banner scrolls to the top. Lazy rows keep their file keys.
        if (pending != null) showIndex(force = true)
        app.index.refresh()
    }

    private var generation=0
    fun removeQuery(term:String){
        val recent=prefs.getString("queries","").orEmpty().lines().filter{it.isNotBlank()&&it!=term}
        prefs.edit().putString("queries",recent.joinToString("\n")).apply()
        queryHistory=recent
    }
    var queryHistory by mutableStateOf(prefs.getString("queries","").orEmpty().lines().filter{it.isNotBlank()})
    fun searchChanged(){
        generation++;loadJob?.cancel()
        files=emptyList();loading=true;leaveSelection()
        positions.remove(pageKey)
    }
    // Revalidate only removable tabs on device changes. Never reopen a tab on remount.
    fun storageChanged(){
        app.index.foreground()
        scope.launch {
            val previous=tabs
            val removed=withContext(Dispatchers.IO){
                previous.filter{it.kind==TabKind.FOLDER &&
                    app.repo.removable(it.id) && app.repo.stat(it.id)==null}
            }
            val gone=removed.filter{it in tabs}.map{it.key}.toSet()
            if(gone.isEmpty()){refresh();return@launch}
            if(target!=null)cancelTarget()
            val fallback=tabs.replacement(active,gone)
            gone.forEach(::discard)
            if(active in gone){
                returnRoute=null;locatedTab=null
                if(screen==Screen.TASKS)active=null
                else fallback?.let(::tab) ?: workspace()
            }
            notice="外置存储不可用，已关闭相关标签页"
            saveTabs();refresh()
        }
    }
    fun refresh() {
        val serial=++generation
        val initial = files.isEmpty() && !selecting && highlight==null &&
            positions[pageKey]?.firstVisibleItemIndex.let { it == null || it == 0 }
        val currentScreen=screen
        val useIndex = indexed
        if (useIndex) {
            grid = screen == Screen.CATEGORY && prefs.getBoolean("grid:$category", category in listOf("图片","视频"))
            showIndex()
        }
        val request = Search(query,formats,minBytes,maxBytes,from,until,if(localSearch)scopeType else "")
        // A final result invalidates queued partial snapshots even for the same generation.
        fun publish(rows:List<FileEntry>) {
            scope.launch(Dispatchers.Main) {
                if(serial==generation && loading && !selecting && currentScreen==screen)files=rows
            }
        }
        loadJob?.cancel()
        loadJob = scope.launch {
            if (!useIndex) loading = true
            try {
                val data = runInterruptible(Dispatchers.IO) {
                    if(app.repo.isWorkspace(parent))app.repo.workspaceRoot()
                    val rr = app.repo.roots().map { displayRoot(app,it) }
                    if(screen==Screen.SEARCH && localSearch && parent!=null && app.repo.stat(parent!!)==null)throw java.io.FileNotFoundException("搜索文件夹不存在或权限已改变")
                    val cc = mutableListOf<FileEntry>(); var id = parent
                    val seen = hashSetOf<String>()
                    while(id != null && seen.add(id)) {
                        val item = app.repo.stat(id) ?: break
                        val root = rr.firstOrNull { it.id == item.id }
                        cc.add(root ?: item)
                        if(root != null || item.id == app.repo.workspaceId) break
                        id = item.parentId
                    }
                    cc.reverse()
                    val dd=app.catalog.queue()
                    val tt=app.operations.trash()
                    val children=if(screen==Screen.TRASH && trashTrail.isNotEmpty())app.operations.trashChildren(trashTrail.last().id) else tt
                    val free=app.filesDir.usableSpace
                    val warn=workspaceHome && tt.isNotEmpty() && free<5L*1024*1024*1024 && free<app.filesDir.totalSpace/20 && System.currentTimeMillis()-prefs.getLong("last_space_prompt",0)>86400000
                    val ff=when(screen) {
                        Screen.FOLDERS -> parent?.let { folder ->
                            val showHidden=hidden
                            val sortName=prefs.getString("sort:$folder","名称")!!
                            val forward=prefs.getBoolean("asc:$folder",true)
                            fun visible(entries:List<FileEntry>)=entries.filter{showHidden || !it.name.startsWith(".")}
                            visible(app.repo.list(folder,if(initial){batch->
                                publish(sortEntries(visible(batch),sortName,forward))
                            }else null))
                        } ?: rr
                        // The index observer is the sole publisher of recent/category rows.
                        Screen.HOME,Screen.CATEGORY -> emptyList()
                        Screen.SEARCH -> {
                            val filters=request
                            if(filters.empty) emptyList() else {
                                val origin = parent
                                val root=when {
                                    localSearch -> origin
                                    origin == null || app.repo.internal(origin) || app.repo.isWorkspace(origin) -> null
                                    // A missing external root may never fall through to an internal scan.
                                    else -> cc.firstOrNull { ancestor -> rr.any { it.id==ancestor.id } }?.id
                                        ?: throw java.io.FileNotFoundException("外置存储不可用")
                                }
                                var next=256
                                filters.apply(app.repo.allFiles(root,true,hidden){batch->
                                    if(batch.size>=next){
                                        next*=2
                                        val matches=filters.apply(batch).distinctBy{it.id}
                                        publish(matches)
                                    }
                                })
                            }
                        }
                        Screen.QUEUE -> dd.filter { it.available }.mapNotNull { app.repo.stat(it.id) }
                        else -> emptyList()
                    }
                    val ordered=when(screen) {
                        Screen.FOLDERS -> sortEntries(ff,prefs.getString("sort:$parent","名称")!!,prefs.getBoolean("asc:$parent",true))
                        else -> ff
                    }
                    LoadData(rr,cc,dd,tt,ordered,children,warn)
                }
                if(serial!=generation)return@launch
                favorites=prefs.getString("favorites","")!!.lines().filter(String::isNotEmpty)
                trashItems=data.children
                if(data.warn){lowSpace=true;prefs.edit().putLong("last_space_prompt",System.currentTimeMillis()).apply()}
                slots=data.deliveries
                remaining=app.catalog.deadline
                grid=when(screen) {
                    Screen.CATEGORY -> prefs.getBoolean("grid:$category",category in listOf("图片","视频"))
                    Screen.FOLDERS -> prefs.getBoolean("grid",false)
                    else -> false
                }
                sort=prefs.getString("sort:$parent","名称")!!
                ascending=prefs.getBoolean("asc:$parent",true)
                roots=data.roots; crumbs=data.crumbs; deliveries=data.deliveries; trash=data.trash
                if (useIndex) return@launch
                error=null
                if(inWorkspace && active==null && !workspaceHome && data.crumbs.isEmpty()){
                    workspace(); notice="原目录已不可用";return@launch
                }
                files = data.files
            } catch (e: CancellationException) { throw e }
            catch(e: Exception) {
                if (serial == generation) {
                    if (!useIndex) files = emptyList()
                    error=e.message ?: "暂时无法读取此位置，请检查授权后重试"
                }
            } finally { if (serial == generation && !useIndex) loading=false }
        }
    }
    private fun descendant(entry: FileEntry, ancestor: String): Boolean {
        var at = entry.parentId; val seen=mutableSetOf<String>()
        while(at != null && seen.add(at)) { if(at == ancestor) return true; at=app.repo.stat(at)?.parentId }
        return false
    }
    fun missing(id: String, reason: String) {
        scope.launch {
            missingReason = reason
            missingName = withContext(Dispatchers.IO) { app.catalog.recent().firstOrNull { it.id == id }?.name ?: android.net.Uri.parse(id).lastPathSegment ?: "文件" }
            go(Screen.MISSING)
        }
    }
    private fun openLocation(dir:FileEntry) {
        val existing=tabs.firstOrNull{it.id==dir.id}
        val internal=screen!=Screen.SETUP && (screen!=Screen.FOLDERS || parent!=dir.id)
        if(internal) returnRoute=current()
        locating=true
        val next=existing ?: Tab(dir).also(::insert)
        locatedTab=next.key.takeIf{existing==null && internal}
        locationDepth=paths[next.key]?.size?:0
        tab(next);locating=false
    }
    fun locate(id: String, fromDownload: Boolean = false) {
        scope.launch {
            val file = withContext(Dispatchers.IO) { if(fromDownload && app.catalog.recent().any { it.id == id && !it.available }) null else app.repo.stat(id) }
            if(file == null) { missingName=withContext(Dispatchers.IO) { app.catalog.recent().firstOrNull{it.id==id}?.name ?: android.net.Uri.parse(id).lastPathSegment ?: "文件" };go(Screen.MISSING) }
            else {
                val dir=withContext(Dispatchers.IO){file.parentId?.let(app.repo::stat)}
                if(dir!=null) {
                    openLocation(dir)
                } else go(Screen.FOLDERS,file.parentId)
                highlight=id
            }
        }
    }
    private var submitting=false
    fun submit(kind: TaskKind, sources: List<String>, destination: String?=null, names: Map<String,String> = emptyMap(), navigate: Boolean = true, workspaceImport:WorkspaceImport?=null) {
        if(sources.isEmpty()) { notice="请先选择文件"; return }
        if(submitting)return
        submitting=true
        scope.launch {
            try {
                val taskId=withContext(Dispatchers.IO){
                    if(workspaceImport!=null){
                        require(kind==TaskKind.COPY && sources==workspaceImport.files.map{it.id})
                        workspaceImport.verify(app,requireNotNull(destination))
                    }
                    app.operations.submit(kind,sources,destination,names,interactive=true)
                }
                menuImportTask=taskId.takeIf{workspaceImport!=null}
                leaveSelection()
                if(navigate && screen!=Screen.TASKS)go(Screen.TASKS)
                watchedTask=taskId
                refresh()
            }catch(cancelled:CancellationException){throw cancelled}
            catch(error:Exception){notice=error.message ?: "任务未启动"}
            finally{submitting=false}
        }
    }
    fun enqueue(items: List<FileEntry>, confirmed:Int=0, success: () -> Unit = {}) {
        val valid=items.filterNot { it.isDirectory }.distinctBy { it.id }
        if(valid.isEmpty()) return
        if(items.any{it.isDirectory}) { ask="仅暂存 ${valid.size} 个文件？文件夹需先压缩。" to {enqueue(valid,success=success)};return }
        if(valid.size>20) { ask="仅暂存先选中的 20 个文件，是否继续？" to {enqueue(valid.take(20),success=success)};return }
        scope.launch {
            try {
                withContext(Dispatchers.IO) { app.catalog.enqueue(valid.map { it.id },confirmed) }
                leaveSelection();success();notice="文件已暂存";refresh()
            } catch(e:DeliveryCatalog.Capacity) { ask=e.message.orEmpty() to {enqueue(valid,e.count,success)} }
            catch(e:Exception){notice=e.message}
        }
    }
    fun share(context: Context, items: List<FileEntry>, open: Boolean=false, staged:Boolean=screen==Screen.QUEUE) {
        if(items.any { it.isDirectory } && items.any { !it.isDirectory }) {
            val valid=items.filterNot { it.isDirectory }
            ask="仅分享 ${valid.size} 个文件？文件夹需先压缩。" to { share(context,valid) };return
        }
        if(items.isEmpty() || items.any { it.isDirectory }) { notice="请选择可读取的文件"; return }
        scope.launch {
            try {
                val uris=withContext(Dispatchers.IO) {
                    if(staged)app.catalog.renew()
                    items.map {
                        app.repo.openRead(it.id).use { input -> input.read() }
                        if(staged)DocumentsContract.buildDocumentUri(DeliveryDocumentsProvider.AUTHORITY,app.catalog.documentIdFor("queue",it.id))
                        else DeliveryDocumentsProvider.uriFor(it.id)
                    }
                }
                val mime=items.map { it.mime }.distinct().singleOrNull() ?: "*/*"
                val intent=Intent(if(open) Intent.ACTION_VIEW else if(items.size==1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE)
                intent.type=mime
                if(open) intent.setDataAndType(uris.first(),mime)
                else if(items.size==1) intent.putExtra(Intent.EXTRA_STREAM,uris.first())
                else intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM,ArrayList(uris))
                intent.clipData=ClipData.newUri(context.contentResolver,items.first().name,uris.first()).also { clip -> uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) } }
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(intent,if(open) "用其他应用打开" else "分享文件"))
                leaveSelection()
            } catch(e: Exception) { notice=e.message ?: "没有可读取此文件的应用" }
        }
    }
}
private data class LoadData(val roots:List<FileEntry>,val crumbs:List<FileEntry>,val deliveries:List<DeliveryEntry>,val trash:List<TrashEntry>,val files:List<FileEntry>,val children:List<TrashEntry>,val warn:Boolean)
internal fun matchesType(f:FileEntry, type:String)=when(type) {
    "图片" -> f.mime.startsWith("image/")
    "视频" -> f.mime.startsWith("video/")
    "压缩包" -> listOf(".zip",".rar",".7z",".tar",".gz",".bz2",".xz").any { f.name.endsWith(it,true) }
    "文档" -> f.mime.startsWith("text/") || f.mime=="application/pdf" || listOf(".doc",".docx",".xls",".xlsx",".ppt",".pptx",".odt").any { f.name.endsWith(it,true) }
    else -> true
}
internal fun fileSize(n:Long):String = when { n>=1024*1024*1024 -> "%.1f GB".format(n/(1024.0*1024*1024)); n>=1024*1024 -> "%.1f MB".format(n/(1024.0*1024)); n>=1024 -> "%.0f KB".format(n/1024.0); else -> "$n B" }
internal fun date(n:Long):String = if(n==0L) "未知" else SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.getDefault()).format(Date(n))
internal fun typeLabel(f:FileEntry)=if(f.isDirectory) "文件夹" else f.name.substringAfterLast('.', "文件").uppercase(Locale.ROOT)
internal fun taskLabel(kind:TaskKind)=when(kind) { TaskKind.COPY->"复制";TaskKind.MOVE->"移动";TaskKind.TRASH->"移入回收站";TaskKind.DELETE->"永久删除";TaskKind.RESTORE->"恢复";TaskKind.ZIP->"压缩";TaskKind.UNZIP->"解压";TaskKind.RENAME_BATCH->"批量重命名" }
internal fun statusLabel(status:TaskStatus)=when(status) {TaskStatus.QUEUED->"等待中";TaskStatus.RUNNING->"进行中";TaskStatus.WAITING_CONFLICT->"等待处理同名冲突";TaskStatus.COMPLETED->"已完成";TaskStatus.PARTIAL->"部分完成";TaskStatus.FAILED->"失败";TaskStatus.CANCELLED->"已取消";TaskStatus.INTERRUPTED->"应用退出后中断"}

// Show a user-facing primary-volume name instead of the emulated storage directory number.
@Suppress("DEPRECATION")
internal fun displayRoot(context: Context, entry: FileEntry): FileEntry {
    if (!entry.id.startsWith("file:")) return entry
    val file = java.io.File(android.net.Uri.parse(entry.id).path ?: return entry)
    if (file == android.os.Environment.getExternalStorageDirectory()) return entry.copy(name = "手机存储")
    val volumes = context.getSystemService(android.os.storage.StorageManager::class.java).storageVolumes
    val volume = volumes.firstOrNull { it.directory == file } ?: return entry
    return entry.copy(name = volume.getDescription(context).ifBlank { entry.name })
}
