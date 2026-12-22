package dev.filemanager.downloadprobe

import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import java.io.File

internal data class IndexMedia(val id: Long, val added: Long)
internal data class MediaChanges(val version: String, val generation: Long, val reset: Boolean,
                                 val rows: Map<String, IndexMedia>) {
    companion object {
        /** Generation can be compared only within a single MediaStore version. No deletion
         * tombstones are guaranteed, so directory stamps and explicit events are also checked. */
        fun read(context: Context, previous: String?, after: Long, full: Boolean): MediaChanges? = runCatching {
            val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
            val version = MediaStore.getVersion(context, volume) ?: return null
            val generation = MediaStore.getGeneration(context, volume)
            val reset = previous != version || generation < after
            if (!full && !reset && generation == after) return MediaChanges(version, generation, false, emptyMap())
            val all = reset || full
            val rows = linkedMapOf<String, IndexMedia>()
            val prefix = Environment.getExternalStorageDirectory().path + File.separator
            context.contentResolver.query(
                MediaStore.Files.getContentUri(volume), arrayOf("_id", "_data", "date_added"),
                if (all) null else "generation_modified > ?", if (all) null else arrayOf(after.toString()),
                "date_added DESC"
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val path = cursor.getString(1) ?: continue
                    if (!path.startsWith(prefix)) continue
                    val key = path.removePrefix(prefix)
                    if (IndexPolicy.allowed(key)) rows[key] = IndexMedia(cursor.getLong(0), cursor.getLong(2) * 1000L)
                }
            } ?: return null
            MediaChanges(version, generation, reset, rows)
        }.getOrNull()
    }
}
