package dev.filemanager.downloadprobe

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.junit.After
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/** Dedicated fixtures and isolated references: no user queues or original files are cleared. */
@RunWith(AndroidJUnit4::class)
class DeliveryCatalogDeviceTest : IsolatedDeviceTest() {
    private val context: Context get() = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var directory: File
    private lateinit var catalog: DeliveryCatalog
    private lateinit var repo: FileRepository
    private lateinit var referenceContext: Context
    private lateinit var first: File
    private lateinit var second: File
    private val runId = UUID.randomUUID().toString()

    @Before fun setUp() {

        directory = File(context.filesDir, "trash/qa-delivery-$runId").apply { mkdirs() }
        first = File(directory, "a/same.txt").apply { parentFile!!.mkdirs(); writeText("first file payload") }
        second = File(directory, "b/same.txt").apply { parentFile!!.mkdirs(); writeText("second file payload") }
        val isolated = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int) = context.getSharedPreferences("qa-$runId-$name", mode)
        }
        referenceContext = isolated
        repo = FileRepository(context)
        catalog = DeliveryCatalog(isolated, repo)
    }
    @After fun tearDown() {
        catalog.releasePins()
        require(directory.canonicalPath.startsWith(File(context.filesDir, "trash").canonicalPath + File.separator))
        require(directory.name == "qa-delivery-$runId")
        directory.deleteRecursively()
        context.deleteSharedPreferences("qa-$runId-delivery_catalog")

    }
    private fun id(file: File) = Uri.fromFile(file).toString()

    @Test fun testDuplicateNamesHaveIndependentStableDocumentIdentitiesAndClearPreservesBytes() {
        catalog.enqueue(listOf(id(first), id(second), id(first)))
        assertEquals(2, catalog.queue().size)
        val tokenA = catalog.documentId(id(first))
        val tokenB = catalog.documentId(id(second))
        assertFalse(tokenA == tokenB)
        assertEquals(tokenA, catalog.documentId(id(first)))
        assertEquals(id(first), catalog.resolve(tokenA))
        assertEquals(id(second), catalog.resolve(tokenB))
        catalog.clearQueue()
        assertTrue(catalog.queue().isEmpty())
        assertEquals("first file payload", repo.openRead(catalog.resolve(tokenA)).bufferedReader().use { it.readText() })
        assertEquals("second file payload", repo.openRead(catalog.resolve(tokenB)).bufferedReader().use { it.readText() })
    }

    @Test fun removingOneStagedReferenceKeepsBothOriginalsAndTheOtherReference() {
        catalog.enqueue(listOf(id(first), id(second)))
        catalog.removeQueue(id(first))
        assertEquals(id(second), catalog.queue().single().id)
        assertEquals("first file payload", first.readText())
        assertEquals("second file payload", second.readText())
    }

    @Test fun testMoveUpdatesIdentityAndUnavailableReferencesRemainVisibleInApp() {
        catalog.enqueue(listOf(id(first), id(second)))
        catalog.recordDownload(id(first))
        val token = catalog.documentId(id(first))
        catalog.prepareMove(id(first))
        val renamed = repo.rename(id(first), "renamed.txt")
        catalog.moved(id(first), renamed.id)
        assertEquals(renamed.id, catalog.resolve(token))
        assertEquals("renamed.txt", catalog.queue().first { it.id == renamed.id }.name)
        assertEquals(renamed.id, catalog.recent().single().id)
        second.delete()
        assertFalse(catalog.queue().first { it.id == id(second) }.available)
    }

    @Test fun testReplacementCannotInheritEarlierGrantAndDuplicateAdditionRenewsExpiry() {
        catalog.enqueue(listOf(id(first)))
        val originalTime = catalog.queue().single().time
        val token = catalog.documentId(id(first))
        android.os.SystemClock.sleep(50)
        catalog.enqueue(listOf(id(first)))
        assertTrue(catalog.queue().single().time > originalTime)
        val heldOriginal = File(first.parentFile, "held-original.txt")
        assertTrue(first.renameTo(heldOriginal))
        first.writeText("replacement payload")
        assertFalse(catalog.queue().single().available)
        try { catalog.openDocument(token).close(); fail("Replacement must not inherit a grant") } catch (_: FileNotFoundException) { }
        val newToken = catalog.documentId(id(first))
        assertFalse(token == newToken)
        assertEquals("replacement payload", android.os.ParcelFileDescriptor.AutoCloseInputStream(catalog.openDocument(newToken)).bufferedReader().use { it.readText() })
    }
    @Test fun expiryRejectsNewOpensAndPreservesOpenDescriptor() {
        catalog.enqueue(listOf(id(first)))
        val token = catalog.documentIdFor("queue",id(first))
        val open = catalog.openDocument(token)
        catalog.setDuration(100)
        android.os.SystemClock.sleep(150)
        assertTrue(catalog.queue().isEmpty())
        assertEquals("first file payload", android.os.ParcelFileDescriptor.AutoCloseInputStream(open).bufferedReader().use { it.readText() })
        try { catalog.openDocument(token).close(); fail("expired token") } catch (_: FileNotFoundException) { }
        assertTrue(first.exists())
    }
    @Test fun capacityNeedsConsentAndReaddingPromotes() {
        val ids = (1..20).map { id(File(directory,"$it.txt").apply { writeText("sample") }) }
        catalog.enqueue(ids)
        catalog.enqueue(listOf(ids.last()))
        assertEquals(ids.last(),catalog.queue().first().id)
        try { catalog.enqueue(listOf(id(first))); fail("silent eviction") } catch (e: DeliveryCatalog.Capacity) { assertEquals(1,e.count) }
        assertEquals(20,catalog.queue().size)
        catalog.enqueue(listOf(id(first)),1)
        assertEquals(id(first),catalog.queue().first().id)
        assertEquals(20,catalog.queue().size)
    }
    @Test fun editVisibleToNewReadersButOldGrantStaysVersionBound(){
        catalog.enqueue(listOf(id(first)))
        val original=catalog.documentIdFor("queue",id(first))
        val before=catalog.deadline
        first.writeText("edited in place")
        assertTrue(catalog.queue().single().available)
        assertEquals(before,catalog.deadline)
        try{catalog.openDocument(original).close();fail("Stale grant inherited edited bytes")}catch(_:FileNotFoundException){}
        val fresh=catalog.documentIdFor("queue",id(first))
        assertNotEquals(original,fresh)
        android.os.ParcelFileDescriptor.AutoCloseInputStream(catalog.openDocument(fresh)).use{
            assertEquals("edited in place",it.bufferedReader().readText())
        }
    }
    @Test fun testTrashIdentityChainSurvivesCatalogRecreation() {
        val originalId = id(first)
        catalog.enqueue(listOf(originalId))
        val token = catalog.documentId(originalId)
        catalog.prepareMove(originalId)
        val trashed = repo.rename(originalId, "trashed.txt")
        catalog.trashed(originalId, trashed.id)
        assertFalse(catalog.queue().single().available)
        val reopened = DeliveryCatalog(referenceContext, repo)
        reopened.prepareRestore(originalId, trashed.id)
        val restored = repo.rename(trashed.id, "same.txt")
        reopened.moved(originalId, restored.id)
        assertTrue(reopened.queue().single().available)
        assertEquals(restored.id, reopened.resolve(token))
    }
    @Test fun testNoAgeCutoffAndInvalidReadOrWriteRequests() {
        catalog.recordDownload(id(first), System.currentTimeMillis() - 8L*86400000 - 1_000)
        catalog.recordDownload(id(second))
        assertEquals(listOf(id(second),id(first)), catalog.recent().map { it.id })
        try { catalog.resolve("file-guessed-path"); fail("Unknown token must be rejected") } catch (_: FileNotFoundException) { }
        listOf("w", "rw", "rwt", "wa").forEach { mode ->
            try { DeliveryDocumentsProvider().openDocument("file-any", mode, null); fail("Write access must be rejected") } catch (_: FileNotFoundException) { }
        }
    }
}
