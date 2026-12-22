package dev.filemanager.downloadprobe.ui

import dev.filemanager.downloadprobe.*
import java.time.*
import java.time.temporal.ChronoUnit

internal fun durationMillis(value: String, unit: Int): Long? {
    val scale = listOf(60_000L, 3_600_000L, 86_400_000L).getOrNull(unit) ?: return null
    // A deadline is an absolute timestamp. Leave headroom for future renewals.
    val amount = value.toLongOrNull()?.takeIf { it in 1..Long.MAX_VALUE / 2 / scale }
    return amount?.times(scale)
}

internal data class Search(val text:String, val types:Set<String>, val min:Long?, val max:Long?, val from:Long?, val until:Long?, val category:String="") {
    val empty = text.isBlank() && types.isEmpty() && min==null && max==null && from==null && until==null
    fun apply(files:List<FileEntry>):List<FileEntry> {
        val value=text.trim()
        val words=value.split(Regex("\\s+"))
        return files.filter { f ->
            val kind=Discovery.kind(f)
            val format=when(val ext=f.name.substringAfterLast('.',"").uppercase()){
                "DOC","DOCX"->"Word";"XLS","XLSX"->"Excel";"PPTX"->"PPT";"JPEG"->"JPG";"WEBP"->"WebP";else->ext
            }
            (category.isEmpty() || category==kind) && (types.isEmpty() || kind in types || !f.isDirectory && format in types) &&
                words.all { f.name.contains(it,true) } && (min==null || f.size>=min) && (max==null || f.size<=max) &&
                (from==null || f.modified>=from) && (until==null || f.modified<until)
        }.sortedWith(compareBy<FileEntry> { when { it.name.equals(value,true)->0;it.name.startsWith(value,true)->1;else->2 } }.thenByDescending{it.modified})
    }
}

internal fun sortEntries(files:List<FileEntry>,sort:String,ascending:Boolean):List<FileEntry> =
    files.sortedWith(compareBy<FileEntry>{ !it.isDirectory }.thenComparator { a,b ->
        val order=when {
            sort=="修改时间" -> a.modified.compareTo(b.modified)
            a.isDirectory -> 0
            sort=="大小" -> a.size.compareTo(b.size)
            sort=="类型" -> typeLabel(a).compareTo(typeLabel(b))
            else -> 0
        }
        (if(order==0)a.name.compareTo(b.name,true) else order) * if(ascending)1 else -1
    })

internal fun day(time:Long)=Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
internal fun period(time:Long,today:LocalDate=LocalDate.now())=when(ChronoUnit.DAYS.between(day(time),today)){
    0L->"今天";1L->"昨天";in 2..6->"近 7 天";in 7..29->"近 30 天";else->"更早"
}

internal fun modules(files:List<FileEntry>):List<List<FileEntry>> {
    val groups=mutableListOf<MutableList<FileEntry>>()
    for(file in files) {
        val last=groups.lastOrNull()?.lastOrNull()
        if(last==null || day(last.arrival)!=day(file.arrival) || last.arrival-file.arrival>300000L ||
            last.source.ifBlank{last.parentId.orEmpty()}!=file.source.ifBlank{file.parentId.orEmpty()}) groups.add(mutableListOf())
        groups.last().add(file)
    }
    return groups
}
