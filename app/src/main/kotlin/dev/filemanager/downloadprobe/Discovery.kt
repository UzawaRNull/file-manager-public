package dev.filemanager.downloadprobe

import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import java.util.concurrent.ConcurrentHashMap

internal object Discovery {
    val categories = listOf("文档","图片","视频","音频","压缩包","安装包")
    fun kind(file: FileEntry): String {
        val ext = file.name.substringAfterLast('.', "").lowercase()
        return when {
            file.isDirectory -> "文件夹"
            ext in listOf("apk","apks","xapk","apkm") -> "安装包"
            ext in listOf("zip","rar","7z","tar","gz","bz2","xz","tgz") -> "压缩包"
            file.mime.startsWith("image/") -> "图片"
            file.mime.startsWith("video/") -> "视频"
            file.mime.startsWith("audio/") -> "音频"
            file.mime.startsWith("text/") || ext in listOf("doc","docx","xls","xlsx","ppt","pptx","pdf","odt","rtf","csv","md","json","xml") -> "文档"
            else -> "其他"
        }
    }

    fun excluded(name: String) = DownloadReadiness.isTemporary(name) ||
        name.lowercase() in setOf("cache","caches","logs","thumbnails","thumbs.db","desktop.ini","lost.dir","trash","tmp","temp") ||
        name.endsWith(".log",true) || name.endsWith("~")

    fun capture(file: FileEntry) = file.name.lowercase().let {
        it.startsWith("screenshot") || it.startsWith("screenrecord") || it.startsWith("截屏") || it.startsWith("录屏")
    } || listOf("/dcim/camera/", "/screenshots/", "/screenrecordings/").any { file.id.contains(it,true) }
}

/** File and SAF representations of the same publication must agree. A staged directory
 * rename can expose a whole extracted tree in one operation. Inspect ancestors, never walk it. */
internal object OwnWrites {
    private data class Publication(val directory: Boolean, val modified: Long, val time: Long, val expires: Long)
    private val entries = ConcurrentHashMap<String, Publication>()
    private fun key(id: String): String? {
        val uri = Uri.parse(id)
        if (uri.scheme == "file") {
            val prefix = Environment.getExternalStorageDirectory().path + "/"
            return uri.path?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)
        }
        if (uri.authority != "com.android.externalstorage.documents" || !DocumentsContract.isTreeUri(uri)) return null
        return DocumentsContract.getDocumentId(uri).takeIf { it.startsWith("primary:") }?.removePrefix("primary:")
    }
    fun published(file: FileEntry) {
        val path = key(file.id) ?: return
        val now = SystemClock.elapsedRealtime()
        entries.entries.removeIf { it.value.expires < now }
        entries[path] = Publication(file.isDirectory, file.modified, System.currentTimeMillis(), now + 120_000)
    }
    fun contains(file: FileEntry): Boolean {
        val path = key(file.id) ?: return false
        val now = SystemClock.elapsedRealtime()
        var parent = path
        while (parent.isNotEmpty()) {
            val own = entries[parent]
            if (own != null && own.expires >= now &&
                (if (parent == path) own.modified == file.modified
                else own.directory && file.modified <= own.time)) return true
            parent = parent.substringBeforeLast('/', "")
        }
        return false
    }
}
