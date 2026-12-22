package dev.filemanager.downloadprobe

data class FileEntry(
    val id: String, val name: String, val parentId: String?, val mime: String,
    val size: Long, val modified: Long, val isDirectory: Boolean, val canWrite: Boolean,
    val arrival: Long = modified, val source: String = ""
)
data class DeliveryEntry(
    val id: String, val name: String, val time: Long, val available: Boolean, val source: String = ""
)
data class WorkspaceStats(val folders: Int, val files: Int, val bytes: Long)
enum class TaskKind { COPY, MOVE, TRASH, DELETE, RESTORE, ZIP, UNZIP, RENAME_BATCH }
enum class TaskStatus { QUEUED, RUNNING, WAITING_CONFLICT, COMPLETED, PARTIAL, FAILED, CANCELLED, INTERRUPTED }
enum class ConflictChoice { KEEP_BOTH, SKIP, REPLACE, MERGE }
data class FileTask(
    val id: String, val kind: TaskKind, val sources: List<String>, val destination: String? = null,
    val names: Map<String, String> = emptyMap(), val status: TaskStatus = TaskStatus.QUEUED,
    val completed: Int = 0, val total: Int = sources.size, val bytesDone: Long = 0,
    val bytesTotal: Long = 0, val message: String = "", val isWorkspaceExport: Boolean = false
)
data class TaskConflict(val taskId: String, val sourceName: String, val targetName: String, val kind:String, val external:Boolean, val source:FileEntry?, val target:FileEntry, val canReplace:Boolean)
data class TrashEntry(
    val id: String, val originalId: String, val originalParentId: String,
    val name: String, val size: Long, val deletedAt: Long
)
