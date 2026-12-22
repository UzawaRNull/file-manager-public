package dev.filemanager.downloadprobe

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.file.Files

/** The only filesystem boundary. All callers must invoke these methods on an IO thread. */
class FileRepository(private val context: Context) {
    private val resolver get() = context.contentResolver
    private val grants = context.getSharedPreferences("folder-grants", Context.MODE_PRIVATE)
    private val trashDirectory = File(context.filesDir, "trash")
    // Keep this outside roots(): global discovery, categories and download monitoring
    // must never enumerate private files. Reading the URI does not create the directory.
    private val workspaceDirectory = File(context.filesDir, "workspace")
    private val index get() = (context as? FmApplication)?.index
    val workspaceId: String = Uri.fromFile(workspaceDirectory).toString()

    fun isWorkspace(id: String?): Boolean {
        if (id == null || !id.startsWith("file:")) return false
        val path = Uri.parse(id).path ?: return false
        return File(path).toPath().normalize().startsWith(workspaceDirectory.toPath())
    }

    fun workspaceRoot(): FileEntry {
        val dir = local(workspaceId, true)
        if (!dir.isDirectory && !dir.mkdir() && !dir.isDirectory) throw java.io.IOException("无法创建工作区")
        return entry(dir, null)
    }

    fun workspaceStats(): WorkspaceStats {
        var folders = 0
        var files = 0
        var bytes = 0L
        val pending = java.util.ArrayDeque<String>()
        pending.add(workspaceRoot().id)
        while (pending.isNotEmpty()) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            // Full backup counts hidden entries, including empty directories, regardless of display preferences.
            for (child in operationChildren(pending.removeFirst())) {
                if (child.isDirectory) {
                    folders++
                    pending.add(child.id)
                } else {
                    files++
                    bytes += child.size
                }
            }
        }
        return WorkspaceStats(folders, files, bytes)
    }

    // ACTION_OPEN_DOCUMENT grants individual files for import. Do not turn these
    // into browsable roots or persist access to a user's originals after importing.
    fun pickedId(uri: Uri): String {
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank()) { "请选择有效的文档" }
        return Uri.fromParts("picked", uri.toString(), null).toString()
    }

    private fun pickedUri(id: String): Uri {
        val uri = Uri.parse(Uri.parse(id).schemeSpecificPart)
        require(pickedId(uri) == id) { "无效的文件引用" }
        if (context.checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(),
                Intent.FLAG_GRANT_READ_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("临时读取权限已失效，请重新选择文件")
        }
        return uri
    }

    private fun pickedEntry(id: String): FileEntry? {
        val uri = pickedUri(id)
        val type = resolver.getType(uri)
        require(type != DocumentsContract.Document.MIME_TYPE_DIR) { "请选择文件" }
        return resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (!c.moveToFirst()) return null
            val name = c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) ?: "未命名"
            validateName(name)
            val size = c.getColumnIndex(OpenableColumns.SIZE)
            FileEntry(id, name, null, type ?: mime(name), if (size < 0 || c.isNull(size)) -1L else c.getLong(size),
                0L, isDirectory = false, canWrite = false)
        }
    }

    private fun storageDirectories(): List<File> {
        if (!Environment.isExternalStorageManager()) return emptyList()
        return context.getSystemService(StorageManager::class.java).storageVolumes.mapNotNull { it.directory }
            .distinctBy { it.absolutePath }.filter { it.isDirectory && it.canRead() }
    }

    fun internal(id: String): Boolean {
        val uri = Uri.parse(id)
        if (uri.scheme == "file") return File(uri.path ?: return false).toPath().startsWith(Environment.getExternalStorageDirectory().toPath())
        return uri.authority == "com.android.externalstorage.documents" &&
            DocumentsContract.getTreeDocumentId(uri).startsWith("primary:")
    }

    fun removable(id:String):Boolean {
        val uri=Uri.parse(id)
        if(uri.scheme=="file")return !internal(id) && !File(uri.path!!).toPath().startsWith(context.filesDir.toPath())
        return uri.authority=="com.android.externalstorage.documents" && !internal(id)
    }
    fun deleteEmpty(id:String){
        require(operationChildren(id).isEmpty()){"源文件夹新增了项目，已保留"}
        if(Uri.parse(id).scheme=="file"){
            val file=local(id,true)
            require(file!=trashDirectory && file!=workspaceDirectory && storageDirectories().none{it==file})
            check(file.delete()){"未能移除空目录"}
            if (internal(id)) index?.changed(id)
        }else delete(id)
    }

    fun roots(): List<FileEntry> = storageDirectories().map { entry(it, null) } +
        resolver.persistedUriPermissions.filter { it.isReadPermission && DocumentsContract.isTreeUri(it.uri) }.mapNotNull {
            runCatching { stat(rootDocument(it.uri).toString()) }.getOrNull()
        }

    internal fun trashRoot(): FileEntry {
        if (!trashDirectory.isDirectory && !trashDirectory.mkdirs()) throw java.io.IOException("无法创建回收站")
        return entry(trashDirectory, null)
    }

    private fun rootDocument(uri: Uri): Uri = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))

    fun addTree(uri: Uri) {
        require(DocumentsContract.isTreeUri(uri)) { "请选择文件夹" }
        require(resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }) { "文件夹授权未保存，请重新授权" }
        val root = rootDocument(uri).toString()
        require(stat(root)?.isDirectory == true) { "无法读取授权文件夹" }
        index?.foreground()
    }

    private fun local(id: String, write: Boolean = false): File {
        val uri = Uri.parse(id)
        require(uri.scheme == "file") { "不是本地文件" }
        val file = File(requireNotNull(uri.path)).absoluteFile.toPath().normalize().toFile()
        val privateRoot = trashDirectory.absoluteFile
        val previewRoot=File(context.cacheDir,"preview-work")
        val roots = if (file.toPath().startsWith(workspaceDirectory.toPath())) listOf(workspaceDirectory)
            else storageDirectories() + privateRoot + if(write) emptyList() else listOf(previewRoot)
        val allowedRoot = roots.filter { file.toPath().startsWith(it.toPath()) }.maxByOrNull { it.path.length }
            ?: throw SecurityException("存储权限不足，请重新授权")
        // Never traverse symlinks, including ancestors: a granted folder must not escape its boundary.
        var cursor: File? = file
        while (cursor != null && cursor.toPath().startsWith(allowedRoot.toPath())) {
            if (Files.isSymbolicLink(cursor.toPath())) throw SecurityException("不支持符号链接")
            if (cursor == allowedRoot) break
            cursor = cursor.parentFile
        }
        if (allowedRoot != privateRoot && allowedRoot != workspaceDirectory) {
            val relative = allowedRoot.toPath().relativize(file.toPath()).toString().replace('\\', '/')
            if ((relative == "Android/data" || relative.startsWith("Android/data/") ||
                relative == "Android/obb" || relative.startsWith("Android/obb/"))) {
                throw SecurityException("Android 限制访问此应用专属目录")
            }
        }
        require(file.canonicalFile.toPath().startsWith(allowedRoot.canonicalFile.toPath())) { "路径超出授权范围" }
        return file
    }

    private fun document(id: String): Uri {
        val uri = Uri.parse(id)
        require(uri.scheme == "content" && DocumentsContract.isTreeUri(uri)) { "文件来源未授权" }
        val treeId = DocumentsContract.getTreeDocumentId(uri)
        require(resolver.persistedUriPermissions.any { permission ->
            permission.isReadPermission && permission.uri.authority == uri.authority &&
                DocumentsContract.isTreeUri(permission.uri) && DocumentsContract.getTreeDocumentId(permission.uri) == treeId
        }) { "文件夹授权已失效" }
        return uri
    }

    private fun remember(id: String, parent: String) {
        if (!id.startsWith("content:") || grants.getString(id, null) == parent) return
        // Parent identity is necessary to restore SAF documents without guessing provider-specific IDs.
        grants.edit().putString(id, parent).apply()
    }

    private fun entry(file: File, parent: String? = file.parentFile?.let { Uri.fromFile(it).toString() }): FileEntry {
        val directory = file.isDirectory
        return FileEntry(Uri.fromFile(file).toString(), if (file == workspaceDirectory) "工作区" else file.name.ifEmpty { "手机存储" },
            parent.takeUnless { file == workspaceDirectory },
            if (directory) DocumentsContract.Document.MIME_TYPE_DIR else mime(file.name),
            if (directory) 0 else file.length(), file.lastModified(), directory,
            file.canWrite())
    }

    private fun treeWritable(uri: Uri) = resolver.persistedUriPermissions.any {
        it.isWritePermission && DocumentsContract.isTreeUri(it.uri) && it.uri.authority == uri.authority &&
            DocumentsContract.getTreeDocumentId(it.uri) == DocumentsContract.getTreeDocumentId(uri)
    }

    private fun documentEntry(cursor: android.database.Cursor, id: String, parent: String?, writable: Boolean): FileEntry {
        val name = cursor.getString(1) ?: "未命名"
        val mime = cursor.getString(2) ?: "application/octet-stream"
        val flags = cursor.getInt(5)
        val dir = mime == DocumentsContract.Document.MIME_TYPE_DIR
        val flag = if (dir) DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE else DocumentsContract.Document.FLAG_SUPPORTS_WRITE
        return FileEntry(id, name, parent, mime, if (cursor.isNull(3)) 0 else cursor.getLong(3),
            if (cursor.isNull(4)) 0 else cursor.getLong(4), dir, writable && flags and flag != 0)
    }

    // Only the system external storage provider has the recognized primary:path convention.
    // Do not mirror every indexed SAF record in the unrelated grant preferences.
    private fun primaryParent(uri: Uri): String? {
        if (!internal(uri.toString())) return null
        val doc = DocumentsContract.getDocumentId(uri)
        val root = DocumentsContract.getTreeDocumentId(uri)
        if (doc == root || !doc.startsWith("primary:")) return null
        val parent = doc.substringBeforeLast('/', "primary:")
        if (root != "primary:" && parent != root && !parent.startsWith("$root/")) return null
        return DocumentsContract.buildDocumentUriUsingTree(uri, parent).toString()
    }

    fun stat(id: String): FileEntry? = try {
        if (id.startsWith("picked:")) pickedEntry(id)
        else if (Uri.parse(id).scheme == "file") {
            val file = local(id)
            if (file.exists()) entry(file) else null
        } else {
            val uri = document(id)
            resolver.query(uri, COLUMNS, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return null
                documentEntry(cursor, id, primaryParent(uri) ?: grants.getString(id, null), treeWritable(uri))
            }
        }
    } catch (_: FileNotFoundException) { null } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }

    fun list(parentId: String, onBatch: ((List<FileEntry>) -> Unit)? = null): List<FileEntry> =
        children(parentId, onBatch, false)

    internal fun indexChildren(parentId: String) = children(parentId, null, true)

    private fun children(parentId: String, onBatch: ((List<FileEntry>) -> Unit)?, indexing: Boolean): List<FileEntry> {
        val parent = stat(parentId) ?: throw FileNotFoundException("文件夹不存在或权限已改变")
        require(parent.isDirectory) { "目标不是文件夹" }
        val result=mutableListOf<FileEntry>()
        var threshold=256
        fun append(child:FileEntry){
            if(child.name.startsWith(".fm-") && child.name.endsWith(".partial"))return
            result.add(child)
            if(onBatch!=null && result.size==threshold){
                onBatch(result.toList())
                threshold*=2
            }
        }
        if (Uri.parse(parentId).scheme == "file") {
            val directory = local(parentId)
            val protectedAndroid = directory.name == "Android" && !isWorkspace(parentId)
            (directory.listFiles() ?: throw java.io.IOException("无法读取文件夹")).forEach { file ->
                // Parent was already checked. Do not enumerate storage volumes again for every child.
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (Files.isSymbolicLink(file.toPath()) ||
                    (protectedAndroid && file.name in listOf("data","obb"))) return@forEach
                append(entry(file, parentId))
            }
        } else {
            val uri = document(parentId)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getDocumentId(uri))
            val projection = if (indexing) COLUMNS else arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val writable = indexing && treeWritable(uri)
            resolver.query(children, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val childId = DocumentsContract.buildDocumentUriUsingTree(uri, cursor.getString(0)).toString()
                    if (indexing) {
                        append(documentEntry(cursor, childId, parentId, writable))
                    } else {
                        remember(childId, parentId)
                        stat(childId)?.let(::append)
                    }
                }
                // A loading cursor is not evidence that unlisted children have disappeared.
                if (indexing && (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                        cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR)))
                    throw java.io.IOException("授权文件夹尚未读取完整")
            } ?: throw java.io.IOException("无法读取授权文件夹")
        }
        return if (indexing) result else result.sortedWith(compareBy<FileEntry> { !it.isDirectory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    /** File operations must not silently omit inaccessible or symbolic-link children. */
    internal fun operationChildren(id: String): List<FileEntry> {
        if (Uri.parse(id).scheme != "file") return list(id)
        val children = local(id).listFiles() ?: throw java.io.IOException("无法读取完整文件夹")
        return children.map { file ->
            local(Uri.fromFile(file).toString())
            if (!file.canRead()) throw java.io.IOException("文件夹包含不可读项目：${file.name}")
            entry(file, id)
        }
    }

    fun allFiles(scopeId: String? = null, search: Boolean = false, hidden: Boolean = false,
                 batch: ((List<FileEntry>) -> Unit)? = null): List<FileEntry> {
        val result = mutableListOf<FileEntry>()
        val seen = HashSet<String>()
        val internalRoots = if (scopeId != null) listOfNotNull(stat(scopeId)) else roots().filter { internal(it.id) }
        val pending = java.util.ArrayDeque(internalRoots.sortedBy { it.id.length })
        // The same primary tree can be granted both through SAF and all-files access.
        fun key(id: String): String {
            val uri = Uri.parse(id)
            return when {
                uri.scheme == "file" -> uri.path.orEmpty()
                uri.authority == "com.android.externalstorage.documents" -> DocumentsContract.getDocumentId(uri)
                    .replaceFirst("primary:", Environment.getExternalStorageDirectory().path + "/")
                else -> uri.authority + ":" + DocumentsContract.getDocumentId(uri)
            }
        }
        while (pending.isNotEmpty()) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val directory = pending.removeFirst()
            if (!seen.add(key(directory.id))) continue
            for (item in runCatching { list(directory.id) }.getOrDefault(emptyList())) {
                if ((!hidden && item.name.startsWith(".")) || (!search && Discovery.excluded(item.name))) continue
                if (item.isDirectory) pending.add(item)
                if ((!item.isDirectory || search) && key(item.id) !in seen) {
                    result.add(item)
                    if (result.size % 256 == 0) batch?.invoke(result)
                }
            }
        }
        return result.distinctBy { key(it.id) }
    }

    fun openRead(id: String): InputStream = if (Uri.parse(id).scheme == "file") local(id).inputStream()
        else resolver.openInputStream(if (id.startsWith("picked:")) pickedUri(id) else document(id))
            ?: throw FileNotFoundException("无法读取文件")

    fun openDescriptor(id: String, mode: String = "r"): ParcelFileDescriptor = if (Uri.parse(id).scheme == "file") {
        ParcelFileDescriptor.open(local(id, mode != "r"), ParcelFileDescriptor.parseMode(mode))
    } else resolver.openFileDescriptor(document(id), mode) ?: throw FileNotFoundException("无法打开文件")

    internal fun preserveModified(id: String, modified: Long) {
        // SAF does not define a portable setter for modification time; preserve it where local storage supports it.
        if (modified > 0 && Uri.parse(id).scheme == "file") local(id, true).setLastModified(modified)
    }

    internal fun openWrite(id: String): java.io.OutputStream = ParcelFileDescriptor.AutoCloseOutputStream(openDescriptor(id, "wt"))

    fun create(parentId: String, name: String, mime: String): FileEntry {
        validateName(name)
        val parent = stat(parentId) ?: throw FileNotFoundException("目标文件夹不可用")
        require(parent.isDirectory && parent.canWrite) { "目标文件夹不可写" }
        require(list(parentId).none { it.name == name }) { "已存在同名文件" }
        val id = if (Uri.parse(parentId).scheme == "file") {
            val file = File(local(parentId, true), name)
            check(if (mime == DocumentsContract.Document.MIME_TYPE_DIR) file.mkdir() else file.createNewFile()) { "创建失败" }
            Uri.fromFile(file).toString()
        } else {
            val child = DocumentsContract.createDocument(resolver, document(parentId), mime, name)
                ?: throw java.io.IOException("文件来源拒绝创建")
            // Some providers return a bare document URI. Reattach the persisted tree context.
            DocumentsContract.buildDocumentUriUsingTree(document(parentId), DocumentsContract.getDocumentId(child)).toString()
        }
        remember(id, parentId)
        if (internal(id)) index?.changed(id)
        return stat(id) ?: throw java.io.IOException("创建后无法读取文件")
    }

    fun rename(id: String, name: String): FileEntry {
        validateName(name)
        require(roots().none { it.id == id } && id != Uri.fromFile(trashDirectory).toString()) { "不能重命名存储根目录" }
        val source = stat(id) ?: throw FileNotFoundException("文件不存在或权限已改变")
        val parent = source.parentId ?: throw IllegalArgumentException("不能重命名存储根目录")
        require(list(parent).none { it.name == name && it.id != id }) { "已存在同名文件" }
        val newId = if (Uri.parse(id).scheme == "file") {
            val file = local(id, true)
            val target = File(file.parentFile, name)
            check(file.renameTo(target)) { "重命名失败" }
            Uri.fromFile(target).toString()
        } else {
            val renamed = DocumentsContract.renameDocument(resolver, document(id), name)
                ?: throw java.io.IOException("文件来源不支持重命名")
            DocumentsContract.buildDocumentUriUsingTree(document(id), DocumentsContract.getDocumentId(renamed)).toString()
        }
        remember(newId, parent)
        if (internal(id)) index?.moved(id, newId)
        return stat(newId) ?: throw java.io.IOException("重命名后无法读取文件")
    }

    /** Low-level permanent removal; normal UI deletion must submit TaskKind.TRASH. */
    fun delete(id: String) {
        if (Uri.parse(id).scheme == "file") {
            val file = local(id, true)
            require(file != trashDirectory && file != workspaceDirectory && storageDirectories().none { it == file }) { "不能删除存储根目录" }
            if (file.isDirectory) operationChildren(id).forEach { delete(it.id) }
            if (file.exists() && !file.delete()) throw java.io.IOException("无法删除：${file.name}")
        } else {
            require(roots().none { it.id == id }) { "不能删除授权根目录" }
            if (!DocumentsContract.deleteDocument(resolver, document(id))) throw java.io.IOException("文件来源拒绝删除")
        }
        if (internal(id)) index?.changed(id)
    }

    internal fun isDescendant(candidate: String, ancestor: String): Boolean {
        if (candidate == ancestor) return true
        if (Uri.parse(candidate).scheme == "file" && Uri.parse(ancestor).scheme == "file") {
            return local(candidate).toPath().startsWith(local(ancestor).toPath())
        }
        var current: String? = candidate
        val visited = HashSet<String>()
        while (current != null && visited.add(current)) {
            if (current == ancestor) return true
            current = stat(current)?.parentId
        }
        return false
    }

    companion object {
        private val COLUMNS = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_FLAGS)
        fun validateName(name: String) {
            require(name.isNotBlank() && name != "." && name != ".." && !name.contains('/') && !name.contains('\\') &&
                !name.contains('\u0000') && name.length <= 255) { "名称无效，请勿使用路径分隔符" }
        }
        fun mime(name: String): String = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
    }
}
