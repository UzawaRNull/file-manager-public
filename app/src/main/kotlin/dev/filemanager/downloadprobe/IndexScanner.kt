package dev.filemanager.downloadprobe

import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

internal data class IndexRequest(val scope: String, val ids: Set<String>, val moves: Map<String, String>,
                                 val force: Boolean, val checkDirectories: Boolean, val generation: Long,
                                 val manual: Boolean = false)

/** Confined to FileIndex's writer lock. Only successfully enumerated parents prove absence.
 * A failed or interrupted traversal can add metadata, but cannot sweep existing rows. */
internal class IndexScanner(private val app: FmApplication, private val db: IndexDatabase) {
    @Volatile var fullScans = 0
        private set
    @Volatile var lastDelta = 0
        private set
    @Volatile var lastQueryMs = 0L
        private set

    private val repo get() = app.repo
    private val primary = Environment.getExternalStorageDirectory()
    private var cachedScope: String? = null
    private var availableTrees = emptySet<String>()
    private var lastUnindexedCheck = 0L
    private val rows = linkedMapOf<String, IndexRow>()
    private val dirs = linkedMapOf<String, FileEntry>()

    fun directories() = dirs.values.asSequence().map { it.id }
    fun invalidate() { cachedScope = null }
    fun contains(scope: String, id: String): Boolean =
        cachedScope == scope && key(id)?.let { rows[it]?.file }?.let { !it.isDirectory && it.id == id } == true

    private fun key(id: String): String? {
        val uri = Uri.parse(id)
        val path = when {
            uri.scheme == "file" -> {
                val file = File(uri.path ?: return null).toPath().normalize()
                if (!file.startsWith(primary.toPath())) return null
                primary.toPath().relativize(file).toString()
            }
            uri.authority == "com.android.externalstorage.documents" && DocumentsContract.isTreeUri(uri) -> {
                val doc = DocumentsContract.getDocumentId(uri)
                if (!doc.startsWith("primary:")) return null
                doc.removePrefix("primary:").trimEnd('/')
            }
            else -> return null
        }
        return path.takeIf(IndexPolicy::allowed)
    }

    private fun localId(path: String) = Uri.fromFile(File(primary, path)).toString()

