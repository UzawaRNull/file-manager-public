package dev.filemanager.downloadprobe

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.UUID

/** Persistent versioned references. Clearing/expiration never changes original files (SEND-04). */
class DeliveryCatalog(private val context: Context, private val repo: FileRepository) {
    private val prefs = context.getSharedPreferences("delivery_catalog", Context.MODE_PRIVATE)
    private val preparedMoves = HashMap<String, String>().apply {
        val saved = runCatching { JSONObject(prefs.getString("pending_versions", "{}")!!) }.getOrElse { JSONObject() }
        saved.keys().asSequence().forEach { put(it, saved.getString(it)) }
    }
    private fun savePrepared() { saveJson("pending_versions", JSONObject(preparedMoves as Map<*, *>)) }
    private data class Reference(val entry: DeliveryEntry, val version: String)
    // Arrival observations enrich discovery. They never constrain eligibility or trigger backfill.
    fun recent(): List<DeliveryEntry> = synchronized(lock) {
        read("recent").filterNot { repo.isWorkspace(it.entry.id) }.sortedByDescending { it.entry.time }.map { r ->
            r.entry.copy(available = matches(r.entry.id, r.version))
        }
    }

    private val index get() = (context.applicationContext as FmApplication).index

    /** Synchronous provider clients share the same grant-filtered snapshot as the app. */
    fun discover(): List<FileEntry> = index.read()

    fun recordDownload(id: String, time: Long = System.currentTimeMillis(), source: String = "",
        expected: String? = null): String? = synchronized(lock) {
        if (repo.isWorkspace(id)) return@synchronized null
        val file = file(id)
        val version = signature(id)
        // Bind the notice to this exact revision, even if the same path is overwritten next.
        if (expected != null && expected != (if (version.startsWith("local:")) version else observedVersion(file)))
            throw FileNotFoundException("文件正在变化，请稍后重试")
        write("recent", read("recent").filter { it.entry.id != id } + Reference(DeliveryEntry(id, file.name, time, true, source), version))
        val token = documentId(id, version)
        changed()
        index.changed(id)
        token
    }

    val deadline get() = prefs.getLong("deadline", 0L)
    val duration get() = prefs.getLong("duration", 600_000L)
    fun setDuration(ms: Long, preserveCurrent: Boolean = false) = synchronized(lock) {
        require(ms in 0..(Long.MAX_VALUE - System.currentTimeMillis()))
        val entries = active()
        prefs.edit().putLong("duration", ms).apply()
        if (!preserveCurrent && entries.isNotEmpty()) storeQueue(entries, ms)
    }
    private fun active(): List<Reference> {
        val entries = read("queue")
        if (entries.isEmpty()) return entries
        if (!prefs.contains("deadline")) storeQueue(entries, duration)
        if (deadline != 0L && System.currentTimeMillis() >= deadline) {
            storeQueue(emptyList(), duration)
            return emptyList()
        }
        return entries
    }
    // At most twenty descriptors pin verified local identities during this process. This lets
    // a new share see an in-place edit without ever transferring an older reader grant.
    // Without this proof (restart, removable storage, SAF), keep strict version checks.
    private val pins=mutableMapOf<String,ParcelFileDescriptor>()
    private fun releaseExcept(ids:Set<String>){
        (pins.keys-ids).forEach{runCatching{pins.remove(it)?.close()}}
    }
    internal fun releasePins()=synchronized(lock){releaseExcept(emptySet())}
    private fun verifyStaged(ref:Reference):Reference?{
        val id=ref.entry.id
        if(!id.startsWith("file:") || repo.removable(id))return ref.takeIf{matches(id,it.version)}
        return runCatching{
            val current=repo.openDescriptor(id,"r")
            try{
                val version=localSignature(current)
                val pinned=pins[id]
                if(version==ref.version){
                    if(pinned==null && pins.size<20)pins[id]=ParcelFileDescriptor.dup(current.fileDescriptor)
                    ref
                } else if(pinned!=null && localSignature(pinned)==version)ref.copy(version=version)
                else null
            } finally{current.close()}
        }.getOrNull()
    }
    private fun storeQueue(refs: List<Reference>, interval: Long = prefs.getLong("session", duration)) {
        releaseExcept(refs.map{it.entry.id}.toSet())
        val ms = if (refs.isEmpty()) duration else interval
        val now = System.currentTimeMillis()
        val end = if (refs.isEmpty() || ms == 0L) 0L else now + minOf(ms, Long.MAX_VALUE - now)
        val edit = prefs.edit().putLong("session", ms).putLong("deadline", end)
        check(edit.putString("queue", encode(refs)).commit()) { "无法保存暂存区" }
        changed()
    }
    fun renew() = synchronized(lock) { active().takeIf { it.isNotEmpty() }?.let { storeQueue(it) }; Unit }
    fun queue(): List<DeliveryEntry> = synchronized(lock) {
        var slots = 20
        val refs=active()
        val updated=refs.toMutableList()
        val entries=refs.mapIndexed {index,ref->
            val proof=verifyStaged(ref)
            if(proof!=null)updated[index]=proof
            val valid=proof!=null
            ref.entry.copy(available = valid && slots-- > 0, source = if (!valid) "文件已移动、删除或无权读取" else if (slots < 0) "等待空位" else "")
        }
        releaseExcept(entries.filter{it.available}.map{it.id}.toSet())
        if(updated!=refs)write("queue",updated)
        entries
    }

