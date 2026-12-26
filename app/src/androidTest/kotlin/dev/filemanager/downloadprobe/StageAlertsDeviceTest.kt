package dev.filemanager.downloadprobe

import android.app.Notification
import android.app.NotificationManager
import android.net.Uri
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import java.io.File
import java.util.UUID

class StageAlertsDeviceTest : IsolatedDeviceTest() {
    @Test fun singleMultipleAndInvalidActions() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FmApplication
        val catalog=app.catalog
        val manager=app.getSystemService(NotificationManager::class.java)
        val prefs=app.getSharedPreferences("settings",0)
        val previous=prefs.all
        check(catalog.queue().isEmpty() && manager.areNotificationsEnabled())
        val root=File(app.filesDir,"workspace/notice-${UUID.randomUUID()}")
        check(root.mkdirs())
        val files=listOf("one","two").map { File(root,"$it.txt").apply { writeText(it) } }
        val ids=files.map { Uri.fromFile(it).toString() }
        fun Notification.labels()=actions.orEmpty().map { it.title.toString() }
        fun expect(count:Int, all:Boolean=false) {
            app.stageAlerts.update()
            val end=SystemClock.elapsedRealtime()+15000
            val actions=if(all) listOf("全部分享","清空") else listOf("清空")
            do {
                val notices=manager.activeNotifications.filter { it.notification.group=="staged_files" }
                val summary=notices.singleOrNull { it.id==3001 }?.notification
                val controls=notices.singleOrNull { it.id==3003 }?.notification
                val children=notices.filter { it.id==3002 }
                if(count==0 && notices.isEmpty()) return
                if(count>0 && children.size==count && summary!=null && controls!=null &&
                    summary.flags and Notification.FLAG_GROUP_SUMMARY != 0 && summary.labels().isEmpty() &&
                    controls.flags and Notification.FLAG_GROUP_SUMMARY == 0 && controls.labels()==actions &&
                    children.all { it.notification.labels()==listOf("打开文件目录","分享","移除") }) return
                SystemClock.sleep(100)
            } while(SystemClock.elapsedRealtime()<end)
            val seen=manager.activeNotifications.filter { it.id in 3001..3003 }.map { it.id to it.notification.labels() }
            error("Expected $count visible, share all=$all, actual actions=$seen")
        }
        try {
            prefs.edit().putBoolean("stageNotifications",true).remove("dismissed").commit()
            catalog.enqueue(ids.take(1))
            expect(1)
            catalog.enqueue(ids.drop(1))
            expect(2,true)
            catalog.removeQueue(ids.last())
            val deadline=catalog.deadline
            expect(1)
            check(catalog.deadline==deadline)
            catalog.enqueue(ids.drop(1))
            check(files.last().renameTo(File(root,"moved.txt")))
            expect(1,true)
            catalog.removeQueue(ids.first())
            expect(0)
            check(files.first().readText()=="one")
        } finally {
            ids.forEach { catalog.removeQueue(it) }
            val edit=prefs.edit()
            for(key in listOf("stageNotifications","dismissed")) {
                if(key in previous) edit.putBoolean(key,previous[key] as Boolean) else edit.remove(key)
            }
            edit.commit()
            check(root.deleteRecursively())
        }
    }
}
