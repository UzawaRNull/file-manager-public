package dev.filemanager.downloadprobe

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Group only active notices. Manually dismissed files must never be resurrected by a later download. */
internal class DownloadAlerts(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    private fun action(command: String, token: String, id: String = ""): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setData(Uri.Builder().scheme("fm-locate").authority(command).appendPath(token).build())
            .putExtra("key",context.actionKey()).putExtra("locate_id", id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun active() = manager.activeNotifications.filter { it.id == CHILD && it.tag != null }
    fun tokens() = active().map { it.tag!! }
    fun dismiss(tokens: Collection<String>) {
        tokens.forEach { manager.cancel(it, CHILD) }
        regroup(active().filterNot { it.tag in tokens }.map { it.tag!! to it.notification })
    }

    fun post(file: FileEntry, token: String, time: Long, copy: Boolean) {
        if (!manager.areNotificationsEnabled()) return
        val others = active().filter {
            val same = it.notification.extras.getString("path") == file.id
            if (same && it.tag != token) manager.cancel(it.tag, CHILD)
            !same && it.tag != token
        }.map { it.tag!! to it.notification }
        val notice = Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_app)
            .setContentTitle(file.name).setContentText(if (copy) "副本已保存 · 打开文件目录" else "下载完成 · 打开文件目录")
            .setContentIntent(action("file", token, file.id)).setWhen(time).setOnlyAlertOnce(true)
            .addExtras(android.os.Bundle().apply { putString("path", file.id) })
            .addAction(Notification.Action.Builder(null, "暂存", action("stage", token)).build())
            .addAction(Notification.Action.Builder(null, "分享", action("share", token)).build())
            .build()
        regroup(others + (token to notice), token)
    }

    private fun regroup(rows: List<Pair<String, Notification>>, force: String? = null) {
        val group = if (rows.size > 1) "downloads" else null
        if (group == null) manager.cancel(SUMMARY)
        rows.forEach { (token, notice) ->
            if (notice.group != group || force == token)
                manager.notify(token, CHILD, Notification.Builder.recoverBuilder(context, notice).setGroup(group).build())
        }
        if (group != null) manager.notify(SUMMARY, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_app).setContentTitle("已下载 ${rows.size} 个文件")
            .setContentText("查看最近文件").setContentIntent(action("downloads", "all"))
            .setGroup(group).setGroupSummary(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "全部暂存", action("stage", "all")).build())
            .addAction(Notification.Action.Builder(null, "全部分享", action("share", "all")).build()).build())
    }
    companion object {
        // Existing high-importance channels cannot be downgraded by changing the builder.
        const val CHANNEL = "download_silent_v2"
        private const val CHILD = 1002
        private const val SUMMARY = 1003
    }
}
