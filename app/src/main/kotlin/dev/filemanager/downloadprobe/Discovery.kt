package dev.filemanager.downloadprobe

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

/** Suppress only files published by our operations, never unrelated future writes to the same path. */
internal object OwnWrites {
    private val entries = ConcurrentHashMap<String, Pair<Long,Long>>()
    fun published(file: FileEntry) {
        val now = android.os.SystemClock.elapsedRealtime()
        entries.entries.removeIf { it.value.second < now }
        entries[file.id] = file.modified to (now + 120_000)
    }
    fun contains(file: FileEntry): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        val own = entries[file.id] ?: file.parentId?.let(entries::get) ?: return false
        return own.second >= now && (file.id !in entries.keys || own.first == file.modified)
    }
}
