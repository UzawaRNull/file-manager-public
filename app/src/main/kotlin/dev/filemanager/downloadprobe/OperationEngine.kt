package dev.filemanager.downloadprobe

import android.content.Context
import android.provider.DocumentsContract
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.util.zip.ZipFile

/** Persistent, serialized local tasks. A process restart never silently resumes destructive work. */
class OperationEngine(private val context: Context, private val repo: FileRepository, private val catalog: DeliveryCatalog) {
    private val lock = Any()
    private val executor = Executors.newSingleThreadExecutor()
    private val journal = AtomicFile(File(context.filesDir, "operations.json"))
    private val records = linkedMapOf<String, FileTask>()
    private val done = mutableMapOf<String, MutableSet<Int>>()
    private val trashRecords = linkedMapOf<String, TrashEntry>()
    private val trashPaths = mutableMapOf<String, Map<String, List<String>>>()
    private val cancelled = ConcurrentHashMap<String, AtomicBoolean>()
    private val stages = mutableMapOf<String, MutableSet<String>>()
    private data class ReferenceUpdate(val oldId: String, val newId: String, val isTrash: Boolean)
    private val referenceUpdates = mutableMapOf<String, MutableList<ReferenceUpdate>>()
    private val active=setOf(TaskStatus.RUNNING,TaskStatus.QUEUED,TaskStatus.WAITING_CONFLICT)
    private val skipped=mutableMapOf<String,MutableSet<Int>>()
    private val snapshotsByTask=mutableMapOf<String,Map<String,String>>()
    private val results=ConcurrentHashMap<String,MutableList<String>>()
    fun latestOutput(id:String): String? = synchronized(lock) {
        val task = records[id]
        if (task?.isWorkspaceExport == true) task.destination else results[id]?.lastOrNull()
    }
    fun outputs(id:String):List<String> = results[id].orEmpty()
    private fun identity(id:String):String {
        val file=repo.stat(id) ?: return "missing"
        if(file.isDirectory && id.startsWith("file:")){
            val stat=android.system.Os.stat(android.net.Uri.parse(id).path!!)
            return "dir:${stat.st_dev}:${stat.st_ino}"
        }
        return catalog.observedVersion(file)
    }
    private val choices = ConcurrentHashMap<String, ConflictChoice>()
    private val sticky = ConcurrentHashMap<String, ConflictChoice>()
    private val choiceLock = Object()
    private val _tasks = MutableStateFlow<List<FileTask>>(emptyList())
    val tasks: StateFlow<List<FileTask>> = _tasks
    private val _conflict = MutableStateFlow<TaskConflict?>(null)
    val conflict: StateFlow<TaskConflict?> = _conflict
    private var lastProgress = 0L

    init {
        load()
        synchronized(lock) { publish() }
    }

    data class Problem(val id:String,val message:String,val canDelete:Boolean)
    enum class Resolution { RETRY, SKIP, DELETE }
    private val interactiveTasks=ConcurrentHashMap.newKeySet<String>()
    private val blockedReplacement=ConcurrentHashMap.newKeySet<String>()
    private val _problem=MutableStateFlow<Problem?>(null)
    val problem:StateFlow<Problem?> = _problem
    private var answer:Pair<Resolution,Boolean>?=null
    fun resolveError(id:String,action:Resolution,similar:Boolean=false)=synchronized(choiceLock){
        val issue=_problem.value
        if(issue?.id==id && (action!=Resolution.DELETE || issue.canDelete)){
            answer=action to (similar && action==Resolution.SKIP)
            choiceLock.notifyAll()
        }
    }
    private fun waitForDecision(issue:Problem):Pair<Resolution,Boolean> = synchronized(choiceLock){
        answer=null
        _problem.value=issue
        try{
            while(answer==null){check(issue.id);choiceLock.wait(250)}
            check(issue.id)
            answer!!
        }finally{_problem.value=null}
    }
    fun abandon(id:String){
        synchronized(lock){
            require(records[id]?.status !in active){"任务仍在执行"}
            require(stages[id].isNullOrEmpty() && referenceUpdates[id].isNullOrEmpty()){"请先重试以完成临时文件或引用清理"}
            records.remove(id);snapshotsByTask.remove(id);done.remove(id);skipped.remove(id)
            cancelled.remove(id);results.remove(id);interactiveTasks.remove(id)
            publish()
        }
    }
    fun submit(kind: TaskKind, sources: List<String>, destination: String? = null, names: Map<String, String> = emptyMap(), interactive:Boolean=false): String {
        require(sources.isNotEmpty()) { "请选择文件" }
        val export = sources == listOf(repo.workspaceId) && kind == TaskKind.COPY
        if (sources.any { it.startsWith("picked:") }) {
            require(kind == TaskKind.COPY && repo.isWorkspace(destination)) { "所选文件仅允许导入工作区" }
        }
        require(export || repo.workspaceId !in sources) { "不能操作工作区根目录" }
        // One task item per top-level entry. Each subtree commits atomically as before;
        // cancelling or retrying the export leaves already completed entries alone.
        val unique = if (export) {
            require(!repo.isWorkspace(destination) && destination != null &&
                repo.roots().any { repo.isDescendant(destination, it.id) }) { "请选择工作区以外的存储目录" }
            FileRepository.validateName(requireNotNull(names[repo.workspaceId]) { "备份文件夹名称无效" })
            repo.operationChildren(repo.workspaceRoot().id).map { it.id }.also {
                require(it.isNotEmpty()) { "工作区为空，无需导出" }
            }
        } else sources.distinct()
        if (kind == TaskKind.DELETE || kind == TaskKind.RESTORE) unique.forEach { trashItem(it) }
        val folders=unique.filter{repo.stat(it)?.isDirectory==true}
        if(folders.isNotEmpty()){
            val roots=folders.toSet()
            for(source in unique){
                var parent=repo.stat(source)?.parentId
                val visited=HashSet<String>()
                while(parent!=null && visited.add(parent)){
                    require(parent !in roots){"请取消父目录或其子项后再操作"}
                    parent=repo.stat(parent)?.parentId
                }
            }
        }
        val identities=unique.associateWith{identity(it)}.toMutableMap()
        val id = UUID.randomUUID().toString()
        synchronized(lock) {
            require(records.values.none{it.status in active}){"已有任务执行中，请稍后再试"}
            val target = if (export) {
                // Keep each backup separate even if two requests share a timestamp.
                val parent = requireNotNull(destination)
                val base = names.getValue(repo.workspaceId)
                val used = repo.list(parent).map { it.name }.toSet()
                var name = base
                var suffix = 1
                while (name in used) name = "$base (${suffix++})"
                repo.create(parent, name, DocumentsContract.Document.MIME_TYPE_DIR).id
            } else destination
            if (target != null) identities[target] = identity(target)
            val task = FileTask(id, kind, unique, target, names,
                total = if (kind == TaskKind.ZIP) 1 else unique.size, isWorkspaceExport = export)
            // Retain just the latest completion for service delivery until the next operation.
            records.values.filter{it.status==TaskStatus.COMPLETED}.map{it.id}.forEach{old->
                records.remove(old);interactiveTasks.remove(old);snapshotsByTask.remove(old);results.remove(old)
                done.remove(old);cancelled.remove(old);stages.remove(old);referenceUpdates.remove(old);skipped.remove(old)
            }
            records[id]=task; done[id]=mutableSetOf(); snapshotsByTask[id]=identities;publish()
        }
        if(interactive)interactiveTasks.add(id)
        cancelled[id] = AtomicBoolean(false)
        launch(id)
        return id
    }

