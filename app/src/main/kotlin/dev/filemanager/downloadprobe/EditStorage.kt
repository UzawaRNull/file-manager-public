package dev.filemanager.downloadprobe

import android.net.Uri
import java.io.File
import android.os.ParcelFileDescriptor
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

internal data class EditSource(val entry: FileEntry, val version: String, val folder: String)

/** An edit always starts from an identified, writable file. Never silently save over a replacement. */
internal class EditStorage(private val app: FmApplication) {
    private val repo get() = app.repo

    private fun source(id: String): EditSource {
        val file = requireNotNull(repo.stat(id)) { "文件不存在或访问权限已改变" }
        require(!file.isDirectory && file.canWrite) { "文件只读，无法编辑" }
        val parent = requireNotNull(file.parentId) { "无法确定原文件夹" }
        val folder = requireNotNull(repo.stat(parent)) { "原文件夹不可用" }
        return EditSource(file, app.catalog.editVersion(id), folder.name)
    }

    private fun unchanged(before: EditSource) {
        check(source(before.entry.id).version == before.version) { "原文件已变化，请另存为新文件" }
    }

    fun readText(id: String): Pair<EditSource, EditableText> {
        val before = source(id)
        // Never use the reader's truncated preview as the editor's backing data. Reserve space for
        // UTF-16 text, history, layout and encoding buffers, including unknown-size SAF streams.
        val limit = (Runtime.getRuntime().maxMemory() / 64).coerceAtMost(Int.MAX_VALUE.toLong() - 1).toInt()
        val bytes = repo.openRead(id).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(n <= limit - out.size()) { "文件太大，无法安全加载全文。请使用外部应用编辑" }
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
        unchanged(before)
        return before to EditableText.decode(bytes)
    }

    fun prepareExternal(id: String): ExternalDraft {
        val before = source(id)
        val scratch = File.createTempFile("edit-", ".tmp", app.cacheDir)
        try {
            repo.openRead(id).use { input -> scratch.outputStream().use { input.copyTo(it) } }
            if (before.entry.size > 0) check(before.entry.size == scratch.length()) { "未能读取完整文件" }
            unchanged(before)
            return ExternalDraft(before, scratch, digest(scratch.inputStream()))
        } catch (failure: Exception) {
            scratch.delete()
            throw failure
        }
    }

    fun saveText(before: EditSource, text: EditableText, newName: String? = null): EditSource {
        val bytes = text.bytes()
        return save(before, newName) { bytes.inputStream() }
    }

    fun saveExternal(draft: ExternalDraft, newName: String? = null): EditSource {
        check(draft.scratch.isFile) { "外部编辑临时文件已失效，原文件已保留" }
        return save(draft.source, newName) { draft.scratch.inputStream() }
    }

    private fun save(before: EditSource, newName: String?, content: () -> InputStream): EditSource {
        val id = before.entry.id
        val parent = requireNotNull(before.entry.parentId)
        if (newName != null) {
            // create() rejects collisions. Never open the original for writing during Save As.
            val copy = repo.create(parent, newName, FileRepository.mime(newName))
            check(copy.id != id) { "目标已存在" }
            try {
                writeVerified(copy.id, content)
                app.index.changed(copy.id)
            } catch (failure: Exception) {
                runCatching { repo.delete(copy.id) }
                throw failure
            }
            return source(copy.id)
        }
        unchanged(before)
        if (Uri.parse(id).scheme == "file") {
            // Same-directory temporary file keeps the original intact even on a full volume.
            val name = ".fm-${UUID.randomUUID()}.partial"
            val pending = repo.create(parent, name, "application/octet-stream")
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(repo.openDescriptor(pending.id, "wt")).use { out ->
                    content().use { it.copyTo(out) }
                    out.flush()
                    out.fd.sync()
                }
                unchanged(before)
                val from = File(requireNotNull(Uri.parse(pending.id).path)).toPath()
                val to = File(requireNotNull(Uri.parse(id).path)).toPath()
                Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                if (repo.stat(pending.id) != null) runCatching { repo.delete(pending.id) }
            }
        } else {
            // SAF has no portable atomic overwrite. Keep an independent original until read-back
            // succeeds. Never discard the recovery file if the provider goes offline during rollback.
            val backup = File.createTempFile("restore-", ".bak", app.noBackupFilesDir)
            var retain = false
            try {
                repo.openRead(id).use { input -> backup.outputStream().use { input.copyTo(it) } }
                check(digest(backup.inputStream()).contentEquals(digest(repo.openRead(id)))) { "未能备份原文件，已停止保存" }
                unchanged(before)
                try {
                    writeVerified(id, content)
                } catch (failure: Exception) {
                    try {
                        writeVerified(id) { backup.inputStream() }
                    } catch (restore: Exception) {
                        retain = true
                        throw IllegalStateException("保存中断，原始内容保留在应用私有备份 ${backup.name}", restore)
                    }
                    throw failure
                }
            } finally {
                if (!retain) backup.delete()
            }
        }
        val after = source(id)
        app.catalog.edited(id, before.version, after.version)
        return after
    }

    private fun writeVerified(id: String, content: () -> InputStream) {
        val sha = MessageDigest.getInstance("SHA-256")
        content().use { input ->
            repo.openWrite(id).use { output -> java.security.DigestInputStream(input, sha).copyTo(output) }
        }
        check(digest(repo.openRead(id)).contentEquals(sha.digest())) { "文件写入校验失败" }
    }
}

private fun digest(input: InputStream): ByteArray = input.use {
    val sha = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val count = it.read(buffer)
        if (count < 0) break
        sha.update(buffer, 0, count)
    }
    sha.digest()
}

internal class ExternalDraft(val source: EditSource, val scratch: File, private val initial: ByteArray) {
    fun hasChanges() = !initial.contentEquals(digest(scratch.inputStream()))
}
