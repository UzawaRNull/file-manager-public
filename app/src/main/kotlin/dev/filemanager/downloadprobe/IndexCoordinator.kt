package dev.filemanager.downloadprobe

import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Process-owned worker. UI cancellation never cancels another subscriber's indexing job. */
internal class FileIndex(private val app: FmApplication) {
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val events = Channel<Unit>(Channel.CONFLATED)
    private val pending = linkedSetOf<String>()
    private val moves = mutableMapOf<String, String>()
    private val snapshots = MutableStateFlow(IndexSnapshot())
    val state: StateFlow<IndexSnapshot> = snapshots.asStateFlow()
    // An unchanged snapshot can be conflated across a short verification. Track the
    // user request independently so its spinner always settles, even with zero changes.
    private val verifying = MutableStateFlow(false)
    val refreshing = verifying.asStateFlow()
    private val writer = Any()
    private val db = IndexDatabase(app)
    private val observers = IndexObservers(app) { id -> if (id == null) events.trySend(Unit) else changed(id) }
    private val scanner = IndexScanner(app, db)
    @Volatile private var epoch = 0L
    @Volatile private var active = false
    private var manual = false
    private var resume = false
    private var overflow = false
    private var fullRequested = false
    val fullScans get() = scanner.fullScans
    val lastDelta get() = scanner.lastDelta
    val lastQueryMs get() = scanner.lastQueryMs
    val databaseBytes get() = db.bytes

    init {
        worker.launch {
            for (event in events) {
                if (state.value.ready && !synchronized(this@FileIndex) { resume || manual }) delay(180)
                events.tryReceive()
                synchronized(writer) { synchronize(false) }
            }
        }
    }

    // Read only grant identifiers here. Never stat or enumerate files on a lifecycle callback.
    private fun permissions(): String {
        if (Environment.getExternalStorageState() !in setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY))
            return "unavailable"
        if (Environment.isExternalStorageManager()) return "primary"
        val trees = app.contentResolver.persistedUriPermissions.filter {
            it.isReadPermission && DocumentsContract.isTreeUri(it.uri) && app.repo.internal(it.uri.toString())
        }.map { it.uri.toString() + "=" + it.isWritePermission }.sorted()
        return when {
            trees.isEmpty() -> "none"
            else -> trees.joinToString("\n")
        }
    }

    @Synchronized private fun checkScope(): Long {
        val current = runCatching { permissions() }.getOrDefault("unavailable")
        if (state.value.scope != current) {
            epoch++
            snapshots.value = IndexSnapshot(current, loading = true)
            pending.clear()
            moves.clear()
        }
        return epoch
    }

    @Synchronized fun foreground() {
        checkScope()
        active = true
        resume = true
        events.trySend(Unit)
    }

    fun background() {
        active = false
        worker.launch { synchronized(writer) { if (!active) observers.clear() } }
    }

    @Synchronized fun refresh() {
        if (verifying.value || fullRequested || state.value.loading) return
        manual = true
        verifying.value = true
        events.trySend(Unit)
    }

    @Synchronized fun changed(vararg ids: String) {
        for (id in ids) {
            if (pending.size >= 4096) overflow = true else pending.add(id)
        }
        events.trySend(Unit)
    }

    @Synchronized fun moved(old: String, new: String) {
        if (moves.size < 4096) moves[new] = moves.remove(old) ?: old
        changed(old, new)
    }

    /** Binder callers require a concrete cursor. Serialize with the same worker and flush
     * any pending observations before issuing versioned tokens. Never call on the UI thread. */
    fun read(): List<FileEntry> = synchronized(writer) {
        synchronize(true)
        checkScope()
        state.value.files
    }

    fun contains(id: String): Boolean = synchronized(writer) {
        checkScope()
        if (!state.value.ready) synchronize(true)
        scanner.contains(state.value.scope, id)
    }

    private fun synchronize(picker: Boolean) {
        val generation: Long
        val grant: String
        val request: IndexRequest
        synchronized(this) {
            generation = checkScope()
            grant = state.value.scope
            // On a healthy local index, reconcile MediaStore and changed directories first.
            // SAF has no reliable directory clock, and failed scans need an explicit retry.
            val force = overflow || manual && (grant != "primary" || state.value.error != null)
            request = IndexRequest(grant, pending.toSet(), moves.toMap(), force,
                resume || picker || manual, generation, manual)
            pending.clear()
            moves.clear()
            manual = false
            resume = false
            overflow = false
            fullRequested = request.force
        }
        val start = SystemClock.elapsedRealtime()
        try {
            fun valid() = epoch == generation && !Thread.currentThread().isInterrupted
            fun publish(value: IndexSnapshot) {
                synchronized(this) {
                    if (valid() && checkScope() == generation) snapshots.value = value
                }
            }
            check(grant != "unavailable")
            val before = state.value.files
            scanner.sync(request, state.value, ::valid, ::checkScope, ::publish)
            if (valid() && active && grant != "none") observers.update(scanner.directories())
            else observers.clear()
            if (valid() && before !== state.value.files && before != state.value.files) {
                val uri = DocumentsContract.buildChildDocumentsUri(DeliveryDocumentsProvider.AUTHORITY, "recent")
                app.contentResolver.notifyChange(uri, null)
            }
            if (BuildConfig.DEBUG) Log.i("FmIndex", "full=$fullScans delta=$lastDelta queryMs=$lastQueryMs " +
                "elapsed=" + (SystemClock.elapsedRealtime() - start) + " rows=" + state.value.files.size)
        } catch (e: Exception) {
            scanner.invalidate()
            if (epoch == generation) {
                Log.w("FmIndex", "sync failed: " + e.javaClass.simpleName)
                synchronized(this) {
                    if (epoch == generation) snapshots.value = state.value.copy(
                        loading = false, error = if (e is android.database.sqlite.SQLiteFullException)
                            "空间不足，无法更新文件索引" else "文件索引暂时不可用，请下拉重试")
                }
            }
        } finally {
            synchronized(this) {
                fullRequested = false
                if (!manual) verifying.value = false
                if (epoch != generation) events.trySend(Unit)
            }
        }
    }
}
