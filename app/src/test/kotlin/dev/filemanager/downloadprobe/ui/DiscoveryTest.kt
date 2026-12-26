package dev.filemanager.downloadprobe.ui

import dev.filemanager.downloadprobe.*
import org.junit.Assert.*
import org.junit.Test
import java.time.*

class DiscoveryTest {
    private fun sample(name:String, time:Long=0, folder:String="QQ", dir:Boolean=false)=
        FileEntry("$folder/$name",name,folder,"application/pdf",100,time,dir,true)

    @Test fun adjacentGapsAndMidnight() {
        val t=LocalDate.of(2026,12,15).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val files=listOf(sample("new",t+700000),sample("exact",t+400000),sample("gap",t+99999),
            sample("camera",t+88888,"相机"),sample("again",t),sample("yesterday",t-1))
        assertEquals(listOf(2,1,1,1,1),modules(files).map{it.size})
    }

    @Test fun pageKeepsFullGroupOrderAndDetectsNewHead() {
        val entries = (10 downTo 1).map { sample("$it.pdf", it.toLong()) }
        val recent = DiscoveryPage(entries, recent = true)
        assertEquals(10, recent.groups.single().size)
        assertEquals(entries, recent.selection(entries.reversed().map { it.id }.toSet()))
        assertFalse(DiscoveryPage(entries.drop(1), true).hasNewerHead(recent))
        assertTrue(DiscoveryPage(listOf(sample("new.pdf", 11)) + entries, true).hasNewerHead(recent))
        assertEquals(entries.take(1), recent.selection(setOf("missing", entries.first().id)))
    }

    @Test fun categoryUsesPhysicalParentAndRecentUsesSource() {
        val rows = listOf(sample("same.pdf", 4, "left"), sample("same.pdf", 3, "right"),
            sample("again.pdf", 2, "left")).map { it.copy(source = "QQ") }
        assertEquals(listOf(2, 1), DiscoveryPage(rows).groups.map { it.size })
        assertEquals(listOf(3), DiscoveryPage(rows, true).groups.map { it.size })
    }
    @Test fun expandedModuleFollowsNewHeadButNotAnotherModuleFromSameFolder() {
        val entries = (10 downTo 1).map { sample("$it.pdf", it.toLong()) }
        val page = DiscoveryPage(entries, true)
        val updated = DiscoveryPage(listOf(sample("other", 400000),sample("fresh", 11)) + entries, true, page)
        val headers = updated.rows(false, mapOf(entries.first().id to true)).items.filterIsInstance<PageRow.Header>()
        assertEquals(2, headers.size)
        assertEquals(entries.first().id, headers.last().id)
        assertTrue(headers.last().open)
        assertNotEquals(headers.first().id, headers.last().id)
    }

    @Test fun refreshPublishesExpandedRowsBeforeTheFirstLayout() {
        val files = (30 downTo 1).map { sample("$it.txt", it.toLong()) }
        val open = mapOf(files.first().id to true)
        val original = DiscoveryPage(files, true)
        val before = original.rows(false, open)
        val after = DiscoveryPage(files.map { it.copy(size = it.size + 1) }, true, original, open, false)
        assertEquals(open, after.expansion)
        assertEquals(before.items.map { it.key }, checkNotNull(after.layout).items.map { it.key })
        assertEquals(30, after.layout!!.items.filterIsInstance<PageRow.Files>().size)
    }

    @Test fun cacheBoundaries() {
        val gb=1024L*1024*1024
        val mb=1024L*1024
        assertEquals(listOf(100L,200L,200L,300L,300L,500L),listOf(5*gb-1,5*gb,20*gb-1,20*gb,50*gb-1,50*gb).map{cacheLimit(it)/mb})
    }
    @Test fun filterOnlyAndRank(){
        val files=listOf(sample("other.pdf"),sample("测试 File.PDF"),sample("file.pdf"),sample("file.pdf 副本"))
        val query=Search("file.pdf",emptySet(),null,null,null,null)
        assertEquals(listOf(files[2],files[3],files[1]),query.apply(files))
        assertEquals(listOf(files[1]),query.copy(text="PDF 测试").apply(files))
        assertEquals(listOf(files[1]),query.copy(text="",types=setOf("PDF"),min=99,max=100).apply(files.take(2)).drop(1))
        assertTrue(query.copy(text="",min=101).apply(files).isEmpty())
    }
    @Test fun alwaysDirectoryFirstAndCollisionSafe(){
        val a=sample("a",dir=true)
        val z=sample("z",dir=true)
        assertEquals(listOf(z,a,sample("zz")),sortEntries(listOf(a,sample("zz"),z),"大小",false))
        assertEquals("报告 (2).pdf",numbered("报告.pdf",false,setOf("报告.pdf","报告 (1).pdf")))
        assertEquals("图.片 (1)",numbered("图.片",true,setOf("图.片")))
    }
}
