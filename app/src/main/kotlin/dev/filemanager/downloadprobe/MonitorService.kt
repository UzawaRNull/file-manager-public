package dev.filemanager.downloadprobe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import android.provider.DocumentsContract
import android.util.Log
import android.system.Os
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** DL-01/02: watches only explicitly selected accessible directories, never source-app private data. */
class MonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val app get() = application as FmApplication
    private val settings get() = getSharedPreferences("settings", MODE_PRIVATE)
    private val state get() = getSharedPreferences("monitor_state", MODE_PRIVATE)
    private val manager get() = getSystemService(NotificationManager::class.java)
    private val observers = HashMap<String, java.io.Closeable>()
    private val contentObservers = HashMap<String, ContentObserver>()
    private val mutations = ConcurrentHashMap<String, Long>()
    private val candidates = HashMap<String, Candidate>()
    private var running = false
    private var firstScan = true
    private data class Candidate(val signature: String, val changedAt: Long, val detectedAt: Long)

    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(NotificationChannel(MONITOR_CHANNEL, "下载监测状态", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(DownloadAlerts.CHANNEL, "下载完成", NotificationManager.IMPORTANCE_LOW).apply { setSound(null, null); enableVibration(false) })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { settings.edit().putBoolean("monitoring", false).apply(); stopSelf(); return START_NOT_STICKY }
        if (!settings.getBoolean("monitoring", false) || !getSystemService(UserManager::class.java).isUserUnlocked) {
            stopSelf(); return START_NOT_STICKY
        }
        val status = statusNotification("正在检查所选目录")
        if (settings.getBoolean("light",false)) stopForeground(STOP_FOREGROUND_REMOVE)
        else if (Build.VERSION.SDK_INT >= 34) startForeground(MONITOR_ID, status, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(MONITOR_ID, status)
        wake.trySend(Unit)
        if (!running) {
            running = true
            // FileObserver is the primary trigger. Idle reconciliation covers missed provider events.
            scope.launch { while (isActive) { wake.trySend(Unit); delay(120_000) } }
            scope.launch {
                for (ignored in wake) {
                    delay(300)
                    runCatching {
                        scan()
                        if (candidates.isNotEmpty()) scope.launch { delay(2500); wake.trySend(Unit) }
                    }.onFailure {
                        Log.w(TAG, "scan_failed: ${it.javaClass.simpleName}")
                        settings.edit().putString("monitor_error", "监测暂不可用：${it.message ?: "无法访问所选目录"}").apply()
                        if (!settings.getBoolean("light",false)) manager.notify(MONITOR_ID, statusNotification("监测暂不可用，请检查目录权限"))
                    }
                }
            }
        }
        return if(settings.getBoolean("light",false)) START_NOT_STICKY else START_STICKY
    }

    private fun scan() {
        val selected = settings.getStringSet("monitor_ids", emptySet())!!.toSet()
        val excluded = settings.getStringSet("excluded", emptySet()).orEmpty()
        val shallow = settings.getStringSet("shallow", emptySet()).orEmpty()
        val disabled = settings.getStringSet("muted_types", emptySet()).orEmpty()
        val copyRoots = settings.getStringSet("monitor_copy_ids", emptySet())!!.intersect(selected)
        val known = runCatching { JSONObject(state.getString("known", "{}")!!) }.getOrElse { JSONObject() }
        val initialized = state.getStringSet("initialized", emptySet())!!.toMutableSet()
        val directories = HashSet<String>()
        val currentIds = HashSet<String>()
        val errors = mutableListOf<String>()
        var changed = false
        selected.forEach { root ->
            if (app.repo.isWorkspace(root) || app.repo.stat(root)?.isDirectory != true) return@forEach
            // An explicitly nested root must not bypass an excluded ancestor.
            if (excluded.isNotEmpty()) {
                val ancestors = hashSetOf<String>()
                var current: String? = root
                while (current != null && ancestors.add(current)) {
                    if (current in excluded) return@forEach
                    current = app.repo.stat(current)?.parentId
                }
            }
            val files = mutableListOf<FileEntry>()
            val seen = HashSet<String>()
            val pending = java.util.ArrayDeque<String>().apply { add(root) }
            var complete = true
            while (pending.isNotEmpty()) {
                if (!scope.isActive) return
                val directory = pending.removeFirst()
                if (!seen.add(directory) || directory in excluded || directory in directories) continue
                directories.add(directory)
                try {
                    app.repo.list(directory).forEach {
                        if (!Discovery.excluded(it.name)) {
                            if (!it.isDirectory) files.add(it)
                            else if (root !in shallow && !it.name.equals("DCIM",true) &&
                                !it.name.lowercase().startsWith("screen")) pending.add(it.id)
                        }
                    }
                } catch (error: Exception) { complete = false; errors.add(error.message ?: "目录不可访问") }
            }
            files.forEach fileLoop@ { file ->
                if (!currentIds.add(file.id)) return@fileLoop
                val fingerprint = runCatching { app.catalog.observedVersion(file) }.getOrNull() ?: return@fileLoop
                if (firstScan || root !in initialized || Discovery.kind(file) in disabled || Discovery.capture(file) || OwnWrites.contains(file)) { known.put(file.id, fingerprint); changed = true; return@fileLoop }
                if (DownloadReadiness.isTemporary(file.name)) return@fileLoop
                if (known.optString(file.id) == fingerprint) { candidates.remove(file.id); return@fileLoop }
                val now = SystemClock.elapsedRealtime()
                val previous = candidates[file.id]
                val eventTime = mutations[file.id] ?: 0L
                if (previous == null || previous.signature != fingerprint || eventTime > previous.changedAt) {
                    candidates[file.id] = Candidate(fingerprint, maxOf(now, eventTime), previous?.detectedAt ?: System.currentTimeMillis())
                    return@fileLoop
                }
                // Stability is a candidate heuristic, not proof the source application finished downloading.
                // Source-specific CLOSE_WRITE/rename/multi-stage behavior still requires device acceptance.
                if (!DownloadReadiness.isStable(previous.changedAt, now)) return@fileLoop
                if (!readable(file)) {
                    if (now - previous.changedAt > 60_000) {
                        known.put(file.id, fingerprint)
                        changed = true
                        candidates.remove(file.id)
                    }
                    return@fileLoop
                }
                val time = System.currentTimeMillis()
                val savedCopy = copyRoots.any { runCatching { app.repo.isDescendant(file.id, it) }.getOrDefault(false) }
                app.catalog.recordDownload(file.id, time, if (savedCopy) "保存副本" else "")
                known.put(file.id, fingerprint)
                check(state.edit().putString("known", known.toString()).commit()) { "无法保存监测状态" }
                changed = true
                candidates.remove(file.id)
                if (BuildConfig.DEBUG) Log.i(TAG, "detected id=${app.catalog.documentId(file.id)} firstSeen=${previous.detectedAt} readableAt=$time")
                notifyFile(file, time, savedCopy)
            }
            // A failed first scan must not seed an empty baseline and later announce all old files.
            if (complete && initialized.add(root)) changed = true
        }
        firstScan = false
        if (changed) check(state.edit().putString("known", known.toString()).putStringSet("initialized", initialized).commit()) { "无法保存监测基线" }
        candidates.keys.retainAll(currentIds)
        mutations.keys.retainAll(currentIds)
        updateObservers(directories)
        val message = when {
            directories.isEmpty() -> "待授权"
            errors.isNotEmpty() -> "部分目录不可访问，请检查权限"
            else -> "正在监测 ${selected.size} 个文件夹"
        }
        settings.edit().putString("monitor_error", if (directories.isEmpty()) "待授权" else if (errors.isEmpty()) "" else errors.distinct().joinToString("；")).apply()
        if (!settings.getBoolean("light",false)) manager.notify(MONITOR_ID, statusNotification(message))
    }

    private fun readable(file: FileEntry): Boolean = runCatching {
        if (file.size <= 0) return@runCatching false
        if (file.mime == "application/pdf" || file.name.endsWith(".pdf", true)) {
            val descriptor = app.repo.openDescriptor(file.id, "r")
            try {
                val length = Os.fstat(descriptor.fileDescriptor).st_size
                if (length < 8) return@runCatching false
                val header = ByteArray(minOf(length, 1024).toInt())
                val headerRead = Os.pread(descriptor.fileDescriptor, header, 0, header.size, 0)
                val tail = ByteArray(minOf(length, 2048).toInt())
                val tailRead = Os.pread(descriptor.fileDescriptor, tail, 0, tail.size, length - tail.size)
                // PDFium may repair and open a truncated PDF. Requiring its final EOF marker
                // prevents that recovery feature from treating an ordinary partial write as ready.
                if (headerRead <= 0 || tailRead <= 0 || !String(header, 0, headerRead, Charsets.ISO_8859_1).contains("%PDF-") ||
                    !String(tail, 0, tailRead, Charsets.ISO_8859_1).trimEnd().endsWith("%%EOF")) return@runCatching false
                PdfRenderer(descriptor).use { renderer -> renderer.pageCount > 0 && renderer.openPage(0).use { it.width > 0 && it.height > 0 } }
            }
            finally { runCatching { descriptor.close() } }
        } else app.repo.openRead(file.id).use { it.read() >= 0 }
    }.getOrDefault(false)

    private fun updateObservers(directories: Set<String>) {
        (observers.keys - directories).forEach { observers.remove(it)?.close() }
        (contentObservers.keys - directories).forEach { contentObservers.remove(it)?.let(contentResolver::unregisterContentObserver) }
        directories.forEach { id ->
            val uri = Uri.parse(id)
            if (uri.scheme == "file" && id !in observers) {
                val directory = File(uri.path ?: return@forEach)
                observers[id] = app.watches.watch(directory) { _, path ->
                    if (path != null) mutations[Uri.fromFile(File(directory, path)).toString()] = SystemClock.elapsedRealtime()
                    wake.trySend(Unit)
                }
            } else if (uri.scheme == "content" && id !in contentObservers) {
                runCatching {
                    val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getDocumentId(uri))
                    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) { override fun onChange(selfChange: Boolean) { wake.trySend(Unit) } }
                    contentResolver.registerContentObserver(children, true, observer)
                    contentObservers[id] = observer
                }
            }
        }
    }

    private fun notifyFile(file: FileEntry, detectedAt: Long, savedCopy: Boolean) {
        try { DownloadAlerts(this).post(file, app.catalog.documentId(file.id), detectedAt, savedCopy) }
        catch (_: SecurityException) { settings.edit().putString("monitor_error", "通知权限未开启").apply() }
    }

    private fun statusNotification(message: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .setData(Uri.parse("fm-locate://monitor/settings")), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, MONITOR_CHANNEL).setSmallIcon(R.drawable.ic_app)
            .setContentTitle(getString(R.string.monitor_status_title, getString(R.string.app_name))).setContentText(message)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).build()
    }
    override fun onDestroy() { observers.values.forEach { it.close() }; contentObservers.values.forEach(contentResolver::unregisterContentObserver); scope.cancel(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
    companion object {
        private const val TAG = "DownloadMonitor"
        internal const val MONITOR_CHANNEL = "download_monitor"
        private const val MONITOR_ID = 1001
        private const val ACTION_STOP = "dev.filemanager.downloadprobe.STOP_MONITOR"
        fun start(context: Context) {
            context.getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("monitoring", true).apply()
            try {
                val service=Intent(context, MonitorService::class.java)
                // Lightweight monitoring is a regular service. Android may suspend or stop it in background.
                if(context.getSharedPreferences("settings", MODE_PRIVATE).getBoolean("light",false)) context.startService(service)
                else context.startForegroundService(service)
            }
            catch (error: RuntimeException) {
                context.getSharedPreferences("settings", MODE_PRIVATE).edit().putString("monitor_error", "系统暂不允许后台启动，请打开应用重新启用").apply()
                throw error
            }
        }
        fun stop(context: Context) { context.getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("monitoring", false).apply(); context.stopService(Intent(context, MonitorService::class.java)) }
    }
}

/** Pure candidate checks, deliberately independent of fixture names/content or wall-clock timestamps. */
internal object DownloadReadiness {
    fun fingerprint(size: Long, modified: Long) = "$size:$modified"
    fun isTemporary(name: String): Boolean = name.startsWith(".") || listOf(".tmp", ".part", ".partial", ".crdownload", ".download", ".temp").any { name.endsWith(it, true) }
    fun isStable(changedAt: Long, now: Long): Boolean = now >= changedAt && now - changedAt >= 10_000
}
