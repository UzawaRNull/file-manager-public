package dev.filemanager.downloadprobe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** FILE-05: bounded user-initiated file work, distinct from ongoing directory monitoring. */
class TaskService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as FmApplication
    private val manager get() = getSystemService(NotificationManager::class.java)
    private var observing = false
    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(NotificationChannel("task_results","文件任务完成",NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "后台文件任务", NotificationManager.IMPORTANCE_LOW))
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val starting = notification(emptyList())
        startForeground(ID, starting, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (intent?.action == CANCEL) intent.getStringExtra("task_id")?.let { app.operations.cancel(it) }
        if (!observing) {
            observing = true
            scope.launch {
                var running:String?=null
                app.operations.tasks.collectLatest { tasks ->
                    val active = tasks.filter { it.status in ACTIVE }
                    if (active.isEmpty()) {
                        val finished=tasks.firstOrNull{it.id==running && it.status==TaskStatus.COMPLETED}
                        if(finished!=null && !app.visible)complete(finished)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        manager.cancel(ID)
                        stopSelf()
                    }
                    else {running=active.first().id; manager.notify(ID, notification(active))}
                }
            }
        }
        return START_NOT_STICKY
    }
    private fun complete(task:FileTask){
        val output=app.operations.latestOutput(task.id)
        val intent=Intent(this,MainActivity::class.java).putExtra("key",actionKey())
        if(output!=null)intent.putExtra("locate_id",output)
        val open=PendingIntent.getActivity(this,task.id.hashCode(),intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val size=if(task.bytesTotal>0)" · "+android.text.format.Formatter.formatFileSize(this,task.bytesTotal) else ""
        val text="${task.completed} 项$size"+if(output!=null)" · 查看位置" else ""
        val title = when {
            task.isWorkspaceExport -> "工作区导出完成"
            task.kind == TaskKind.COPY && app.repo.isWorkspace(task.destination) && task.sources.none(app.repo::isWorkspace) -> "导入工作区完成"
            else -> dev.filemanager.downloadprobe.ui.taskLabel(task.kind) + "已完成"
        }
        manager.notify(task.id,2002,Notification.Builder(this,"task_results").setSmallIcon(R.drawable.ic_app)
            .setContentTitle(title).setContentText(text).setGroup("finished_operations").setAutoCancel(true)
            .setOnlyAlertOnce(true).setContentIntent(open).build())
    }
    private fun notification(tasks: List<FileTask>): Notification {
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java).putExtra("open_tasks", true), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val first = tasks.firstOrNull()
        val title = if (first?.status == TaskStatus.WAITING_CONFLICT) "文件名冲突 · 等待处理" else "文件任务正在处理"
        val text = first?.let { "${it.completed} / ${it.total} 项 · ${it.message}" } ?: "正在准备任务"
        val builder = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_app).setContentTitle(title)
            // Keep short transfers out of Android's automatic silent group, whose summary can
            // outlive the service and keep reporting an obsolete progress channel.
            .setGroup("operation_progress").setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentText(text).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
        if (first != null) {
            val progress = if (first.bytesTotal > 0) ((first.bytesDone.toDouble() / first.bytesTotal) * 100).toInt().coerceIn(0, 100) else 0
            builder.setProgress(100, progress, first.bytesTotal <= 0)
        }
        return builder.build()
    }
    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15 dataSync time budgets also apply to local file processing. Stop promptly;
        // retain completed files and let the user retry unfinished entries through OperationEngine.
        app.operations.tasks.value.filter { it.status in ACTIVE }.forEach { app.operations.cancel(it.id) }
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    companion object {
        private const val CHANNEL = "file_tasks"
        private const val ID = 2001
        private const val CANCEL = "dev.filemanager.downloadprobe.CANCEL_TASK"
        private val ACTIVE = setOf(TaskStatus.QUEUED, TaskStatus.RUNNING, TaskStatus.WAITING_CONFLICT)
        fun start(context: Context) { context.startForegroundService(Intent(context, TaskService::class.java)) }
    }
}
