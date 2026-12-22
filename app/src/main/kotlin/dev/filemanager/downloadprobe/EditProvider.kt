package dev.filemanager.downloadprobe

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Only the chosen EDIT activity gets a temporary grant, for a random URI naming one disposable
 * copy. There is no path lookup, directory enumeration or access to an original by filename.
 * Old descriptors cannot affect the original after the app commits or discards the copy.
 */
class EditProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri): String? = active[uri]?.source?.entry?.mime

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val draft = active[uri] ?: return null
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            val row = newRow()
            columns.forEach {
                row.add(when (it) {
                    OpenableColumns.DISPLAY_NAME -> draft.source.entry.name
                    OpenableColumns.SIZE -> draft.scratch.length()
                    else -> null
                })
            }
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val draft = active[uri] ?: throw FileNotFoundException("编辑授权已失效")
        val flags = ParcelFileDescriptor.parseMode(mode) and ParcelFileDescriptor.MODE_CREATE.inv()
        return ParcelFileDescriptor.open(draft.scratch, flags)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    internal companion object {
        private val active = ConcurrentHashMap<Uri, ExternalDraft>()
        const val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        fun issue(context: Context, draft: ExternalDraft): Uri {
            val uri = Uri.Builder().scheme("content").authority(context.packageName + ".edit")
                .appendPath(UUID.randomUUID().toString()).build()
            active[uri] = draft
            return uri
        }

        fun revoke(context: Context, uri: Uri) {
            active.remove(uri)
            context.revokeUriPermission(uri, flags)
        }
    }
}
