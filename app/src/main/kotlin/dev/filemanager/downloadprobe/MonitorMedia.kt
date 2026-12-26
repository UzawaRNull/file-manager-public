package dev.filemanager.downloadprobe

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File

/** Monitor and discovery share grant boundaries, never their checkpoints or scan results. */
internal fun FmApplication.monitorAccess(): String {
    if (Environment.getExternalStorageState() !in setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY))
        return ""
    if (Environment.isExternalStorageManager()) return "primary"
    return contentResolver.persistedUriPermissions.asSequence().filter {
        it.isReadPermission && DocumentsContract.isTreeUri(it.uri) && repo.internal(it.uri.toString())
    }.map { it.uri.toString() }.sorted().joinToString("\n")
}

internal class MonitorMedia(private val app: FmApplication) {
    private val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
    private val files = MediaStore.Files.getContentUri(volume)
    private val downloads = MediaStore.Downloads.getContentUri(volume)
    private val primary = Environment.getExternalStorageDirectory()
    private val resolver = app.contentResolver
    private val required = arrayOf("_id", "generation_added", "generation_modified", "relative_path",
        "_display_name", "_size", "is_pending", "is_trashed")
    private var projection = required + arrayOf("owner_package_name", "is_download")
    private var readOrigin = true

    fun stamp(): MediaStamp {
        val access = app.monitorAccess()
        val version = checkNotNull(MediaStore.getVersion(app, volume))
        return MediaStamp(version, MediaStore.getGeneration(app, volume), access)
    }

    private fun args(where: String, values: Array<String>) = Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, where)
        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, values)
        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
    }

    fun changes(after: Long, through: Long): List<DownloadRow> =
        query(args("generation_modified > ? AND generation_modified <= ?",
            arrayOf(after.toString(), through.toString())))

    fun current(id: Long) = query(args("_id = ?", arrayOf(id.toString()))).singleOrNull()

    private fun query(args: Bundle): List<DownloadRow> {
        val result = linkedMapOf<Long, DownloadRow>()
        val cursor = try {
            resolver.query(files, projection, args, null)
        } catch (unsupported: IllegalArgumentException) {
            if (projection === required) throw unsupported
            // Some providers hide attribution columns. A missing owner is never inferred from a path.
            projection = required
            resolver.query(files, required, args, null)
        }
        checkNotNull(cursor).use { c ->
            val owner = c.getColumnIndex("owner_package_name")
            val download = c.getColumnIndex("is_download")
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val parent = c.getString(3).orEmpty().trimEnd('/')
                val name = c.getString(4).orEmpty()
                if (name.isBlank() || '/' in name) continue
                result[id] = DownloadRow(id, c.getLong(1), c.getLong(2),
                    if (parent.isEmpty()) name else "$parent/$name", c.getLong(5),
                    if (owner < 0) null else c.getString(owner), c.getInt(6) != 0,
                    c.getInt(7) != 0, download >= 0 && c.getInt(download) != 0)
            }
        }
        // DOWNLOAD_URI is not a valid Files projection on all devices. Use the Downloads
        // view only to enrich the bounded set above. Never use that view for discovery.
        if (readOrigin) for (chunk in result.values.filterNot { it.trashed }.chunked(128)) {
            val ids = chunk.map { it.id.toString() }.toTypedArray()
            val selected = args("_id IN (${ids.joinToString { "?" }})", ids)
            val extra = try {
                resolver.query(downloads, arrayOf("_id", "generation_modified", "download_uri"), selected, null)
            } catch (_: IllegalArgumentException) {
                readOrigin = false
                break
            } catch (_: SecurityException) {
                // The volume may be visible while the optional source metadata is restricted.
                break
            }
            checkNotNull(extra).use { c ->
                while (c.moveToNext()) {
                    val row = result[c.getLong(0)] ?: continue
                    if (row.modified != c.getLong(1)) continue
                    result[row.id] = row.copy(download = true, evidence = TransferEvidence.from(c.getString(2), row.owner))
                }
            }
        }
        return result.values.toList()
    }

    /** Resolve only an already indexed row. SAF alone never expands MediaStore visibility. */
    fun file(row: DownloadRow, access: String): FileEntry? {
        if (!IndexPolicy.allowed(row.path) || access.isEmpty()) return null
        val id = if (access == "primary") Uri.fromFile(File(primary, row.path)) else {
            val doc = "primary:" + row.path
            val grant = access.lineSequence().map(Uri::parse).firstOrNull {
                val root = DocumentsContract.getTreeDocumentId(it).trimEnd('/')
                root == "primary:" || doc.startsWith("$root/")
            } ?: return null
            DocumentsContract.buildDocumentUriUsingTree(grant, doc)
        }
        return app.repo.stat(id.toString())?.takeIf {
            !it.isDirectory && it.name == row.name && it.parentId != null && it.size == row.size
        }
    }
}
