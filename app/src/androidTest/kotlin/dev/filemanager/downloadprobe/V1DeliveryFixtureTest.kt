package dev.filemanager.downloadprobe

import android.net.Uri
import android.os.Environment
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/** Dedicated test data only. This is byte-delivery evidence, never a QQ source download. */
@RunWith(AndroidJUnit4::class)
class V1DeliveryFixtureTest : IsolatedDeviceTest() {
    @Test fun prepareDedicatedBrowserFixtures() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val app = instrument.targetContext.applicationContext as FmApplication
        check(app.packageName == "dev.filemanager.downloadprobe.qa")
        val run = InstrumentationRegistry.getArguments().getString("sampleId")
            ?: java.util.UUID.randomUUID().toString().take(8)
        require(run.matches(Regex("[a-f0-9]{8}")))
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val root = File(downloads, "FileManagerQA-$run")
        check(root.mkdir()) { "Refuse to overwrite existing browser fixtures" }
        // Repeated checks must not exhaust the 20 slots or hide the second PDF below
        // earlier runs. Retire only references to this generator's exact sample paths.
        app.catalog.queue().forEach { entry ->
            val sample = Regex("[ab]-([a-f0-9]{8})[.]pdf").matchEntire(entry.name) ?: return@forEach
            val previous = File(downloads, "FileManagerQA-${sample.groupValues[1]}/${entry.name}")
            if (entry.id == Uri.fromFile(previous).toString()) app.catalog.removeQueue(entry.id)
        }
        val fixture = instrument.context.assets.open("qq-dl-20261209-02.pdf").use { it.readBytes() }
        val files = listOf("a-$run.pdf", "b-$run.pdf").map { File(root, it).apply { writeBytes(fixture) } }
        files.forEach { file ->
            val id = Uri.fromFile(file).toString()
            assertNotNull(app.repo.stat(id))
            // Discovery must work without a monitor record.
            assertTrue(app.catalog.discover().any { it.id == id })
            app.catalog.enqueue(listOf(id))
            app.contentResolver.openInputStream(DeliveryDocumentsProvider.uriFor(id))!!.use { read ->
                assertArrayEquals(fixture, read.readBytes())
            }
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(fixture).joinToString("") { "%02x".format(it) }
        android.util.Log.i("V1DeliveryQA", "seeded=${files.joinToString { it.name }} size=${fixture.size} sha256=$hash")
    }
}
