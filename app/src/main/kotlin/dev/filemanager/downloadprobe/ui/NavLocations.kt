package dev.filemanager.downloadprobe.ui

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.filemanager.downloadprobe.FileEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** A location picker chooses a directory. Only the drawer edits aliases and favorite order. */
@Composable internal fun LocationChoices(
    ui: UiController,
    grant: () -> Unit,
    writable: Boolean = false,
    pick: (FileEntry) -> Unit
) {
    val ids = ui.favorites
    val favorites by produceState<Map<String, FileEntry?>>(emptyMap(), ids, ui.roots) {
        value = withContext(Dispatchers.IO) {
            ids.associateWith { id ->
                runCatching { ui.app.repo.stat(id)?.takeIf { it.isDirectory } }.getOrNull()
            }
        }
    }
    val labels = remember(ids, favorites) {
        ids.associateWith { id ->
            ui.prefs.getString("alias:$id", null) ?: favorites[id]?.name ?: shortPath(id)
        }
    }
    val duplicated = remember(labels) { labels.values.groupingBy { it }.eachCount() }
    Column {
        Section("收藏夹")
        if (ids.isEmpty()) Text("暂无收藏", Modifier.padding(16.dp), fontSize = 14.sp, color = Palette.Muted)
        ids.forEach { id ->
            val entry = favorites[id]
            val label = labels.getValue(id)
            val detail = when {
                id !in favorites -> "正在检查"
                entry == null -> "不可用"
                writable && !entry.canWrite -> "只读"
                duplicated.getValue(label) > 1 -> shortPath(id)
                else -> ""
            }
            Box(Modifier.testTag("transfer-$id")) {
                ActionRow("\uE838", label, detail, enabled = entry != null) { entry?.let(pick) }
            }
        }
        Section("存储设备")
        ui.roots.forEach { root ->
            val detail by produceState("", root) {
                value = withContext(Dispatchers.IO) {
                    val volume = Uri.parse(root.id)
                    val capacity = if (volume.scheme == "file") volume.path?.let { path ->
                        val storage = File(path)
                        val total = storage.totalSpace
                        if (total > 0) "已用 ${fileSize(total - storage.usableSpace)}，共 ${fileSize(total)}" else null
                    } else null
                    listOfNotNull(capacity, if (!root.canWrite) "只读" else null)
                        .joinToString(" · ").ifEmpty { "可读写" }
                }
            }
            Box(Modifier.testTag("transfer-${root.id}")) {
                ActionRow(if (root.name == "手机存储") "\uE324" else Glyph.Storage, root.name, detail) { pick(root) }
            }
        }
        ActionRow(Glyph.Add, "仅授权指定文件夹", onClick = grant)
    }
}
