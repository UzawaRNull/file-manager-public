package dev.filemanager.downloadprobe

import android.app.*
import android.content.*
import android.net.Uri
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.util.UUID

internal fun Context.actionKey():String = synchronized(FmApplication::class.java){
    val prefs=getSharedPreferences("actions",0)
    prefs.getString("key",null) ?: UUID.randomUUID().toString().also{prefs.edit().putString("key",it).apply()}
}

internal class StageAlerts(private val app:FmApplication) {
    private val prefs=app.getSharedPreferences("settings",0)
    private val manager=app.getSystemService(NotificationManager::class.java)
    private val wake=Channel<Unit>(Channel.CONFLATED)
    private val channel="staging"
    init {
        CoroutineScope(Dispatchers.IO+SupervisorJob()).launch {
            manager.createNotificationChannel(NotificationChannel(channel,"文件暂存区",NotificationManager.IMPORTANCE_LOW))
            for(event in wake){delay(250);runCatching{sync()}}
        }
    }
    fun update(){wake.trySend(Unit)}
    private fun action(kind:String,token:String="all"):PendingIntent {
        val intent=Intent(app,MainActivity::class.java).putExtra("key",app.actionKey())
            .setData(Uri.Builder().scheme("fm-locate").authority(kind).appendPath(token).build())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(app,0,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
    private fun sync(){
        val entries=app.catalog.queue().filter{it.available}
        val deadline=app.catalog.deadline
        val alarm=app.getSystemService(AlarmManager::class.java)
        val expire=PendingIntent.getBroadcast(app,0,Intent(app,StageReceiver::class.java),PendingIntent.FLAG_IMMUTABLE)
        if(deadline>0)alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,deadline,expire) else alarm.cancel(expire)
        val visible=prefs.getBoolean("stageNotifications",true) && !prefs.getBoolean("dismissed",false) && manager.areNotificationsEnabled()
        val issued=if(visible)entries.mapNotNull { e->
            runCatching { "stage-"+app.catalog.documentId(e.id) to e }.getOrNull()
        } else emptyList()
        val tags=issued.map{it.first}.toSet()
        manager.activeNotifications.filter { it.id==3002 && it.tag !in tags }.forEach{manager.cancel(it.tag,it.id)}
        if(issued.isEmpty()){manager.cancel(3001);return}
        val dismissed=PendingIntent.getBroadcast(app,1,Intent(app,StageReceiver::class.java).setAction("dismiss"),PendingIntent.FLAG_IMMUTABLE)
        fun base()=Notification.Builder(app,channel).setSmallIcon(R.drawable.ic_app).setGroup("staged_files")
            .setOnlyAlertOnce(true).setContentIntent(action("staging")).setDeleteIntent(dismissed)
            .apply {
                if(deadline>0){
                    setWhen(deadline);setUsesChronometer(true);setChronometerCountDown(true)
                    setTimeoutAfter((deadline-System.currentTimeMillis()).coerceAtLeast(1))
                } else setShowWhen(false)
            }
        // Android controls clipping and scrolling. Issue all valid references as native children.
        issued.forEach{(token,item)->
            manager.notify(token,3002,base().setContentTitle(item.name)
                .addAction(Notification.Action.Builder(null,"打开文件目录",action("stagedlocate",token)).build())
                .addAction(Notification.Action.Builder(null,"分享",action("stagedshare",token)).build())
                .addAction(Notification.Action.Builder(null,"移除",action("remove",token)).build()).build())
        }
        manager.notify(3001,base().setGroupSummary(true).setContentTitle("文件暂存区 · ${issued.size} 项")
            .setContentText(issued.joinToString("、"){it.second.name})
            .addAction(Notification.Action.Builder(null,"全部分享",action("stagedshare")).build())
            .addAction(Notification.Action.Builder(null,"清空",action("clear")).build()).build())
    }
}
class StageReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        if(intent.action=="dismiss")context.getSharedPreferences("settings",0).edit().putBoolean("dismissed",true).apply()
        val result=goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try{(context.applicationContext as FmApplication).stageAlerts.update();delay(1000)}
            finally{result.finish()}
        }
    }
}
