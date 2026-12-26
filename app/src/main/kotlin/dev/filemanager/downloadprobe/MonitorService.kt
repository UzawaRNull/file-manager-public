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
import android.provider.MediaStore
import android.util.Log
import android.system.Os
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.atomic.AtomicLong

/** DL-01/07. One conflated observer and one serialized writer, regardless of the number of files. */
class MonitorService : Service() {
    private val app get() = application as FmApplication
    private val settings get() = getSharedPreferences("settings", MODE_PRIVATE)
    private val manager get() = getSystemService(NotificationManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val media by lazy { MonitorMedia(app) }
    private var worker: Job? = null
    private var registered = false
    private var epoch = -1L
    private var foreground = false
    private val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            val volume = uri?.pathSegments?.firstOrNull()
            // Providers may publish the same change on the synthetic external volume.
            if (volume == null || volume == MediaStore.VOLUME_EXTERNAL || volume == MediaStore.VOLUME_EXTERNAL_PRIMARY)
                wake.trySend(Unit)
        }
        override fun onChange(selfChange: Boolean) = onChange(selfChange, null)
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!enabled(this)) {
            shutdown()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val light = settings.getBoolean("light", false)
        if (light) {
            if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            val status = statusNotification(if (app.monitorAccess() == "primary") "实时监测已开启" else "仅识别系统允许访问的下载")
            if (Build.VERSION.SDK_INT >= 34) startForeground(MONITOR_ID, status, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(MONITOR_ID, status)
        }
        foreground = !light
        if (epoch != lifecycle.get() || worker?.isActive != true) {
            val previous = worker
            previous?.cancel()
            epoch = lifecycle.get()
            val session = epoch
            if (!registered) {
                contentResolver.registerContentObserver(Uri.parse("content://media"), true, observer)
                registered = true
            }
            worker = scope.launch {
                previous?.join()
                collect(session)
            }
        } else wake.trySend(Unit)
        return if (light) START_NOT_STICKY else START_STICKY
    }

    private data class Candidate(val row: DownloadRow, val firstSeen: Long, val detectedAt: Long,
        val signature: String? = null, val changedAt: Long = firstSeen, val due: Long = firstSeen)

    private suspend fun collect(session: Long) {
        val events = DownloadEvents()
        val waiting = mutableMapOf<Long, Candidate>()
        var failures = 0
        while (currentCoroutineContext().isActive && session == lifecycle.get()) {
            try {
                events.read(media::stamp, media::changes)
                val boundary = checkNotNull(events.checkpoint)
                if (boundary.access.isEmpty()) {
                    withContext(Dispatchers.Main) { if (session == lifecycle.get() && !enabled(app)) stopSelf() }
                    return
                }
                val rows = events.candidates
                waiting.keys.retainAll(rows.mapTo(hashSetOf()) { it.id })
                for (row in rows) {
                    currentCoroutineContext().ensureActive()
                    if (session != lifecycle.get()) return
                    val now = SystemClock.elapsedRealtime()
                    val previous = waiting[row.id]
                    val candidate = previous?.takeIf { it.row == row }
                        ?: Candidate(row, now, System.currentTimeMillis())
                    if (candidate.due > now) continue
                    val next = if (row.supported(packageName))
                        verify(candidate, boundary, session, now) else null
                    if (next != null) waiting[row.id] = next
                    else {
                        events.finish(row.id)
                        waiting.remove(row.id)
                    }
                }
                if (BuildConfig.DEBUG && readyGeneration < 0 && session == lifecycle.get())
                    readyGeneration = boundary.generation
                if (session == lifecycle.get()) errorMessage.value = null
                failures = 0
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (session != lifecycle.get()) return
                errorMessage.value = "下载监测暂不可用，稍后将重试"
                if (BuildConfig.DEBUG) Log.w(TAG, "delta_failed: ${error.javaClass.simpleName}")
                // Retry transient provider failures without moving the checkpoint or polling when idle.
                failures++
                if (failures <= 5) {
                    delay(1000L shl failures)
                    continue
                }
                wake.receive()
                failures = 0
                continue
            }
            val due = waiting.values.minOfOrNull { it.due }
            if (due == null) wake.receive()
            else withTimeoutOrNull((due - SystemClock.elapsedRealtime()).coerceAtLeast(1)) { wake.receive() }
            delay(180)
            wake.tryReceive()
        }
    }

    private suspend fun verify(candidate: Candidate, boundary: MediaStamp, session: Long, now: Long): Candidate? {
        val row = candidate.row
        fun retry(): Candidate? = if (now - candidate.firstSeen >= 60_000) null else candidate.copy(due = now + 2500)
        val file = media.file(row, boundary.access) ?: return retry()
        if (muted(file) || OwnWrites.contains(file)) return null
        val signature = runCatching { app.catalog.observedVersion(file) }.getOrNull() ?: return retry()
        if (candidate.signature != signature)
            return candidate.copy(signature = signature, changedAt = now, due = now + DownloadReadiness.STABLE_MS)
        if (!DownloadReadiness.isStable(candidate.changedAt, now) || !readable(file)) return retry()
        if (app.repo.stat(file.parentId!!)?.isDirectory != true) return retry()
        val current = media.current(row.id) ?: return null
        if (current != row) {
            if (current.modified > boundary.generation) wake.trySend(Unit)
            return retry()
        }
        if (!media.stamp().continues(boundary) || OwnWrites.contains(file) || muted(file)) return null
        currentCoroutineContext().ensureActive()
        if (session != lifecycle.get() || !enabled(app)) return null
        val savedCopy = row.evidence == TransferEvidence.SAVED_COPY
        val time = System.currentTimeMillis()
        val token = try {
            app.catalog.recordDownload(file.id, time, if (savedCopy) "保存副本" else "", signature)
                ?: return null
        } catch (_: java.io.IOException) { return retry() }
        if (BuildConfig.DEBUG) Log.i(TAG, "detected firstSeen=${candidate.detectedAt} readableAt=$time")
        // Serialize the final switch check with stop() on the main thread. No storage reads of
        // file contents or directory walks occur here. A denied notification grant is independent.
        withContext(Dispatchers.Main) {
            if (session == lifecycle.get() && enabled(app) && app.monitorAccess() == boundary.access && !muted(file)) {
                try { DownloadAlerts(app).post(file, token, time, savedCopy) }
                catch (_: SecurityException) { /* System notification permission changed during delivery. */ }
            }
        }
        return null
    }

    private fun muted(file: FileEntry) =
        Discovery.kind(file) in settings.getStringSet("muted_types", emptySet()).orEmpty()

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

    private fun statusNotification(message: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .setData(Uri.parse("fm-locate://monitor/settings"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, MONITOR_CHANNEL).setSmallIcon(R.drawable.ic_app)
            .setContentTitle(getString(R.string.monitor_status_title, getString(R.string.app_name))).setContentText(message)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).build()
    }
    private fun shutdown() {
        if (registered) {
            contentResolver.unregisterContentObserver(observer)
            registered = false
        }
        worker?.cancel()
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
        readyGeneration = -1
    }

    override fun onDestroy() { shutdown(); scope.cancel(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "DownloadMonitor"
        internal const val MONITOR_CHANNEL = "download_monitor"
        private const val MONITOR_ID = 1001
        private val lifecycle = AtomicLong()
        internal val errorMessage = MutableStateFlow<String?>(null)
        @Volatile internal var readyGeneration = -1L
            private set

        internal fun ensureChannels(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            for ((id, label) in listOf(MONITOR_CHANNEL to "下载监测状态", DownloadAlerts.CHANNEL to "下载完成")) {
                manager.createNotificationChannel(NotificationChannel(id, label, NotificationManager.IMPORTANCE_LOW).apply {
                    setSound(null, null)
                    enableVibration(false)
                })
            }
        }

        private fun enabled(context: Context): Boolean {
            if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return false
            val prefs = context.getSharedPreferences("settings", MODE_PRIVATE)
            return prefs.getBoolean("setup_done", false) && prefs.getBoolean("monitoring", true) &&
                (context.applicationContext as FmApplication).monitorAccess().isNotEmpty()
        }

        /** Starting from boot or a permission callback must never turn the user's choice back on. */
        fun start(context: Context) {
            if (!enabled(context)) {
                suspendMonitoring(context)
                return
            }
            val service = Intent(context, MonitorService::class.java)
            try {
                if (context.getSharedPreferences("settings", MODE_PRIVATE).getBoolean("light", false))
                    context.startService(service)
                else context.startForegroundService(service)
                errorMessage.value = null
            } catch (_: RuntimeException) {
                errorMessage.value = "系统暂不允许后台启动，请重新打开应用"
            }
        }

        private fun suspendMonitoring(context: Context) {
            lifecycle.incrementAndGet()
            readyGeneration = -1
            errorMessage.value = null
            context.stopService(Intent(context, MonitorService::class.java))
        }

        fun stop(context: Context) {
            context.getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("monitoring", false).apply()
            suspendMonitoring(context)
        }
    }
}

/** Pure candidate checks, deliberately independent of fixture names/content or wall-clock timestamps. */
internal object DownloadReadiness {
    const val STABLE_MS = 10_000L
    fun isTemporary(name: String): Boolean = name.startsWith(".") || listOf(".tmp", ".part", ".partial", ".crdownload", ".download", ".temp").any { name.endsWith(it, true) }
    fun isStable(changedAt: Long, now: Long): Boolean = now >= changedAt && now - changedAt >= STABLE_MS
}
