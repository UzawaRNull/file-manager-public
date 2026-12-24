package dev.filemanager.downloadprobe

import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.FileNotFoundException

/** Two read-only sources. Android grants access only to documents explicitly selected/shared. */
class DeliveryDocumentsProvider : DocumentsProvider() {
    private val app: FmApplication get() = context!!.applicationContext as FmApplication
    override fun onCreate() = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(projection ?: ROOT_COLUMNS)
        listOf("recent" to "最近文件", "queue" to "文件暂存区").forEach { (id, title) ->
            cursor.newRow().put(cursor, Root.COLUMN_ROOT_ID, id).put(cursor, Root.COLUMN_DOCUMENT_ID, id)
                .put(cursor, Root.COLUMN_TITLE, title).put(cursor, Root.COLUMN_SUMMARY, app.getString(R.string.app_name))
                .put(cursor, Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_RECENTS)
                .put(cursor, Root.COLUMN_MIME_TYPES, "*/*").put(cursor, Root.COLUMN_ICON, R.drawable.ic_app)
        }
        return cursor
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: DOC_COLUMNS).apply { addDocument(this, documentId) }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val entries = when (parentDocumentId) { "recent" -> emptyList(); "queue" -> app.catalog.queue(); else -> throw FileNotFoundException("不是文件来源") }
        return MatrixCursor(projection ?: DOC_COLUMNS).apply {
            if (parentDocumentId == "recent") app.catalog.pickerRows().forEach { (id,f) -> addFile(this,id,f) }
            entries.filter { it.available }.forEach { entry ->
                runCatching { addDocument(this, app.catalog.documentIdFor(parentDocumentId, entry.id)) }
            }
            setNotificationUri(context!!.contentResolver, DocumentsContract.buildChildDocumentsUri(AUTHORITY, parentDocumentId))
        }
    }

    override fun queryRecentDocuments(rootId: String, projection: Array<out String>?): Cursor = queryChildDocuments(rootId, projection, null as String?)

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        if (parentDocumentId == "recent") return runCatching {
            val id = app.catalog.resolve(documentId)
            app.index.contains(id)
        }.getOrDefault(false)
        val entries = when (parentDocumentId) { "queue" -> app.catalog.queue(); else -> return false }
        return runCatching { val id = app.catalog.resolve(documentId); entries.any { it.available && it.id == id } }.getOrDefault(false)
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("文件来源只允许读取")
        signal?.throwIfCanceled()
        val id = app.catalog.resolve(documentId)
        val file = app.repo.stat(id) ?: throw FileNotFoundException("文件已移动、删除或权限已改变")
        if (file.isDirectory) throw FileNotFoundException("不能读取文件夹")
        // Revalidate the source at open time; a picker result is not proof of readable bytes.
        return app.catalog.openDocument(documentId, signal).also { if (documentId.startsWith("stage-")) app.catalog.renew() }
    }

    private fun addDocument(cursor: MatrixCursor, id: String) {
        if (id == "recent" || id == "queue") {
            cursor.newRow().put(cursor, Document.COLUMN_DOCUMENT_ID, id)
                .put(cursor, Document.COLUMN_DISPLAY_NAME, if (id == "recent") "最近文件" else "文件暂存区")
                .put(cursor, Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR).put(cursor, Document.COLUMN_FLAGS, 0)
            return
        }
        val file = app.repo.stat(app.catalog.resolve(id)) ?: throw FileNotFoundException("文件已不可访问")
        if (file.isDirectory) throw FileNotFoundException("不支持文件夹交付")
        addFile(cursor,id,file)
    }
    private fun addFile(cursor: MatrixCursor,id: String,file: FileEntry) {
        cursor.newRow().put(cursor, Document.COLUMN_DOCUMENT_ID, id).put(cursor, Document.COLUMN_DISPLAY_NAME, file.name)
            .put(cursor, Document.COLUMN_MIME_TYPE, file.mime).put(cursor, Document.COLUMN_SIZE, file.size)
            .put(cursor, Document.COLUMN_LAST_MODIFIED, file.modified).put(cursor, Document.COLUMN_FLAGS, 0)
    }

    private fun MatrixCursor.RowBuilder.put(cursor: MatrixCursor, column: String, value: Any?): MatrixCursor.RowBuilder {
        if (cursor.getColumnIndex(column) >= 0) add(column, value)
        return this
    }

    companion object {
        val AUTHORITY = BuildConfig.APPLICATION_ID + ".recent"
        private val ROOT_COLUMNS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY, Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES, Root.COLUMN_ICON)
        private val DOC_COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)
        fun uriFor(id: String): Uri = DocumentsContract.buildDocumentUri(AUTHORITY, FmApplication.instance.catalog.documentId(id))
    }
}
