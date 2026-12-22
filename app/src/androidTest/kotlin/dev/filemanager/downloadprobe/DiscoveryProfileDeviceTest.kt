package dev.filemanager.downloadprobe

import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.filemanager.downloadprobe.ui.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Measures controller readiness separately from frame timing. Same driver on both builds. */
class DiscoveryProfileDeviceTest : IsolatedDeviceTest() {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext.applicationContext as FmApplication
    private val args get() = InstrumentationRegistry.getArguments()
    private fun now() = SystemClock.elapsedRealtime()
    private fun report(line: String) {
        Log.i("FmProfile", line)
        inst.sendStatus(2, android.os.Bundle().apply { putString("measurement", line) })
    }

    @Test fun switchAndRead() {
        val count = args.getString("size")?.toInt() ?: 100
        require(count in listOf(100, 1000, 10000, 20000))
        val download = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val session = args.getString("fixture")?.let(UUID::fromString) ?: UUID.randomUUID()
        val root = File(download, "FmProfile-$session")
        val marker = File(root, ".profile")
        val resume = args.getString("phase") == "restart"
        val keep = args.getString("phase") == "build"
        if (resume) {
            check(marker.readText() == "$session:$count")
        } else {
            check(root.mkdir())
            marker.writeText("$session:$count")
        }
        val prefs = app.getSharedPreferences("settings", 0)
        val previous = prefs.all
        try {
            val types = listOf("txt","jpg","mp4","pdf","mp3","apk","zip")
            if (!resume) repeat(count) { i ->
                val dir = if (i % 2 == 0) root else File(root, "a/b/c/d/e/" + (i / 100))
                dir.mkdirs()
                File(dir, "test${if(dir == root) i else i % 100}.${types[i % types.size]}").writeText("controlled $i")
            }
            prefs.edit().putBoolean("setup_done", true).putBoolean("monitoring", false).putInt("startup", 2).commit()
            val start = now()
            ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
                lateinit var ui: UiController
                scenario.onActivity { ui = ViewModelProvider(it)[FmUiViewModel::class.java].ui }
                fun await(test: () -> Boolean) {
                    val deadline = now() + 180000
                    while (true) {
                        var ok = false
                        inst.runOnMainSync { ok = test() }
                        if (ok) return
                        check(now() < deadline) { "screen=${ui.screen} size=${ui.files.size} error=${ui.error}" }
                        SystemClock.sleep(5)
                    }
                }
                await { ui.workspaceHome && !ui.loading }
                report("n=$count workspace=${now()-start}")
                fun sample(label: String, min: Int, action: () -> Unit) {
                    val t = now()
                    inst.runOnMainSync(action)
                    await { ui.files.size >= min }
                    val first = now() - t
                    await { !ui.loading && ui.files.size >= min }
                    report("n=$count $label first=$first complete=${now()-t} rows=${ui.files.size} cpu=${android.os.Process.getElapsedCpuTime()} heap=${Runtime.getRuntime().run { totalMemory()-freeMemory() }}")
                }
                fun recent() = ui.go(Screen.HOME, null)
                sample("recent", 1, ::recent)
                await { ui.files.count { root.name in it.id } == count && !ui.loading && !app.index.state.value.loading }
                report("n=$count completeFromLaunch=${now()-start} scans=${app.index.fullScans} " +
                    "dbQuery=${app.index.lastQueryMs} bytes=${app.index.databaseBytes}")
                if (resume) {
                    check(app.index.fullScans == 0)
                    return@use
                }
                val scans = app.index.fullScans
                repeat(3) {
                    sample("workspace", 0) { ui.workspace() }
                    sample("warm", count, ::recent)
                }
                repeat(3) {
                    sample("documents", 1) { ui.addTab(FileEntry("category:文档","文档",null,"",0,0,false,false)) }
                    sample("switch", count, ::recent)
                }
                // Record actual state transitions, not repeated clicks on an already active tab.
                val times = mutableListOf<Long>()
                repeat(20) {
                    inst.runOnMainSync { ui.close(ui.tabs.indexOfFirst { it.key == ui.active }) }
                    val t = now()
                    inst.runOnMainSync {
                        ui.openRecent()
                        check(ui.screen == Screen.HOME && ui.files.size >= count)
                    }
                    times.add(now() - t)
                }
                val light = checkNotNull(app.repo.stat(Uri.fromFile(File(root, "a/b")).toString()))
                repeat(50) { i ->
                    inst.runOnMainSync {
                        when (i % 3) {
                            0 -> ui.workspace()
                            1 -> ui.addTab(light)
                            else -> ui.openRecent()
                        }
                    }
                    await { !ui.loading }
                }
                repeat(2) {
                    for (kind in Discovery.categories) inst.runOnMainSync {
                        ui.addTab(FileEntry("category:$kind", kind, null, "", 0, 0, false, false))
                        check(ui.screen == Screen.CATEGORY && ui.files.isNotEmpty())
                        check(ui.files.all { Discovery.kind(it) == kind })
                        check(ui.files.size == ui.counts[kind])
                    }
                }
                inst.runOnMainSync { ui.openRecent() }
                val probe = File(root, "delta.txt")
                val create = now()
                probe.writeText("created")
                val uri = Uri.fromFile(probe).toString()
                await { ui.page.byId.containsKey(uri) }
                val remove = now()
                check(probe.delete())
                await { !ui.page.byId.containsKey(uri) }
                val deleteLatency = now() - remove
                // Read process statistics after the measured interactions. VmHWM includes fixture setup.
                val peak = File("/proc/self/status").useLines { lines ->
                    lines.firstOrNull { it.startsWith("VmHWM:") }?.filter(Char::isDigit)
                }
                report("n=$count reopen20=$times fullBefore=$scans fullAfter=${app.index.fullScans} " +
                    "add=${remove-create} delete=$deleteLatency delta=${app.index.lastDelta} " +
                    "query=${app.index.lastQueryMs} bytes=${app.index.databaseBytes} " +
                    "pid=${android.os.Process.myPid()} pssKiB=${android.os.Debug.getPss()} peakRssKiB=$peak")
                check(app.index.fullScans == scans)
            }
        } finally {
            if (!keep) check(root.deleteRecursively())
            val edit = prefs.edit()
            for (key in listOf("setup_done","monitoring","startup","tabs","lastRecent","lastWorkspace","activeIndex","last","row","offset")) {
                when (val old = previous[key]) {
                    null -> edit.remove(key)
                    is String -> edit.putString(key, old)
                    is Boolean -> edit.putBoolean(key, old)
                    is Int -> edit.putInt(key, old)
                }
            }
            edit.commit()
        }
    }
}
