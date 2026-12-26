package dev.filemanager.downloadprobe

import java.net.URI

/** Only the classification survives the cursor. Never retain or log addresses or query strings. */
internal enum class TransferEvidence {
    NONE, NETWORK, SAVED_COPY, CONFLICT;

    companion object {
        fun from(value: String?, owner: String?): TransferEvidence {
            if (value.isNullOrBlank()) return NONE
            val uri = runCatching { URI(value) }.getOrNull() ?: return CONFLICT
            return when (uri.scheme?.lowercase()) {
                "http", "https" -> if (!uri.host.isNullOrEmpty()) NETWORK else CONFLICT
                // A local provider export must be explicitly identified by the originating chat app.
                "content" -> if (owner in chatApps && uri.authority == "$owner.fileprovider" &&
                    !uri.path.isNullOrBlank()) SAVED_COPY else CONFLICT
                else -> CONFLICT
            }
        }
    }
}

private const val QQ = "com.tencent.mobileqq"
private const val WECHAT = "com.tencent.mm"
private val chatApps = setOf(QQ, WECHAT)
private val browsers = setOf("com.android.chrome", "com.chrome.beta", "com.android.browser",
    "org.mozilla.firefox", "com.microsoft.emmx", "com.tencent.mtt", "com.UCMobile",
    "com.sec.android.app.sbrowser", "com.mi.globalbrowser", "com.heytap.browser")
private val localEditors = setOf("cn.wps.moffice_eng", "cn.wps.moffice", "com.google.android.apps.nbu.files",
    "com.android.documentsui", "com.google.android.documentsui", "com.android.fileexplorer")

internal data class MediaStamp(val version: String, val generation: Long, val access: String) {
    fun continues(previous: MediaStamp) =
        version == previous.version && access == previous.access && generation >= previous.generation
}

internal data class DownloadRow(
    val id: Long, val added: Long, val modified: Long, val path: String, val size: Long,
    val owner: String?, val pending: Boolean, val trashed: Boolean, val download: Boolean,
    val evidence: TransferEvidence = TransferEvidence.NONE
) {
    val name get() = path.substringAfterLast('/')
    val temporary get() = DownloadReadiness.isTemporary(name)
    val unfinished get() = pending || temporary || size <= 0

    /** DL-06: location and IS_DOWNLOAD may both come from the same provider rule. */
    fun supported(appId: String): Boolean {
        if (trashed || unfinished || owner == appId || owner in localEditors || evidence == TransferEvidence.CONFLICT)
            return false
        val key = path.lowercase()
        if (!IndexPolicy.allowed(key) || key.startsWith("android/data/") || key.startsWith("android/obb/") ||
            key.contains('\\') || key.any { it.code < 32 }) return false
        val parts = key.split('/')
        if (parts.any { it in setOf("dcim", "camera", "screenshots", "screenrecord", "screenrecords",
                "screenrecordings", "screen recordings", "screencaptures", "thumbnail", "image2", "videocache",
                "cacheimage", "cachevideo", "回收站", "截图", "录屏") } ||
            name.lowercase().replace(" ", "").let { it.startsWith("screenshot") || it.startsWith("screenrecord") ||
                it.startsWith("截屏") || it.startsWith("截图") || it.startsWith("录屏") }) return false
        val parent = parts.dropLast(1)
        val inDownloads = "download" in parent || "downloads" in parent
        val qq = "qqfile_recv" in parent
        val wechat = "micromsg" in parent || "weixin" in parent || WECHAT in parent
        if (qq && owner != null && owner != QQ || wechat && owner != null && owner != WECHAT) return false
        if (wechat && !inDownloads) return false
        if (evidence == TransferEvidence.SAVED_COPY) return owner in chatApps && download
        if (evidence == TransferEvidence.NETWORK) return true
        return when (owner) {
            QQ -> qq || inDownloads
            WECHAT -> inDownloads
            in browsers -> download || inDownloads || "ucdownloads" in parent || "qqbrowser" in parent
            else -> false
        }
    }
}

/** One writer per primary volume. Crash/re-enable always starts at a fresh silent boundary.
 * A null cursor, cancellation or any exception leaves the previous checkpoint untouched. */
internal class DownloadEvents {
    var checkpoint: MediaStamp? = null
        private set
    private var baseline = 0L
    // A pending row can be invisible to other UIDs. Also, an in-flight edit can move its
    // generation_modified past a query's upper bound before that query reaches the row.
    // Remember identities so first publication survives either gap, but edits cannot replay it.
    private val observed = linkedMapOf<Long, Long>()
    private var forgottenThrough = 0L
    private data class Pending(val row: DownloadRow, val repeat: Boolean)
    private val pending = linkedMapOf<Long, Pending>()
    private val active = linkedMapOf<Long, DownloadRow>()
    val candidates: Collection<DownloadRow> get() = active.values.toList()

    fun read(stamp: () -> MediaStamp, query: (Long, Long) -> List<DownloadRow>) {
        val upper = stamp()
        val old = checkpoint
        if (old == null || !upper.continues(old)) {
            reset(upper)
            return
        }
        if (upper.generation == old.generation) return
        val rows = query(old.generation, upper.generation)
        val current = stamp()
        if (!current.continues(upper)) {
            reset(current)
            return
        }
        // Do not consume a later generation which arrived while the cursor was being read.
        for (row in rows) {
            if (row.modified in (old.generation + 1)..upper.generation && row.added in 1..row.modified)
                accept(row, old.generation)
        }
        checkpoint = upper
    }

    private fun reset(stamp: MediaStamp) {
        pending.clear()
        active.clear()
        observed.clear()
        forgottenThrough = stamp.generation
        baseline = stamp.generation
        checkpoint = stamp
    }

    private fun accept(row: DownloadRow, after: Long) {
        val before = pending.remove(row.id)
        val checking = active.remove(row.id)
        val newRow = row.added > after ||
            (row.added > forgottenThrough && observed[row.id] == null && before == null && checking == null)
        if (newRow) {
            observed[row.id] = row.added
            if (observed.size > 4096) {
                val oldest = observed.keys.first()
                forgottenThrough = maxOf(forgottenThrough, observed.remove(oldest)!!)
            }
        }
        if (row.trashed) return
        val previous = before?.row ?: checking
        // A move of a completed or still stabilizing file is not a publication.
        if (!newRow && previous != null && (row.added != previous.added ||
            previous.owner != null && row.owner != previous.owner ||
            row.path != previous.path && !previous.temporary && !previous.pending)) return

        // A rewrite of an old ID needs a new transfer signal: observe the pending row
        // without an address, then a network address supplied for this publication.
        val repeat = !newRow && (before?.repeat ?: (checking == null))
        if (row.unfinished) {
            if (!repeat || row.pending && row.evidence == TransferEvidence.NONE || before?.repeat == true) {
                pending[row.id] = Pending(row, repeat)
                // Unfinished rows have no timer. Limit memory even if a provider never publishes.
                if (pending.size > 4096) pending.remove(pending.keys.first())
            }
        } else if (!repeat && row.added > baseline ||
            before?.repeat == true && row.evidence == TransferEvidence.NETWORK) {
            active[row.id] = row
        }
    }

    fun finish(id: Long) { active.remove(id) }
}