    fun sync(request: IndexRequest, current: IndexSnapshot, valid: () -> Boolean,
             currentEpoch: () -> Long, publish: (IndexSnapshot) -> Unit) {
        val scope = request.scope
        val direct = scope == "primary"
        if (scope == "none") {
            if (cachedScope != scope) {
                rows.clear()
                dirs.clear()
                db.enter(scope)
            }
            cachedScope = scope
            publish(IndexSnapshot(scope, ready = true))
            return
        }
        val roots = repo.roots().filter { repo.internal(it.id) && direct == it.id.startsWith("file:") }
        val expected = if (direct) 1 else scope.lines().size
        if (roots.isEmpty()) {
            // Persisted SAF capability may survive an unavailable provider. Retain its DB rows
            // but never offer a cached, inaccessible document to either UI or picker.
            invalidate()
            publish(IndexSnapshot(scope, error = "存储位置暂时不可用，请稍后重试"))
            return
        }
        val trees = if (direct) emptySet() else roots.mapTo(hashSetOf()) {
            DocumentsContract.getTreeDocumentId(Uri.parse(it.id))
        }
        val cold = cachedScope != scope || availableTrees != trees
        val rootMap = roots.mapNotNull { entry -> key(entry.id)?.let { it to entry } }.toMap()
        if (cold) {
            rows.clear()
            dirs.clear()
            db.enter(scope)
            availableTrees = trees
            fun accessible(row: IndexRow) = direct ||
                DocumentsContract.getTreeDocumentId(Uri.parse(row.file.id)) in trees
            val start = SystemClock.elapsedRealtime()
            val first = db.read(first = true).values.filter(::accessible)
            lastQueryMs = SystemClock.elapsedRealtime() - start
            if (first.isNotEmpty()) publish(IndexPolicy.snapshot(scope, first, false, true))
            for ((key, row) in db.read()) if (accessible(row)) rows[key] = row
            for ((path, row) in rows) if (row.file.isDirectory) dirs[path] = row.file
            cachedScope = scope
            if (rows.isNotEmpty()) publish(IndexPolicy.snapshot(scope, rows.values, true, true))
        }
        fun checkActive() {
            if (!valid()) throw CancellationException("Obsolete index generation")
        }
        checkActive()
        val now = System.currentTimeMillis()
        val checked = db.metadata("verified")?.toLongOrNull() ?: 0L
        val stale = checked == 0L || now - checked !in 0L..86_400_000L
        // A failed provider must not turn every subsequent observer event into a full scan.
        // An interrupted process leaves no retry marker, so that case retries immediately.
        val failedAt = db.metadata("failed")?.toLongOrNull() ?: 0L
        val retryLater = failedAt > 0 && now - failedAt in 0 until 300_000L
        // SAF has no portable generation number. Use child notifications while active and
        // amortize foreground reconciliation when the provider lacks reliable timestamps.
        val checkProvider = !direct && (cold || request.checkDirectories && now - checked >= 600_000L)
        val full = request.force || (!retryLater && (stale || checkProvider || failedAt > 0))
        val previousGeneration = db.metadata("generation")?.toLongOrNull() ?: -1L
        val media = if (direct) MediaChanges.read(app, db.metadata("version"), previousGeneration, full) else null
        val changes = media?.rows.orEmpty()
        val touched = linkedMapOf<String, String>()
        val pending = ArrayDeque<FileEntry>()
        val enumerated = hashSetOf<String>()
        val seen = hashSetOf<String>()
        val missing = hashSetOf<String>()
        val removedFiles = hashSetOf<String>()
        val replacedDirectories = hashSetOf<String>()
        val writes = linkedMapOf<String, IndexRow>()
        // Keep working grants visible while an unavailable tree's rows remain private in SQLite.
        var complete = roots.size == expected
        var delta = 0
        var threshold = 256
        val initial = rows.isEmpty()
        if (full) {
            fullScans++
            lastUnindexedCheck = SystemClock.elapsedRealtime()
            if (!cold || initial) publish(current.copy(loading = true, error = null))
            // A killed process will see verified=0 and safely retry, never treating a batch as final.
            db.store(emptyList(), metadata = mapOf("verified" to "0", "failed" to "0"))
            pending.addAll(rootMap.values)
        } else {
            for (id in request.ids) {
                val path = key(id) ?: continue
                if (direct) touched[path] = localId(path)
                else if (id.startsWith("content:")) touched[path] = id
            }
            if (direct) {
                for (path in changes.keys) touched[path] = localId(path)
                val elapsed = SystemClock.elapsedRealtime()
                if (cold || request.manual || request.checkDirectories && elapsed - lastUnindexedCheck >= 300_000L) {
                    // Editing bytes need not change a directory timestamp. Files absent from
                    // MediaStore have no generation signal after a process death. Check their
                    // known paths after the persisted first batch, without re-walking the tree.
                    for ((path, row) in rows) {
                        if (row.mediaId != 0L || row.file.isDirectory || path in touched) continue
                        checkActive()
                        val local = File(primary, path)
                        if (local.lastModified() != row.file.modified || local.length() != row.file.size)
                            touched[path] = row.file.id
                    }
                    lastUnindexedCheck = elapsed
                }
            }
            // A concrete path event already identifies the affected child. Leave the
            // original parent stamp intact for missed-sibling checks on the next resume.
            if (cold || request.checkDirectories ||
                (request.ids.isEmpty() && media != null && media.generation != previousGeneration)) {
                for ((path, dir) in dirs) {
                    if (direct && File(primary, path).lastModified() != dir.modified) {
                        val parent = dirs[path.substringBeforeLast('/', "")]
                        if (parent != null && parent.id != dir.id) pending.add(parent)
                        pending.add(dir)
                    }
                }
            }
        }
        val metadata = mutableMapOf<String, String>()
        if (media != null && (media.generation != previousGeneration || media.reset)) {
            metadata["version"] = media.version
            metadata["generation"] = media.generation.toString()
        }
        if (!full && pending.isEmpty() && touched.isEmpty() && !cold && current.error == null) {
            if (metadata.isNotEmpty()) db.store(emptyList(), metadata = metadata)
            return
        }

        val observations = app.catalog.recent().asSequence().filter { it.available }
            .mapNotNull { entry -> key(entry.id)?.let { it to entry } }.toMap()
        val moved = request.moves.mapNotNull { (new, old) ->
            val from = key(old)?.let { rows[it] } ?: return@mapNotNull null
            key(new)?.let { it to from }
        }.toMap().toMutableMap()
        if (moved.values.any { it.file.isDirectory }) {
            val folders = moved.filterValues { it.file.isDirectory }.entries.associate { it.value.path to it.key }
            for ((path, row) in rows) {
                if (row.file.isDirectory) continue
                var ancestor = path
                while ('/' in ancestor) {
                    ancestor = ancestor.substringBeforeLast('/')
                    val target = folders[ancestor] ?: continue
                    moved.putIfAbsent(target + path.removePrefix(ancestor), row)
                    break
                }
            }
        }

        fun flush() {
            checkActive()
            if (writes.isEmpty()) return
            // A large delta can also span transactions. Invalidate its completion marker
            // until the final transaction, so an interrupted merge is always retried.
            if (!full) metadata["verified"] = checked.toString()
            db.store(writes.values, metadata = if (full) emptyMap() else mapOf("verified" to "0"))
            writes.clear()
        }
        fun accept(path: String, file: FileEntry) {
            checkActive()
            seen.add(path)
            val previous = rows[path]
            val info = changes[path]
            val row = IndexPolicy.entry(path, file, previous, observations[path], info?.added, info?.id, moved[path])
            if (previous == row) return
            if (file.isDirectory) dirs[path] = file else {
                if (dirs.remove(path) != null) replacedDirectories.add(path)
                delta++
            }
            rows[path] = row
            writes[path] = row
            if (writes.size >= 512) flush()
            if (initial && delta >= threshold) {
                threshold *= 2
                publish(IndexPolicy.snapshot(scope, rows.values, false, true))
            }
        }
        if (initial && direct && changes.isNotEmpty()) {
            // MediaStore is an accelerator, never the coverage boundary. Check real access first.
            val first = arrayListOf<IndexRow>()
            for ((path, info) in changes.entries.take(96)) {
                checkActive()
                val entry = repo.stat(localId(path)) ?: continue
                if (!entry.isDirectory) first.add(IndexPolicy.entry(path, entry, null, observations[path], info.added, info.id, null))
            }
            if (first.isNotEmpty()) publish(IndexPolicy.snapshot(scope, first, false, true))
        }
        val grouped = touched.entries.groupBy { it.key.substringBeforeLast('/', "") }
        for ((parent, items) in grouped) {
            val container = dirs[parent]
            if (container == null) {
                // A newly created nested path may be reported before its ancestors.
                var ancestor = parent
                while (ancestor.isNotEmpty() && ancestor !in dirs) ancestor = ancestor.substringBeforeLast('/', "")
                dirs[ancestor]?.let { pending.add(it) }
            }
            if (items.size > 32 && container != null) {
                pending.add(container)
                continue
            }
            for ((path, id) in items) {
                checkActive()
                val entry = repo.stat(id)
                when {
                    // A missing provider response is ambiguous. A direct path with ENOENT
                    // under a still readable parent can be removed without listing its siblings.
                    entry == null && direct && container != null && rows[path]?.file?.isDirectory == false &&
                        java.nio.file.Files.notExists(File(primary, path).toPath()) &&
                        repo.stat(container.id)?.isDirectory == true -> removedFiles.add(path)
                    entry == null && container != null -> pending.add(container)
                    entry == null -> missing.add(path)
                    entry.isDirectory -> pending.add(entry)
                    else -> accept(path, entry)
                }
            }
        }
        // Traverse new subtrees. A directory event in an existing tree reads just that level.
        while (pending.isNotEmpty()) {
            checkActive()
            val item = pending.removeFirst()
            val path = key(item.id) ?: continue
            if (!enumerated.add(path)) continue
            val directory = repo.stat(item.id)
            if (directory == null) {
                missing.add(path)
                enumerated.remove(path)
                continue
            }
            if (!directory.isDirectory) {
                accept(path, directory)
                continue
            }
            val children = try {
                repo.indexChildren(item.id)
            } catch (_: IOException) {
                complete = false
                continue
            } catch (_: SecurityException) {
                complete = false
                continue
            }
            accept(path, directory)
            for (child in children) {
                if (Discovery.excluded(child.name)) continue
                // The local parent was checked and listFiles never returns a nested name.
                val childKey = if (direct) {
                    if (path.isEmpty()) child.name else path + "/" + child.name
                } else key(child.id) ?: continue
                val previous = rows[childKey]
                if (child.isDirectory && (full || previous?.file?.isDirectory != true ||
                        previous.file.modified != child.modified)) pending.add(child)
                accept(childKey, child)
            }
        }

        val epoch = currentEpoch()
        if (epoch != request.generation) throw CancellationException()
        checkActive()
        // Full traversal compares all keys. Delta traversal only owns children of parents
        // whose complete listing was observed. Untouched scopes remain outside its delete set.
        if (missing.any { it in seen || it in rootMap }) complete = false
        val absent = IndexPolicy.removals(rows.keys, seen, rootMap.keys, enumerated + replacedDirectories, complete, full,
            request.generation, epoch) + if (complete) removedFiles - seen else emptySet()
        if (full && complete) metadata["verified"] = now.toString()
        if (!complete) {
            metadata.clear()
            if (!retryLater || full) metadata["failed"] = now.toString()
        }
        checkActive()
        if (writes.isNotEmpty() || absent.isNotEmpty() || metadata.isNotEmpty())
            db.store(writes.values, absent, metadata)
        for (path in absent) {
            if (rows.remove(path)?.file?.isDirectory == false) delta++
            dirs.remove(path)
        }
        lastDelta = delta
        val error = if (complete && (full || !retryLater)) null else "部分文件夹暂时不可用，请稍后重试"
        if (full || cold || delta > 0 || current.loading || current.error != error)
            publish(IndexPolicy.snapshot(scope, rows.values, true, false, error))
    }
}