    class Capacity(val count: Int) : IllegalStateException("将移除最早暂存的 $count 项，原文件保留。")
    fun enqueue(ids: List<String>, confirmed: Int = 0) = synchronized(lock) {
        val requested = ids.distinct()
        require(requested.size in 1..20) { "最多暂存 20 个文件" }
        val now = System.currentTimeMillis()
        val additions = requested.map { id ->
            val file = file(id)
            Reference(DeliveryEntry(id, file.name, now, true), signature(id))
        }
        val old = active()
        val valid = queue().filter { it.available && it.id !in requested }
        val excess = (valid.size + additions.size - 20).coerceAtLeast(0)
        if (excess > confirmed) throw Capacity(excess)
        val remove = valid.takeLast(excess).map { it.id }.toSet() + requested
        (context as? FmApplication)?.getSharedPreferences("settings",0)?.edit()?.remove("dismissed")?.apply()
        releaseExcept(pins.keys-requested.toSet())
        additions.forEach{verifyStaged(it)}
        storeQueue(additions + old.filterNot { it.entry.id in remove }, if (old.isEmpty()) duration else prefs.getLong("session",duration))
    }
    fun removeQueue(id: String) = synchronized(lock) { storeQueue(active().filterNot { it.entry.id == id }) }
    fun clearQueue() = synchronized(lock) { storeQueue(emptyList()) }

    /** Capture before mutation so a stale path reference cannot be rebound to a replacement file. */
    fun prepareMove(id: String) = synchronized(lock) {
        preparedMoves.remove(id)
        if (repo.stat(id)?.isDirectory == false) preparedMoves[id] = signature(id)
        savePrepared()
    }
    // Update exact directory references only after the engine commits a move or deletion.
    internal val workspaceMoves = java.util.concurrent.CopyOnWriteArraySet<(String, FileEntry) -> Unit>()