    private fun launch(id: String) {
        try {
            TaskService.start(context)
        } catch (error: Exception) {
            update(id) { it.copy(status = TaskStatus.FAILED, message = "无法启动后台任务：${error.message}") }
            return
        }
        executor.execute { runTask(id) }
    }

    fun cancel(id: String) {
        cancelled.getOrPut(id) { AtomicBoolean(false) }.set(true)
        synchronized(choiceLock) { choiceLock.notifyAll() }
        update(id) { if (it.status == TaskStatus.QUEUED) it.copy(status = TaskStatus.CANCELLED, message = "已取消") else it }
    }

    fun retry(id: String, interactive:Boolean=false) {
        synchronized(lock) {
            val task = records[id] ?: return
            if (task.status !in setOf(TaskStatus.FAILED, TaskStatus.PARTIAL, TaskStatus.CANCELLED, TaskStatus.INTERRUPTED)) return
            require(records.values.none{it.status in active}){"已有任务执行中"}
            val versions=snapshotsByTask[id] ?: throw IOException("旧任务缺少身份记录，请重新选择")
            task.destination?.let{dest->versions[dest]?.takeUnless{it=="missing"}?.let{require(identity(dest)==it){"目标位置已改变，请重新选择"}}}
            task.sources.forEachIndexed{i,source->
                if(i !in done[id].orEmpty() && i !in skipped[id].orEmpty()){
                    require(versions[source]==identity(source) && versions[source]!="missing"){"源文件已改变，请重新选择"}
                }
            }
            if(interactive)interactiveTasks.add(id)
            records[id] = task.copy(status = TaskStatus.QUEUED, bytesDone = 0, bytesTotal = 0, message = "重试未完成项")
            publish()
        }
        cancelled[id] = AtomicBoolean(false)
        sticky.keys.removeIf{it.startsWith("$id:")}
        choices.remove(id)
        launch(id)
    }

    fun resolveConflict(taskId: String, choice: ConflictChoice, applyRemaining: Boolean) {
        if (_conflict.value?.taskId != taskId) return
        val c=_conflict.value ?: return
        if(choice==ConflictChoice.REPLACE && !c.canReplace || choice==ConflictChoice.MERGE && c.kind!="folders")return
        if (applyRemaining) sticky["$taskId:${c.kind}:${c.external}"] = choice
        choices[taskId] = choice
        synchronized(choiceLock) { choiceLock.notifyAll() }
    }

    fun trash(): List<TrashEntry> = synchronized(lock) { trashRecords.values.sortedByDescending { it.deletedAt } }
    private fun task(id: String) = synchronized(lock) { records.getValue(id) }
    private fun check(id: String) { if (cancelled[id]?.get() == true) throw TaskCancelled() }
    private class TaskCancelled : IOException("已取消")
    private class Skipped : IOException("已跳过")

