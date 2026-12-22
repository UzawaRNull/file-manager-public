package dev.filemanager.downloadprobe

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Only derived metadata lives here. Android's corruption handler may discard this database safely. */
internal class IndexDatabase(private val context: Context, private val filename: String = "discovery.db") :
    SQLiteOpenHelper(context, filename, null, VERSION) {
    val bytes get() = context.getDatabasePath(filename).length()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
        db.execSQL("""CREATE TABLE files (
            path TEXT PRIMARY KEY, uri TEXT NOT NULL, name TEXT NOT NULL, parent TEXT,
            mime TEXT, bytes INTEGER, modified INTEGER, directory INTEGER, writable INTEGER,
            effective INTEGER, source TEXT, added INTEGER, media_id INTEGER, kind TEXT)""")
        db.execSQL("CREATE INDEX recent ON files(directory,effective DESC,uri)")
        db.execSQL("CREATE INDEX category ON files(kind,modified DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // No business tables or grant references may be added to this rebuildable schema.
        db.execSQL("DROP TABLE IF EXISTS files")
        db.execSQL("DROP TABLE IF EXISTS meta")
        onCreate(db)
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        onUpgrade(db, oldVersion, newVersion)

    private inline fun write(block: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            block(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun metadata(key: String): String? =
        readableDatabase.rawQuery("SELECT v FROM meta WHERE k=?", arrayOf(key)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    fun enter(scope: String) {
        if (!IndexPolicy.rebuild(metadata("scope"), scope, readableDatabase.version, VERSION)) return
        write { db ->
            db.delete("files", null, null)
            db.delete("meta", null, null)
            db.execSQL("INSERT INTO meta VALUES ('scope',?)", arrayOf(scope))
        }
    }

    fun read(first: Boolean = false): Map<String, IndexRow> {
        val result = linkedMapOf<String, IndexRow>()
        val order = if (first) " WHERE directory=0 ORDER BY effective DESC,uri LIMIT 256" else ""
        readableDatabase.rawQuery("SELECT * FROM files$order", null).use { c ->
            while (c.moveToNext()) {
                val file = FileEntry(c.getString(1), c.getString(2), c.getString(3), c.getString(4),
                    c.getLong(5), c.getLong(6), c.getInt(7) != 0, c.getInt(8) != 0, c.getLong(9), c.getString(10))
                val key = c.getString(0)
                result[key] = IndexRow(key, file, c.getLong(11), c.getLong(12), c.getString(13))
            }
        }
        return result
    }

    fun store(upserts: Collection<IndexRow>, deleted: Collection<String> = emptySet(),
              metadata: Map<String, String> = emptyMap()) = write { db ->
        if (upserts.isNotEmpty()) db.compileStatement(
            "INSERT OR REPLACE INTO files VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)"
        ).use { sql ->
            for (row in upserts) {
                val file = row.file
                sql.bindString(1, row.path)
                sql.bindString(2, file.id)
                sql.bindString(3, file.name)
                if (file.parentId == null) sql.bindNull(4) else sql.bindString(4, file.parentId)
                sql.bindString(5, file.mime)
                sql.bindLong(6, file.size)
                sql.bindLong(7, file.modified)
                sql.bindLong(8, if (file.isDirectory) 1L else 0L)
                sql.bindLong(9, if (file.canWrite) 1L else 0L)
                sql.bindLong(10, file.arrival)
                sql.bindString(11, file.source)
                sql.bindLong(12, row.added)
                sql.bindLong(13, row.mediaId)
                sql.bindString(14, row.kind)
                sql.executeInsert()
            }
        }
        if (deleted.isNotEmpty()) db.compileStatement("DELETE FROM files WHERE path=?").use { sql ->
            for (path in deleted) {
                sql.bindString(1, path)
                sql.executeUpdateDelete()
            }
        }
        for ((key, value) in metadata) db.execSQL("INSERT OR REPLACE INTO meta VALUES (?,?)", arrayOf(key, value))
    }

    companion object { const val VERSION = 1 }
}