    private fun locationChange(old:String, replacement:String?) {
        val settings=context.getSharedPreferences("settings",Context.MODE_PRIVATE)
        val editor=settings.edit()
        if (repo.isWorkspace(old) && replacement != null && repo.isWorkspace(replacement)) {
            for (key in listOf("lastWorkspace","last")) {
                if (settings.getString(key,null)==old) editor.putString(key,replacement)
            }
        }
        for(key in listOf("favorites","tabs")){
            val ids=settings.getString(key,"").orEmpty().lines()
            if(old !in ids)continue
            if(key=="favorites"){
                if(replacement==null || repo.isWorkspace(replacement))continue
                settings.getString("alias:$old",null)?.let{editor.putString("alias:$replacement",it).remove("alias:$old")}
            }
            val next=ids.mapNotNull{if(it==old)replacement else it}
            editor.putString(key,(if(key=="tabs")next else next.distinct()).joinToString("\n"))
        }
        editor.apply()
    }
    fun trashed(originalId: String, trashId: String) = synchronized(lock) {
        index.changed(originalId)
        pins.remove(originalId)?.close()
        locationChange(originalId,null)
        val previous = preparedMoves[originalId] ?: return@synchronized
        val links = json("trash_links")
        links.put(trashId, JSONObject().put("originalId", originalId).put("originalVersion", previous).put("trashVersion", signature(trashId)))
        saveJson("trash_links", links)
        preparedMoves.remove(originalId); savePrepared()
        changed()
    }
    fun prepareRestore(originalId: String, trashId: String) = synchronized(lock) {
        preparedMoves.remove(originalId)
        val record = json("trash_links").optJSONObject(trashId) ?: run { savePrepared(); return@synchronized }
        if (record.optString("originalId") == originalId && matches(trashId, record.optString("trashVersion")))
            preparedMoves[originalId] = record.getString("originalVersion")
        savePrepared()
    }
    fun moved(oldId: String, newId: String) = synchronized(lock) {
        index.moved(oldId, newId)
        pins.remove(oldId)?.close()
        // A verified private move may follow an existing private tab, never a public favorite.
        val privateMove = repo.isWorkspace(oldId) && repo.isWorkspace(newId)
        locationChange(oldId,newId.takeIf { privateMove || repo.internal(it) })
        if (privateMove && oldId !in preparedMoves) {
            repo.stat(newId)?.takeIf { it.isDirectory }?.let { folder ->
                workspaceMoves.forEach { it(oldId,folder) }
            }
        }
        val previous = preparedMoves[oldId] ?: return@synchronized
        val newFile = file(newId)
        val newVersion = signature(newId)
        val privateTarget = repo.isWorkspace(newId)
        listOf("recent", "queue").forEach { key ->
            write(key, read(key).mapNotNull { ref ->
                when {
                    ref.entry.id != oldId || ref.version != previous -> ref
                    privateTarget && key == "recent" -> null
                    else -> Reference(ref.entry.copy(id = newId, name = newFile.name), newVersion)
                }
            }.distinctBy { it.entry.id })
        }
        val mapping = json("documents")
        mapping.keys().asSequence().toList().forEach { token ->
            val ref = mapping.optJSONObject(token)
            if (ref?.optString("id") == oldId && ref.optString("version") == previous) {
                // A grant issued while public cannot silently follow a file into private storage.
                // Explicit sharing or staging in the workspace can issue a fresh grant.
                if (privateTarget && !repo.isWorkspace(oldId)) mapping.remove(token)
                else mapping.put(token, JSONObject().put("id", newId).put("version", newVersion))
            }
        }
        saveJson("documents", mapping); preparedMoves.remove(oldId); savePrepared(); changed()
    }

    // Issue picker tokens in a single write, avoiding quadratic preference rewrites on large listings.
    fun pickerRows(): List<Pair<String,FileEntry>> {
        val visible = discover()
        val signed = visible.mapNotNull { f ->
            runCatching {
                val uri = Uri.parse(f.id)
                val version = if (uri.scheme == "file") localSignature(Os.stat(uri.path!!)) else signature(f.id)
                f to version
            }.getOrNull()
        }
        return synchronized(lock) {
            val mapping = json("documents")
            val index = mapping.keys().asSequence().associateBy { key ->
                val ref = mapping.getJSONObject(key)
                ref.getString("id") to ref.getString("version")
            }
            var dirty = false
            val result = signed.map { (f,v) ->
                val token = index[f.id to v] ?: ("file-" + UUID.randomUUID()).also {
                    mapping.put(it, JSONObject().put("id",f.id).put("version",v))
                    dirty = true
                }
                token to f
            }
            if (dirty) saveJson("documents",mapping)
            result
        }
    }