    private fun runTask(id: String) {
        var failures = 0
        var skips = 0
        val errors = mutableListOf<String>()
        val ignore=mutableSetOf<String>()
        try {
            check(id)
            cleanStages(id)
            flushReferences(id)
            update(id) { it.copy(status = TaskStatus.RUNNING, message = "正在处理") }
            val initial = task(id)
            if (initial.bytesTotal == 0L) {
                val remaining = if (initial.kind == TaskKind.ZIP) initial.sources else initial.sources.filterIndexed { index, _ -> synchronized(lock) { done[id]?.contains(index) != true } }
                val bytes = remaining.sumOf { source -> runCatching { sizeOf(source) }.getOrDefault(0L) }
                update(id) { it.copy(bytesTotal = bytes) }
            }
            val work = if (initial.kind == TaskKind.ZIP) listOf(initial.sources.first()) else initial.sources
            work.forEachIndexed { index, source ->
                check(id)
                if (synchronized(lock) { done[id]?.contains(index) == true || skipped[id]?.contains(index)==true }) return@forEachIndexed
                val label=repo.stat(source)?.name ?: source
                update(id){it.copy(message=label)}
                while(true){
                try {
                    check(id)
                    when (initial.kind) {
                        TaskKind.COPY, TaskKind.MOVE -> transfer(id, source, requireNotNull(initial.destination) { "请选择目标文件夹" }, initial.kind == TaskKind.MOVE)
                        TaskKind.TRASH -> if(repo.removable(source))repo.delete(source) else trashOne(id,source)
                        TaskKind.DELETE -> deleteTrash(source)
                        TaskKind.RESTORE -> restore(id, source, initial.destination)
                        TaskKind.RENAME_BATCH -> rename(id, source, initial.names[source] ?: throw IllegalArgumentException("缺少重命名规则"))
                        TaskKind.ZIP -> zip(id, initial.sources, requireNotNull(initial.destination), initial.names["archive"] ?: "Archive.zip")
                        TaskKind.UNZIP -> unzip(id, source, requireNotNull(initial.destination))
                    }
                    synchronized(lock) { done.getOrPut(id) { mutableSetOf() }.add(index) }
                    update(id) { it.copy(completed = synchronized(lock) { done[id]!!.size }) }
                } catch (skip: Skipped) {
                    synchronized(lock){skipped.getOrPut(id){mutableSetOf()}.add(index)}
                    skips++
                    errors.add("${repo.stat(source)?.name ?: source}：已跳过")
                } catch (cancel: TaskCancelled) { throw cancel }
                catch (error: Exception) {
                    val detail=error.message ?: "操作失败"
                    val key=error.javaClass.name+":"+detail
                    val disconnected=listOfNotNull(source,initial.destination).any{repo.removable(it) && repo.stat(it)==null}
                    if(disconnected)throw IOException("外置设备或文件不可用，任务已停止。请重新连接原设备后重试。")
                    if(id in interactiveTasks && initial.kind!=TaskKind.RENAME_BATCH && key !in ignore && !detail.contains("无法恢复原位置")){
                        cleanStages(id)
                        val issue=Problem(id,"$label · $detail",initial.kind==TaskKind.TRASH &&
                            (repo.internal(source) || repo.isWorkspace(source)) && repo.stat(source)!=null)
                        val (decision,similar)=waitForDecision(issue)
                        if(similar)ignore.add(key)
                        if(decision!=Resolution.SKIP){
                            val expected=synchronized(lock){snapshotsByTask[id]?.get(source)}
                            require(expected!=null && expected!="missing" && identity(source)==expected){"源文件已改变，未继续操作"}
                            if(decision==Resolution.RETRY)continue
                            check(id)
                            repo.delete(source)
                            synchronized(lock){done.getValue(id).add(index)}
                            update(id){it.copy(completed=it.completed+1)}
                            break
                        }
                    }
                    failures++
                    errors.add("$label：$detail")
                } finally { cleanStages(id) }
                break
                }
            }
            try { flushReferences(id) } catch (error: Exception) {
                failures++; errors.add("文件操作已完成，引用更新失败；重试将仅同步引用：${error.message}")
            }
            val complete = task(id).completed
            update(id) { it.copy(status = when {
                failures == 0 && skips == 0 -> TaskStatus.COMPLETED
                complete > 0 -> TaskStatus.PARTIAL
                failures > 0 -> TaskStatus.FAILED
                else -> TaskStatus.PARTIAL
            }, message = if (errors.isEmpty()) "已完成" else errors.joinToString("\n")) }
        } catch (_: TaskCancelled) {
            update(id) { it.copy(status = TaskStatus.CANCELLED, message = "已取消；已完成项保留，重试仅处理其余项") }
        } catch (error: Exception) {
            update(id) { it.copy(status = TaskStatus.FAILED, message = error.message ?: "操作失败") }
        } finally {
            runCatching { cleanStages(id) }
            if (_conflict.value?.taskId == id) _conflict.value = null
            sticky.keys.removeIf{it.startsWith("$id:")}
            choices.remove(id)
            blockedReplacement.remove(id)
        }
    }

    private fun sizeOf(id: String): Long {
        val item = repo.stat(id) ?: return 0
        return if (item.isDirectory) repo.list(id).sumOf { sizeOf(it.id) } else item.size.coerceAtLeast(0L)
    }

