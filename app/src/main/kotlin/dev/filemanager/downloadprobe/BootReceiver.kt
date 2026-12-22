package dev.filemanager.downloadprobe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.util.Log

/** Restore the user's enabled monitoring choice only after credential-protected storage is unlocked. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_USER_UNLOCKED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return
        (context.applicationContext as FmApplication).stageAlerts.update()
        if (!context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("monitoring", false)) return
        try { MonitorService.start(context) }
        catch (error: RuntimeException) { Log.w("DownloadMonitor", "boot_resume_denied: ${error.javaClass.simpleName}") }
    }
}