    fun documentIdFor(rootId: String, fileId: String): String = synchronized(lock) {
        if (rootId !in setOf("recent", "queue")) throw FileNotFoundException("无效的文件来源")
        if (rootId == "recent") {
            if (repo.isWorkspace(fileId)) throw FileNotFoundException("工作区文件不在最近文件中")
            return@synchronized documentId(fileId)
        }
        if (queue().none { it.id == fileId && it.available }) throw FileNotFoundException("暂存已失效")
        val ref=active().first{it.entry.id==fileId}
        "stage-" + documentId(fileId,ref.version)
    }
    fun documentId(fileId: String): String = synchronized(lock) { file(fileId); documentId(fileId, signature(fileId)) }
    private fun documentId(id: String, version: String): String {
        val mapping = json("documents")
        mapping.keys().asSequence().firstOrNull { token -> mapping.optJSONObject(token)?.let { it.optString("id") == id && it.optString("version") == version } == true }?.let { return it }
        val token = "file-" + UUID.randomUUID().toString()
        mapping.put(token, JSONObject().put("id", id).put("version", version)); saveJson("documents", mapping)
        return token
    }
    fun resolve(documentId: String): String = synchronized(lock) {
        val ref = documentReference(documentId)
        if (!matches(ref.first, ref.second)) throw FileNotFoundException("文件已移动、替换、修改或权限已改变")
        ref.first
    }
    private fun documentReference(token: String): Pair<String, String> {
        val raw = token.removePrefix("stage-")
        val ref = json("documents").optJSONObject(raw) ?: throw FileNotFoundException("无效的文件引用")
        val id = ref.optString("id"); val version = ref.optString("version")
        if (id.isBlank() || version.isBlank()) throw FileNotFoundException("文件引用需要重新选取")
        if (token != raw && active().none { it.entry.id == id && it.version == version })
            throw FileNotFoundException("暂存已过期或移除")
        return id to version
    }

