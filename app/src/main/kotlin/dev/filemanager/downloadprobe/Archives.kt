package dev.filemanager.downloadprobe

import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry

internal data class Member(val path:String,val directory:Boolean,val size:Long)

internal fun FileEntry.isArchive()=name.substringAfterLast('.').lowercase() in setOf("zip","rar","7z")

/** Never pass archive paths to the OS. Consumers must create each validated segment under staging. */
internal fun FileRepository.visitArchive(source:FileEntry, visit:(Member,Long)->Unit) {
    openDescriptor(source.id).use { descriptor ->
        val reader=Archive.readNew()
        try {
            // Android can start native libraries in the C locale. Use UTF-8
            // per reader so Chinese paths survive both browsing and extraction.
            Archive.setCharset(reader, Charsets.UTF_8.name().toByteArray())
            when(source.name.substringAfterLast('.').lowercase()){
                "7z"->Archive.readSupportFormat7zip(reader)
                "rar"->{Archive.readSupportFormatRar(reader);Archive.readSupportFormatRar5(reader)}
                "zip"->Archive.readSupportFormatZip(reader)
                else->throw IllegalArgumentException("不支持此压缩格式")
            }
            Archive.readOpenFd(reader,descriptor.fd,65536)
            while(true){
                val entry=Archive.readNextHeader(reader)
                if(entry==0L)break
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                require(!ArchiveEntry.isEncrypted(entry)){"暂不支持加密压缩包"}
                val type=ArchiveEntry.filetype(entry)
                require(type==ArchiveEntry.AE_IFREG || type==ArchiveEntry.AE_IFDIR){"不支持压缩包内的链接或特殊文件"}
                val path=ArchiveEntry.pathnameUtf8(entry) ?: ArchiveEntry.pathname(entry)?.toString(Charsets.UTF_8)
                    ?: throw IllegalArgumentException("文件名无法识别")
                val safe=ArchivePaths.segments(path).joinToString("/")
                visit(Member(safe,type==ArchiveEntry.AE_IFDIR,ArchiveEntry.size(entry)),reader)
            }
        }finally{Archive.readFree(reader)}
    }
}

internal fun numbered(name:String,folder:Boolean,used:Set<String>):String {
    if(name !in used)return name
    val dot=if(folder)name.length else name.lastIndexOf('.').takeIf{it>0}?:name.length
    var n=1
    while(true){
        val candidate="${name.take(dot)} (${n++})${name.drop(dot)}"
        if(candidate !in used)return candidate
    }
}