    private fun conflictChoice(id:String,name:String,source:FileEntry?,found:FileEntry): ConflictChoice {
        val kind=when {
            source==null || source.isDirectory!=found.isDirectory->"mixed"
            found.isDirectory->"folders"
            else->"files"
        }
        val external=repo.removable(found.id)
        val canReplace=id !in blockedReplacement && kind=="files" && task(id).kind!=TaskKind.RENAME_BATCH
        sticky["$id:$kind:$external"]?.let { if(it!=ConflictChoice.REPLACE || canReplace)return it }
        update(id) { it.copy(status = TaskStatus.WAITING_CONFLICT, message = "等待处理同名文件") }
        _conflict.value = TaskConflict(id,name,found.name,kind,external,source,found,canReplace)
        try {
            synchronized(choiceLock) {
                while (!choices.containsKey(id)) { check(id); choiceLock.wait(250) }
            }
            check(id)
            return choices.remove(id)!!
        } finally {
            _conflict.value = null
            update(id) { it.copy(status = TaskStatus.RUNNING, message = "正在处理") }
        }
    }

    private data class Destination(val name: String, val replacedId: String?, val merge:String?=null, val version:String?=null)
    private fun destination(id: String, parent: String, name: String, sourceId: String? = null): Destination {
        FileRepository.validateName(name)
        val found = repo.list(parent).firstOrNull { it.name == name } ?: return Destination(name, null)
        if (found.id == sourceId) throw IOException("源文件与目标相同")
        val source=sourceId?.let(repo::stat)
        val version=identity(found.id)
        return when (conflictChoice(id,name,source,found)) {
            ConflictChoice.MERGE -> Destination(name,null,found.id,version)
            ConflictChoice.SKIP -> throw Skipped()
            ConflictChoice.REPLACE -> Destination(name,found.id,version=version)
            ConflictChoice.KEEP_BOTH -> {
                val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
                val base = name.substring(0, dot)
                val suffix = name.substring(dot)
                val names = repo.list(parent).map { it.name }.toHashSet()
                var number = 1
                var candidate: String
                do { candidate = "$base ($number)$suffix"; number++ } while (candidate in names)
                FileRepository.validateName(candidate)
                Destination(candidate, null)
            }
        }
    }

    private fun stage(id: String, parent: String, mime: String): FileEntry {
        val created = repo.create(parent, ".fm-${UUID.randomUUID()}.partial", mime)
        synchronized(lock) { stages.getOrPut(id) { mutableSetOf() }.add(created.id); publish() }
        return created
    }

    private fun unstage(id: String, uri: String) { synchronized(lock) { stages[id]?.remove(uri); publish() } }
    private fun cleanStages(id: String) {
        val pending = synchronized(lock) { stages[id]?.toList().orEmpty() }
        pending.forEach { uri ->
            if (repo.stat(uri) != null) repo.delete(uri)
            unstage(id, uri)
        }
    }

    private fun commit(id: String, staging: FileEntry, target: Destination): FileEntry {
        check(id)
        // Replacements first enter Trash, so even a failed final rename preserves the prior contents.
        target.replacedId?.let {
            require(identity(it)==target.version){"目标已经改变，请重新确认"}
            if(repo.removable(it))repo.delete(it) else try{trashOne(id,it)}catch(e:TaskCancelled){throw e}catch(e:Exception){blockedReplacement.add(id);throw IOException("原文件无法移入回收站，已禁止替换。重试可保留两份或跳过。",e)}
        }
        val result = repo.rename(staging.id, target.name).also(OwnWrites::published)
        unstage(id, staging.id)
        results.getOrPut(id){mutableListOf()}.add(result.id)
        return result
    }