    /** Validate the opened descriptor itself so replacing a pathname cannot inherit a prior grant. */
    fun openDocument(token: String, signal: CancellationSignal? = null): ParcelFileDescriptor = synchronized(lock) {
        signal?.throwIfCanceled()
        val (id, expected) = documentReference(token)
        file(id)
        if (Uri.parse(id).scheme == "file") {
            val descriptor = repo.openDescriptor(id, "r")
            try {
                if (localSignature(descriptor) != expected) throw FileNotFoundException("文件已被修改或替换，请重新选择")
                descriptor
            } catch (error: Exception) { descriptor.close(); throw error }
        } else {
            // A SAF URI need not expose a persistent inode or seekable FD. Verify a temporary
            // snapshot before granting it; the receiver never gets bytes from a reused URI.
            val scratch = File.createTempFile("delivery-", ".tmp", context.cacheDir)
            try {
                val before = file(id)
                val hash = MessageDigest.getInstance("SHA-256")
                repo.openRead(id).use { input -> scratch.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) { signal?.throwIfCanceled(); val count = input.read(buffer); if (count < 0) break; output.write(buffer, 0, count); hash.update(buffer, 0, count) }
                } }
                val after = file(id)
                if (before.size != after.size || before.modified != after.modified || safSignature(id, after, hash.digest()) != expected)
                    throw FileNotFoundException("文件已被修改或替换，请重新选择")
                ParcelFileDescriptor.open(scratch, ParcelFileDescriptor.MODE_READ_ONLY)
            } finally { scratch.delete() }
        }
    }

    private fun file(id: String): FileEntry {
        val file = repo.stat(id) ?: throw FileNotFoundException("文件不存在或没有访问权限")
        if (file.isDirectory) throw FileNotFoundException("仅支持文件交付")
        return file
    }
    internal fun editVersion(id: String) = signature(id)

    /** Atomic saves replace the inode. Advance only a previously valid stage reference.
     * Do not extend its deadline or rebind read grants issued before the edit. */
    internal fun edited(id: String, before: String, after: String) = synchronized(lock) {
        index.changed(id)
        pins.remove(id)?.close()
        val queue = active()
        if (queue.any { it.entry.id == id && it.version == before }) {
            write("queue", queue.map {
                if (it.entry.id == id && it.version == before) it.copy(version = after) else it
            })
            changed()
        }
    }

    private fun signature(id: String): String {
        val before = file(id)
        if (Uri.parse(id).scheme == "file") return repo.openDescriptor(id, "r").use { localSignature(it) }
        val hash = MessageDigest.getInstance("SHA-256")
        repo.openRead(id).use { input -> val buffer = ByteArray(64 * 1024); while (true) { val count = input.read(buffer); if (count < 0) break; hash.update(buffer, 0, count) } }
        val after = file(id)
        if (before.size != after.size || before.modified != after.modified) throw FileNotFoundException("文件正在变化，请稍后重试")
        return safSignature(id, after, hash.digest())
    }
    internal fun observedVersion(file: FileEntry): String = if (Uri.parse(file.id).scheme == "file")
        repo.openDescriptor(file.id, "r").use { localSignature(it) }
    else "saf-observation:${file.id}:${file.size}:${file.modified}"
    private fun localSignature(descriptor: ParcelFileDescriptor) = localSignature(Os.fstat(descriptor.fileDescriptor))
    private fun localSignature(stat: android.system.StructStat): String {
        val base = "local:${stat.st_dev}:${stat.st_ino}:${stat.st_size}"
        return "$base:${stat.st_mtim.tv_sec}:${stat.st_mtim.tv_nsec}:${stat.st_ctim.tv_sec}:${stat.st_ctim.tv_nsec}"
    }
    private fun safSignature(id: String, file: FileEntry, digest: ByteArray) = "saf:$id:${file.size}:${file.modified}:${digest.joinToString("") { "%02x".format(it) }}"
    private fun matches(id: String, version: String) = version.isNotBlank() && runCatching { signature(id) == version }.getOrDefault(false)
    private fun json(key: String) = runCatching { JSONObject(prefs.getString(key, "{}")!!) }.getOrElse { JSONObject() }
    private fun saveJson(key: String, value: JSONObject) { check(prefs.edit().putString(key, value.toString()).commit()) { "无法保存文件引用" } }
    private fun read(key: String): List<Reference> = runCatching {
        val array = JSONArray(prefs.getString(key, "[]"))
        (0 until array.length()).map { index -> array.getJSONObject(index).let { Reference(DeliveryEntry(it.getString("id"), it.getString("name"), it.getLong("time"), false, it.optString("source")), it.optString("version")) } }
    }.getOrDefault(emptyList())
    private fun encode(entries: List<Reference>): String {
        val array = JSONArray()
        entries.forEach { ref -> val it = ref.entry; array.put(JSONObject().put("id", it.id).put("name", it.name).put("time", it.time).put("source", it.source).put("version", ref.version)) }
        return array.toString()
    }
    private fun write(key: String, entries: List<Reference>) {
        check(prefs.edit().putString(key, encode(entries)).commit()) { "无法保存文件列表" }
    }
    private fun changed() { (context as? FmApplication)?.stageAlerts?.update(); listOf("recent", "queue").forEach { context.contentResolver.notifyChange(DocumentsContract.buildChildDocumentsUri(DeliveryDocumentsProvider.AUTHORITY, it), null) } }
    companion object { private val lock = Any() }
}
