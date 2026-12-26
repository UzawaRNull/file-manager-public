package dev.filemanager.downloadprobe.ui

import android.app.NotificationManager
import android.content.Intent
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.filemanager.downloadprobe.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val UiController.monitorSummary: String get() = when {
    !monitoring -> "已关闭"
    allFilesGranted -> (if (light) "轻量监测" else "实时监测") + " · 自动识别下载"
    roots.any { app.repo.internal(it.id) } -> "已开启 · 下载识别受限"
    else -> "已开启 · 待授权"
}

@Composable
private fun RowScope.Description(title: String, detail: String = "") {
    Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        if (detail.isNotBlank()) Text(detail, fontSize = 13.sp, color = Palette.Muted, lineHeight = 19.sp)
    }
}

@Composable
private fun Note(text: String) {
    Text(text, Modifier.padding(16.dp), color = Palette.Muted, fontSize = 14.sp, lineHeight = 20.sp)
}

@Composable
private fun ChannelsRow(ui: UiController) {
    ActionRow(Glyph.Notification, "通知渠道", if (ui.notificationsGranted)
        "管理监测状态、下载完成和暂存通知" else "未允许通知 · 前往系统设置") {
        ui.channelParent = ui.setting
        ui.navigatingBack = false
        ui.setting = "通知渠道"
    }
}

@Composable
internal fun DownloadSettings(ui: UiController, all: () -> Unit) {
    val pending = !ui.allFilesGranted && ui.roots.none { ui.app.repo.internal(it.id) }
    val error by MonitorService.errorMessage.collectAsState()
    val status = when {
        !ui.monitoring -> "已关闭，保留已有通知和暂存"
        pending -> "待授权 · 暂时无法识别下载"
        error != null -> error.orEmpty()
        !ui.allFilesGranted -> "仅识别系统允许访问的下载"
        else -> "自动识别内部存储中的下载"
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag("monitor-switch")
        .toggleable(ui.monitoring, role = Role.Switch) { enabled ->
            ui.monitoring = enabled
            if (enabled) {
                ui.prefs.edit().putBoolean("monitoring", true).apply()
                ui.resumeMonitor()
            } else MonitorService.stop(ui.app)
        }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Symbol("\uF090", color = Palette.Blue, size = 24)
        Spacer(Modifier.width(16.dp))
        Description("下载监测", status)
        Switch(ui.monitoring, null)
    }
    if (pending && ui.monitoring) {
        Note("允许访问文件后，自动识别可见的下载。")
        Primary("前往授权", Modifier.fillMaxWidth().padding(horizontal = 16.dp), onClick = all)
        return
    }
    Section("监测方式")
    for (light in listOf(false, true)) {
        val selected = ui.light == light
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .selectable(selected, role = Role.RadioButton) {
                if (!selected) {
                    ui.light = light
                    ui.prefs.edit().putBoolean("light", light).apply()
                    if (ui.monitoring) ui.resumeMonitor()
                }
            }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (light) Description("轻量监测", "无常驻通知，提醒可能延迟或遗漏")
            else Description("实时监测", "静默显示监测状态，及时提醒")
            RadioButton(selected, null)
        }
    }
    Section("下载通知")
    ActionRow("\uE152", "通知类型", "按文件类型选择提醒") {
        ui.navigatingBack = false
        ui.setting = "通知类型"
    }
    ChannelsRow(ui)
    Note(if (ui.monitoring) "仅提醒系统媒体索引中可访问、已确认的下载。\n未收到提醒时，可在最近文件中查找。"
        else "重新开启后，只提醒新下载的文件。\n关闭期间的文件仍可在最近文件中查找。")
}

@Composable
internal fun NotificationTypes(ui: UiController) {
    var muted by remember { mutableStateOf(ui.prefs.getStringSet("muted_types", emptySet()).orEmpty().toSet()) }
    Note("只影响下载提醒，最近文件仍正常显示。")
    for (type in Discovery.categories + "其他") {
        val enabled = type !in muted
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(enabled, role = Role.Switch) {
            muted = if (it) muted - type else muted + type
            ui.prefs.edit().putStringSet("muted_types", muted).apply()
        }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Description(if (type == "其他") "其他文件" else type)
            Switch(enabled, null)
        }
    }
}