    private fun copyBytes(id: String, source: FileEntry, target: FileEntry): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        repo.openRead(source.id).use { input -> repo.openWrite(target.id).use { output ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                check(id)
                val n = input.read(buffer)
                if (n < 0) break
                output.write(buffer, 0, n)
                digest.update(buffer, 0, n)
                count += n
                progress(id, n.toLong())
            }
        } }
        val after = repo.stat(source.id) ?: throw IOException("源文件在操作中消失")
        // OpenableColumns.SIZE can be null for streamed documents; still verify all output bytes.
        if ((source.size >= 0 && source.size != count) || (source.modified != 0L && after.modified != source.modified) ||
            (after.size >= 0 && after.size != count)) {
            throw IOException("源文件在复制期间发生变化，请重试")
        }
        // Verify destination bytes before any source deletion, including cross-provider moves.
        val expected = digest.digest()
        if (!expected.contentEquals(hash(id, target.id))) throw IOException("复制内容校验失败，源文件已保留")
        return expected
    }

    private fun hash(id: String, uri: String): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        repo.openRead(uri).use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) { check(id); val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest()
    }

    private fun copyTree(id: String, source: FileEntry, target: FileEntry, paths: MutableMap<String, List<String>>, prefix: List<String> = emptyList(), prepareForMove: Boolean = false, snapshots: MutableMap<String, ByteArray> = linkedMapOf()) {
        check(id)
        require(source.id !in paths) { "文件夹包含循环或重复引用" }
        if (prepareForMove) catalog.prepareMove(source.id)
        paths[source.id] = prefix
        if (source.isDirectory) {
            val children = repo.operationChildren(source.id)
            children.forEach { child ->
                val created = repo.create(target.id, child.name, child.mime)
                copyTree(id, child, created, paths, prefix + child.name, prepareForMove, snapshots)
            }
            if (children.map { it.id }.toSet() != repo.operationChildren(source.id).map { it.id }.toSet()) throw IOException("源文件夹内容发生变化，请重试")
        } else snapshots[source.id] = copyBytes(id, source, target)
        repo.preserveModified(target.id, source.modified)
    }

    private fun verifySources(id: String, snapshots: Map<String, ByteArray>, allPaths: Map<String, List<String>>) {
        allPaths.filterKeys { it !in snapshots }.forEach { (directory, parts) ->
            val expected = allPaths.filterValues { it.size == parts.size + 1 && it.take(parts.size) == parts }.keys
            if (repo.operationChildren(directory).map { it.id }.toSet() != expected) throw IOException("源文件夹内容已改变，原文件夹已保留")
        }
        snapshots.forEach { (source, expected) ->
            if (!expected.contentEquals(hash(id, source))) throw IOException("源文件在操作期间发生变化，原文件已保留")
        }
    }

    private fun resolvePath(root: FileEntry, parts: List<String>): FileEntry {
        var current = root
        parts.forEach { name -> current = repo.operationChildren(current.id).first { it.name == name } }
        return current
    }

    private fun remap(id: String, paths: Map<String, List<String>>, result: FileEntry) {
        queueReferences(id, paths.map { (oldId, parts) -> ReferenceUpdate(oldId, resolvePath(result, parts).id, false) })
    }

    private fun queueReferences(id: String, updates: List<ReferenceUpdate>) {
        synchronized(lock) {
            val pending = referenceUpdates.getOrPut(id) { mutableListOf() }
            updates.filterNot(pending::contains).forEach(pending::add)
            publish()
        }
        // Physical work is already committed. A catalog failure must not cause duplicate moves on retry.
        runCatching { flushReferences(id) }
    }

    private fun flushReferences(id: String) {
        while (true) {
            val update = synchronized(lock) { referenceUpdates[id]?.firstOrNull() } ?: return
            if (update.isTrash) catalog.trashed(update.oldId, update.newId) else catalog.moved(update.oldId, update.newId)
            synchronized(lock) { referenceUpdates[id]?.remove(update); publish() }
        }
    }

    private fun transfer(id: String, sourceId: String, parent: String, move: Boolean, name: String? = null): FileEntry {
        val source = repo.stat(sourceId) ?: throw IOException("源文件不可用")
        require(!source.isDirectory || !repo.isDescendant(parent, sourceId)) { "不能将文件夹复制或移动到自身内部" }
        val target = destination(id, parent, name ?: source.name, sourceId)
        require(target.replacedId == null || !repo.isDescendant(sourceId, target.replacedId)) { "目标文件夹包含源文件，不能替换" }
        if(target.merge!=null){
            val into=target.merge
            require(source.isDirectory && identity(into)==target.version && !repo.isDescendant(sourceId,into)){"无法合并包含源项目的文件夹"}
            var skippedChild=false
            for(child in repo.operationChildren(sourceId)){
                check(id)
                try{transfer(id,child.id,into,move)}
                catch(_:Skipped){skippedChild=true}
            }
            if(skippedChild)throw Skipped()
            if(move)repo.deleteEmpty(sourceId)
            return repo.stat(into) ?: throw IOException("目标设备已断开")
        }
        val staging = stage(id, parent, source.mime)
        val paths = linkedMapOf<String, List<String>>()
        val snapshots = linkedMapOf<String, ByteArray>()
        copyTree(id, source, staging, paths, prepareForMove = move, snapshots = snapshots)
        val result = commit(id, staging, target)
        if (move) {
            // A sibling may have taken minutes to copy; recheck every original before deleting the source tree.
            verifySources(id, snapshots, paths)
            repo.delete(sourceId)
            remap(id, paths, result)
        }
        return result
    }

    private fun trashOne(id: String, sourceId: String): TrashEntry {
        require(!repo.isDescendant(sourceId, repo.trashRoot().id)) { "此文件已在回收站" }
        val source = repo.stat(sourceId) ?: throw IOException("源文件不可用")
        val originalParent = source.parentId ?: throw IOException("不能删除存储根目录")
        val staging = stage(id, repo.trashRoot().id, source.mime)
        val originalPaths = linkedMapOf<String, List<String>>()
        val snapshots = linkedMapOf<String, ByteArray>()
        copyTree(id, source, staging, originalPaths, prepareForMove = true, snapshots = snapshots)
        val saved = repo.rename(staging.id, UUID.randomUUID().toString())
        unstage(id, staging.id)
        val record = TrashEntry(saved.id, sourceId, originalParent, source.name, sizeOf(saved.id), System.currentTimeMillis())
        synchronized(lock) { trashRecords[record.id] = record; trashPaths[record.id] = originalPaths; publish() }
        // Record restoration metadata durably before removing the original.
        verifySources(id, snapshots, originalPaths)
        repo.delete(sourceId)
        queueReferences(id, originalPaths.map { (oldId, parts) -> ReferenceUpdate(oldId, resolvePath(saved, parts).id, true) })
        return record
    }

    private data class SavedItem(val root:TrashEntry,val entry:TrashEntry,val prefix:List<String>,val paths:Map<String,List<String>>)

    // A child is eligible only if both the private path and its recorded relative components match.
    private fun trashItem(source:String):SavedItem {
        val root=trash().firstOrNull{it.id==source || repo.isDescendant(source,it.id)}
            ?: throw IllegalArgumentException("回收站条目不存在")
        require(repo.isDescendant(root.id,repo.trashRoot().id)){"无效回收站路径"}
        val paths=synchronized(lock){trashPaths[root.id]}.orEmpty().ifEmpty{mapOf(root.originalId to emptyList())}
        if(source==root.id)return SavedItem(root,root,emptyList(),paths)
        val file=repo.stat(source) ?: throw IOException("回收站文件不可用")
        val prefix=mutableListOf<String>()
        var cursor=file
        while(cursor.id!=root.id){
            prefix.add(0,cursor.name)
            cursor=cursor.parentId?.let(repo::stat) ?: throw IOException("无效回收站路径")
        }
        val original=paths.entries.first{it.value==prefix}.key
        val parent=paths.entries.first{it.value==prefix.dropLast(1)}.key
        val entry=TrashEntry(source,original,parent,file.name,sizeOf(source),root.deletedAt)
        return SavedItem(root,entry,prefix,paths.filterValues{it.take(prefix.size)==prefix}.mapValues{it.value.drop(prefix.size)})
    }
    fun trashChildren(id:String):List<TrashEntry>{
        trashItem(id)
        return repo.operationChildren(id).map{trashItem(it.id).entry}
    }
    private fun forget(item:SavedItem){
        val root=item.root
        val remaining=if(item.prefix.isEmpty())0L else sizeOf(root.id)
        synchronized(lock){
            if(item.prefix.isEmpty()){
                trashRecords.remove(root.id);trashPaths.remove(root.id)
            } else {
                trashRecords[root.id]=root.copy(size=remaining)
                trashPaths[root.id]=trashPaths.getValue(root.id)-item.paths.keys
            }
            publish()
        }
    }
    private fun deleteTrash(source:String){
        val item=trashItem(source)
        repo.delete(source)
        forget(item)
    }
    private fun restoreParent(item:SavedItem):String {
        fun ensure(uri:String):String {
            repo.stat(uri)?.let{require(it.isDirectory && it.canWrite){"原位置不可写"};return it.id}
            require(uri.startsWith("file:")){"原位置已失去授权"}
            val folder=File(android.net.Uri.parse(uri).path!!)
            val parent=folder.parentFile ?: throw IOException("无法恢复原位置")
            return repo.create(ensure(android.net.Uri.fromFile(parent).toString()),folder.name,DocumentsContract.Document.MIME_TYPE_DIR).id
        }
        var parent=ensure(item.root.originalParentId)
        if(item.prefix.isNotEmpty()){
            for(name in listOf(item.root.name)+item.prefix.dropLast(1)){
                val existing=repo.list(parent).firstOrNull{it.name==name}
                if(existing!=null)require(existing.isDirectory && existing.canWrite){"原位置被占用"}
                parent=existing?.id ?: repo.create(parent,name,DocumentsContract.Document.MIME_TYPE_DIR).id
            }
        }
        return parent
    }
    private fun restore(id:String, source:String, selectedParent:String?){
        val item=trashItem(source)
        val saved=repo.stat(source) ?: throw IOException("回收站文件不可用")
        val parent=selectedParent ?: try {restoreParent(item)}catch(e:Exception){throw IOException("无法恢复原位置，可选择其他位置。"+e.message,e)}
        item.paths.forEach{(oldId,parts)->catalog.prepareRestore(oldId,resolvePath(saved,parts).id)}
        val target=transfer(id,source,parent,true,item.entry.name)
        remap(id,item.paths,target)
        forget(item)
    }

    private fun rename(id: String, sourceId: String, name: String) {
        val source = repo.stat(sourceId) ?: throw IOException("源文件不可用")
        if (source.name == name) return
        val parent=source.parentId ?: throw IOException("不能重命名根目录")
        require(repo.list(parent).none{it.name==name}){"同名文件已存在，请重新预览"}
        val target=Destination(name,null)
        val paths = linkedMapOf<String, List<String>>()
        fun capture(item: FileEntry, path: List<String>) {
            catalog.prepareMove(item.id)
            paths[item.id] = path
            if (item.isDirectory) repo.operationChildren(item.id).forEach { capture(it, path + it.name) }
        }
        capture(source, emptyList())
        check(id)
        target.replacedId?.let { trashOne(id, it) }
        remap(id, paths, repo.rename(sourceId, target.name).also(OwnWrites::published))
    }

    private fun zip(id: String, sources: List<String>, parent: String, name: String) {
        require(name.endsWith(".zip", true)) { "压缩文件名须以 .zip 结尾" }
        sources.forEach { require(!repo.isDescendant(parent, it)) { "压缩文件不能存放在被压缩文件夹内" } }
        val target = Destination(numbered(name,false,repo.list(parent).map{it.name}.toSet()),null)
        val staging = stage(id, parent, "application/zip")
        val seen = HashSet<String>()
        ZipOutputStream(repo.openWrite(staging.id).buffered()).use { zip ->
            fun add(item: FileEntry, path: String) {
                check(id)
                ArchivePaths.segments(path)
                require(seen.add(path)) { "选中的文件含同名条目，请分别压缩或先重命名" }
                zip.putNextEntry(ZipEntry(path + if (item.isDirectory) "/" else "").apply { if (item.modified > 0) time = item.modified })
                if (!item.isDirectory) repo.openRead(item.id).use { input ->
                    val buffer = ByteArray(128 * 1024)
                    var count = 0L
                    while (true) { check(id); val n = input.read(buffer); if (n < 0) break; zip.write(buffer, 0, n); count += n; progress(id, n.toLong()) }
                    val after = repo.stat(item.id)
                    require(count == item.size && after?.size == item.size && after.modified == item.modified) { "源文件在压缩中发生变化" }
                }
                zip.closeEntry()
                if (item.isDirectory) repo.operationChildren(item.id).forEach { add(it, "$path/${it.name}") }
            }
            sources.forEach {
                val item=repo.stat(it) ?: throw IOException("源文件不可用")
                add(item,numbered(item.name,item.isDirectory,seen))
            }
        }
        // Reading to EOF checks each generated entry CRC before publishing the archive.
        ZipInputStream(repo.openRead(staging.id).buffered()).use { zip ->
            val buffer = ByteArray(128 * 1024)
            while (zip.nextEntry != null) { while (true) { check(id); if (zip.read(buffer) < 0) break }; zip.closeEntry() }
        }
        commit(id, staging, target)
    }

    private fun unzip(id: String, sourceId: String, parent: String) {
        val source = repo.stat(sourceId) ?: throw IOException("压缩文件不可用")
        require(source.isArchive()) { "不支持此压缩格式" }
        val selected=task(id).names.keys
        fun wanted(path:String)=selected.isEmpty() || selected.any{path==it || path.startsWith("$it/")}
        val folderName = source.name.substringBeforeLast('.').ifBlank { "Archive" }
        val target = Destination(numbered(folderName,true,repo.list(parent).map{it.name}.toSet()),null)
        val staging = stage(id, parent, DocumentsContract.Document.MIME_TYPE_DIR)
        val folders = mutableMapOf<List<String>, FileEntry>(emptyList<String>() to staging)
        val files = HashSet<List<String>>()
        var entries = 0
        if(!source.name.endsWith(".zip",true)){
            repo.visitArchive(source){member,reader->
                check(id)
                if(!wanted(member.path))return@visitArchive
                val parts=ArchivePaths.segments(member.path)
                val dirs=if(member.directory)parts else parts.dropLast(1)
                var dir=staging
                dirs.indices.forEach { i->
                    val key=dirs.take(i+1)
                    require(key !in files){"文件和目录名称冲突"}
                    dir=folders.getOrPut(key){repo.create(dir.id,dirs[i],DocumentsContract.Document.MIME_TYPE_DIR)}
                }
                if(!member.directory){
                    require(parts !in folders && files.add(parts)){"压缩包内含重复路径"}
                    val output=repo.create(dir.id,parts.last(),FileRepository.mime(parts.last()))
                    repo.openDescriptor(output.id,"wt").use{me.zhanghai.android.libarchive.Archive.readDataIntoFd(reader,it.fd)}
                    val actual=repo.stat(output.id)?.size ?: throw IOException("解压后无法读取")
                    require(member.size<0 || member.size==actual){"解压文件长度不一致"}
                    progress(id,actual)
                }
                entries++
            }
            require(entries>0){"没有可解压的内容"}
            commit(id,staging,target)
            return
        }
        val archiveCopy = File.createTempFile("fm-unzip-", ".zip", context.cacheDir)
        try {
            repo.openRead(sourceId).use { input -> archiveCopy.outputStream().use { output ->
                val buffer = ByteArray(128 * 1024)
                while (true) { check(id); val n = input.read(buffer); if (n < 0) break; output.write(buffer, 0, n) }
            } }
            val expectedEntries = ZipFile(archiveCopy).use { central ->
                val enumeration = central.entries()
                while (enumeration.hasMoreElements()) { check(id); ArchivePaths.segments(enumeration.nextElement().name) }
                central.size()
            }
            // ZipFile validates the central directory; ZipInputStream then verifies each entry CRC.
            ZipInputStream(archiveCopy.inputStream().buffered()).use { zip ->
            while (true) {
                check(id)
                val entry = zip.nextEntry ?: break
                entries++
                val parts = ArchivePaths.segments(entry.name)
                if(!wanted(parts.joinToString("/"))){zip.closeEntry();continue}
                var directory = staging
                val directoryParts = if (entry.isDirectory) parts else parts.dropLast(1)
                directoryParts.indices.forEach { i ->
                    val key = directoryParts.take(i + 1)
                    require(key !in files) { "ZIP 内文件和文件夹名称冲突" }
                    directory = folders.getOrPut(key) { repo.create(directory.id, directoryParts[i], DocumentsContract.Document.MIME_TYPE_DIR) }
                }
                if (!entry.isDirectory) {
                    require(parts !in folders && files.add(parts)) { "ZIP 内包含重复名称" }
                    val output = repo.create(directory.id, parts.last(), FileRepository.mime(parts.last()))
                    repo.openWrite(output.id).use { stream ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) { check(id); val n = zip.read(buffer); if (n < 0) break; stream.write(buffer, 0, n); progress(id, n.toLong()) }
                    }
                }
                zip.closeEntry()
            }
        }
            require(entries == expectedEntries) { "ZIP 目录与内容不一致，文件可能已损坏" }
            commit(id, staging, target)
        } finally {
            archiveCopy.delete()
        }
    }

    private fun progress(id: String, count: Long) {
        synchronized(lock) {
            val record = records.getValue(id)
            records[id] = record.copy(bytesDone = record.bytesDone + count)
            val now = System.currentTimeMillis()
            if (now - lastProgress >= 250) { lastProgress = now; publish() }
        }
    }

    private fun update(id: String, block: (FileTask) -> FileTask) = synchronized(lock) {
        records[id]?.let { records[id] = block(it); publish() }
    }

    private fun publish() {
        _tasks.value = records.values.toList().asReversed()
        val root = JSONObject()
        root.put("tasks", JSONArray(records.values.filterNot{it.status==TaskStatus.COMPLETED}.map { item -> JSONObject().apply {
            put("id", item.id); put("kind", item.kind.name); put("sources", JSONArray(item.sources)); put("destination", item.destination)
            put("names", JSONObject(item.names)); put("status", item.status.name); put("completed", item.completed); put("total", item.total)
            put("workspaceExport", item.isWorkspaceExport)
            put("bytesDone", item.bytesDone); put("bytesTotal", item.bytesTotal); put("message", item.message)
            put("identities",JSONObject(snapshotsByTask[item.id].orEmpty())); put("skips",JSONArray(skipped[item.id].orEmpty().toList()))
            put("references", JSONArray(referenceUpdates[item.id].orEmpty().map { JSONObject().put("old", it.oldId).put("new", it.newId).put("trash", it.isTrash) })); put("done", JSONArray(done[item.id]?.toList().orEmpty())); put("stages", JSONArray(stages[item.id]?.toList().orEmpty()))
        } }))
        root.put("trash", JSONArray(trashRecords.values.map { item -> JSONObject().apply {
            put("paths", JSONObject(trashPaths[item.id].orEmpty().mapValues { JSONArray(it.value) })); put("id", item.id); put("originalId", item.originalId); put("parent", item.originalParentId); put("name", item.name); put("size", item.size); put("deletedAt", item.deletedAt)
        } }))
        val stream = journal.startWrite()
        try { stream.write(root.toString().toByteArray(Charsets.UTF_8)); journal.finishWrite(stream) }
        catch (error: Exception) { journal.failWrite(stream); throw error }
    }

    private fun load() {
        if (!journal.baseFile.exists()) return
        val root = JSONObject(journal.readFully().toString(Charsets.UTF_8))
        val tasks = root.optJSONArray("tasks") ?: JSONArray()
        repeat(tasks.length()) { index ->
            val item = tasks.getJSONObject(index)
            val id = item.getString("id")
            var status = TaskStatus.valueOf(item.getString("status"))
            val interrupted = status in setOf(TaskStatus.RUNNING, TaskStatus.QUEUED, TaskStatus.WAITING_CONFLICT)
            if (interrupted) status = TaskStatus.INTERRUPTED
            val names = item.optJSONObject("names") ?: JSONObject()
            records[id] = FileTask(id, TaskKind.valueOf(item.getString("kind")), strings(item.getJSONArray("sources")),
                item.optString("destination").takeIf { it.isNotBlank() && it != "null" }, names.keys().asSequence().associateWith(names::getString), status,
                item.optInt("completed"), item.optInt("total"), item.optLong("bytesDone"), item.optLong("bytesTotal"),
                if (interrupted) "进程已退出，任务中断；可手动重试未完成项" else item.optString("message"),
                isWorkspaceExport = item.optBoolean("workspaceExport", false))
            item.optJSONObject("identities")?.let { v -> snapshotsByTask[id]=v.keys().asSequence().associateWith(v::getString) }
            val skip=item.optJSONArray("skips")?:JSONArray()
            skipped[id]=(0 until skip.length()).map{skip.getInt(it)}.toMutableSet()
            val refs = item.optJSONArray("references") ?: JSONArray()
            referenceUpdates[id] = (0 until refs.length()).map { refs.getJSONObject(it).let { ref -> ReferenceUpdate(ref.getString("old"), ref.getString("new"), ref.optBoolean("trash")) } }.toMutableList()
            val finished = item.optJSONArray("done") ?: JSONArray()
            done[id] = (0 until finished.length()).map { finished.getInt(it) }.toMutableSet()
            stages[id] = strings(item.optJSONArray("stages") ?: JSONArray()).toMutableSet()
        }
        val trash = root.optJSONArray("trash") ?: JSONArray()
        repeat(trash.length()) { index ->
            val item = trash.getJSONObject(index)
            val record = TrashEntry(item.getString("id"), item.getString("originalId"), item.getString("parent"), item.getString("name"), item.getLong("size"), item.getLong("deletedAt"))
            trashRecords[record.id] = record
            val paths = item.optJSONObject("paths") ?: JSONObject()
            trashPaths[record.id] = paths.keys().asSequence().associateWith { strings(paths.getJSONArray(it)) }
        }
    }

    private fun strings(array: JSONArray): List<String> = (0 until array.length()).map(array::getString)
}
