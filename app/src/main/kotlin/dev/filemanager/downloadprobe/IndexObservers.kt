package dev.filemanager.downloadprobe

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.FileObserver
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList

/** Android can reuse one inotify watch descriptor per path in a process. Independent
 * FileObservers for discovery and download monitoring would displace each other's callbacks. */
internal class IndexWatchRegistry {
    private val watches = mutableMapOf<File, SharedWatch>()

    private class SharedWatch(file: File) : FileObserver(file, CREATE or DELETE or MOVED_FROM or
        MOVED_TO or CLOSE_WRITE or MODIFY or ATTRIB or DELETE_SELF or MOVE_SELF) {
        val listeners = CopyOnWriteArrayList<(Int, String?) -> Unit>()
        override fun onEvent(event: Int, path: String?) { listeners.forEach { it(event, path) } }
    }

    @Synchronized fun watch(file: File, callback: (Int, String?) -> Unit): Closeable {
        val watch = watches.getOrPut(file) { SharedWatch(file).apply { startWatching() } }
        watch.listeners.add(callback)
        return Closeable {
            synchronized(this) {
                if (watch.listeners.remove(callback) && watch.listeners.isEmpty()) {
                    watches.remove(file)
                    watch.stopWatching()
                }
            }
        }
    }
}

internal class IndexObservers(private val app: FmApplication, private val change: (String?) -> Unit) {
    private val entries = mutableMapOf<String, Closeable>()
    // Media providers can notify through either a concrete volume or the merged external URI.
    // The worker reads the primary generation only, so removable media never enter the index.
    private val media = MediaStore.AUTHORITY_URI
    private var subscription: Closeable? = null

    private fun observe(context: Context, uri: Uri, callback: () -> Unit): Closeable {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) = callback()
        }
        context.contentResolver.registerContentObserver(uri, true, observer)
        return Closeable { context.contentResolver.unregisterContentObserver(observer) }
    }

    @Synchronized fun update(ids: Sequence<String>) {
        if (subscription == null) subscription = runCatching { observe(app, media) { change(null) } }.getOrNull()
        // Keep the process watch budget bounded. A foreground directory check covers overflow.
        val wanted = ids.take(512).toSet()
        (entries.keys - wanted).forEach { entries.remove(it)?.close() }
        for (id in wanted) {
            if (id in entries) continue
            val uri = Uri.parse(id)
            runCatching {
                if (uri.scheme == "file") {
                    val directory = File(requireNotNull(uri.path))
                    app.watches.watch(directory) { event, path ->
                        if (event and FileObserver.MODIFY == 0) {
                            change(if (path == null) id else Uri.fromFile(File(directory, path)).toString())
                        }
                    }
                } else {
                    val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getDocumentId(uri))
                    observe(app, children) { change(id) }
                }
            }.onSuccess { entries[id] = it }
        }
    }

    @Synchronized fun clear() {
        subscription?.close()
        subscription = null
        entries.values.forEach { it.close() }
        entries.clear()
    }
}