@Composable
internal fun PermissionSettings(ui: UiController, all: () -> Unit, tree: () -> Unit, notify: () -> Unit) {
    val context = LocalContext.current
    fun systemNotifications() = context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    when (ui.setting) {
        "权限管理" -> {
            ActionRow("\uE32A", "所有文件访问", if (ui.allFilesGranted) "已允许" else "未允许", onClick = all)
            val count = ui.roots.count { it.id.startsWith("content:") }
            ActionRow(Glyph.Folder, "指定文件夹", if (count == 0) "尚未授权文件夹" else "$count 个文件夹 · 用于文件管理") {
                ui.navigatingBack = false
                ui.setting = "指定文件夹"
            }
            ActionRow(Glyph.Notification, "通知权限", if (ui.notificationsGranted) "已允许" else "未允许") {
                if (ui.notificationsGranted) systemNotifications()
                else { ui.navigatingBack = false; ui.setting = "通知权限" }
            }
            ChannelsRow(ui)
        }
        "指定文件夹" -> {
            val grants = remember(ui.permissionRevision, ui.roots) {
                context.contentResolver.persistedUriPermissions.filter { it.isReadPermission && DocumentsContract.isTreeUri(it.uri) }
            }
            for (grant in grants) {
                val treeId = DocumentsContract.getTreeDocumentId(grant.uri)
                val root = DocumentsContract.buildDocumentUriUsingTree(grant.uri, treeId).toString()
                val label = ui.roots.find { it.id == root }?.name ?: treeId
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Description(label, if (grant.isWritePermission) "读写" else "只读")
                    GlyphButton(Glyph.Close, "撤销授权 $label") {
                        ui.ask = "撤销此文件夹的授权？" to {
                            ui.runIo {
                                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                    (if (grant.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                                context.contentResolver.releasePersistableUriPermission(grant.uri, flags)
                                ui.app.index.foreground()
                                withContext(Dispatchers.Main) { ui.readPermissions(); ui.resumeMonitor() }
                            }
                        }
                    }
                }
            }
            ActionRow(Glyph.Add, "授权新文件夹", onClick = tree)
        }
        "通知权限" -> {
            LaunchedEffect(ui.notificationsGranted) { if (ui.notificationsGranted) ui.back() }
            ActionRow(Glyph.Notification, "通知权限", "未允许 · 不显示下载完成提醒", onClick = notify)
            Note("系统允许时仍会监测，可在最近文件中查找。")
            Primary("前往系统设置", Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { systemNotifications() }
        }
        "通知渠道" -> {
            val manager = context.getSystemService(NotificationManager::class.java)
            val channels = remember(ui.permissionRevision) {
                MonitorService.ensureChannels(context)
                manager.notificationChannels.associateBy { it.id }
            }
            if (!ui.notificationsGranted) {
                ActionRow(Glyph.Notification, "通知权限", "未允许 · 前往系统设置") { systemNotifications() }
            }
            for ((id, label, normal) in listOf(
                Triple(MonitorService.MONITOR_CHANNEL, "监测状态", "静默 · 在系统中调整可见性"),
                Triple(DownloadAlerts.CHANNEL, "下载完成", "静默，无振动"),
                Triple("staging", "文件暂存区", "已开启"),
                Triple("file_tasks", "后台文件任务", "静默通知")
            )) {
                val channel = channels[id]
                val detail = when {
                    !ui.notificationsGranted -> "通知权限未允许"
                    channel == null -> "首次使用后可设置"
                    channel.importance == NotificationManager.IMPORTANCE_NONE -> "已关闭"
                    channel.importance >= NotificationManager.IMPORTANCE_DEFAULT -> "已开启"
                    else -> normal
                }
                ActionRow(Glyph.Notification, label, detail) {
                    if (channel == null || !ui.notificationsGranted) systemNotifications()
                    else context.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).putExtra(Settings.EXTRA_CHANNEL_ID, id))
                }
            }
        }
    }
}
