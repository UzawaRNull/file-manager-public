package dev.filemanager.downloadprobe

import android.app.*
import android.content.*
import android.net.Uri
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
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
            wake.receiveAsFlow().collectLatest {
                delay(250)
                // Android can silently shed updates to existing notices during a burst.
                // Recheck published state with bounded backoff. A newer queue always wins.
                for(attempt in 0..3){
                    if(!runCatching { sync() }.getOrDefault(false) || attempt==3) break
                    delay(1000L shl attempt)
                }
            }
        }
    }
    fun update(){wake.trySend(Unit)}
    private fun action(kind:String,token:String="all"):PendingIntent {
        val intent=Intent(app,MainActivity::class.java).putExtra("key",app.actionKey())
            .setData(Uri.Builder().scheme("fm-locate").authority(kind).appendPath(token).build())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(app,0,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
    private fun sync():Boolean {
        val staged=app.catalog.queue()
        val entries=staged.filter{it.available}
        val deadline=app.catalog.deadline
        val alarm=app.getSystemService(AlarmManager::class.java)
        val expire=PendingIntent.getBroadcast(app,0,Intent(app,StageReceiver::class.java),PendingIntent.FLAG_IMMUTABLE)
        if(deadline>0)alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,deadline,expire) else alarm.cancel(expire)
        val visible=prefs.getBoolean("stageNotifications",true) && !prefs.getBoolean("dismissed",false) && manager.areNotificationsEnabled()
        val issued=if(visible)entries.mapNotNull { e->
            runCatching { "stage-"+app.catalog.documentId(e.id) to e }.getOrNull()
        } else emptyList()
        val tags=issued.map{it.first}.toSet()
        val active=manager.activeNotifications.filter { it.id in 3001..3003 }
        active.filter { it.id==3002 && it.tag !in tags }.forEach{manager.cancel(it.tag,it.id)}
        if(issued.isEmpty()){
            manager.cancel(3003)
            manager.cancel(3001)
            return false
        }
        var changed=false
        fun Notification.content()=listOf(
            extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        ) + actions.orEmpty().map { it.title.toString() }
        fun publish(tag:String?,id:Int,next:Notification) {
            val old=active.firstOrNull { it.tag==tag && it.id==id }?.notification
            // The tag already binds each row to its versioned token. A single valid
            // row plus invalid references can differ from a single row only in actions.
            if(old!=null && old.content()==next.content() &&
                (if(deadline>0) old.`when`==deadline else !old.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))) return
            manager.notify(tag,id,next)
            changed=true
        }
        val dismissed=PendingIntent.getBroadcast(app,1,Intent(app,StageReceiver::class.java).setAction("dismiss"),PendingIntent.FLAG_IMMUTABLE)
        fun base()=Notification.Builder(app,channel).setSmallIcon(R.drawable.ic_app).setGroup("staged_files")
            .setOnlyAlertOnce(true).setContentIntent(action("staging")).setDeleteIntent(dismissed)
            .apply {
                if(deadline>0){
                    setWhen(deadline);setUsesChronometer(true);setChronometerCountDown(true)
                    setTimeoutAfter((deadline-System.currentTimeMillis()).coerceAtLeast(1))
                } else setShowWhen(false)
            }
        // Android may hide the native summary (including all of its actions), even
        // when expanded. Keep it for grouping and put queue controls in the first
        // expandable child so that Clear and Share all remain reachable.
        publish(null,3001,base().setGroupSummary(true).setContentTitle("文件暂存区").build())
        publish(null,3003,base().setSortKey("0").setContentTitle("文件暂存区 · ${issued.size} 项")
            .setContentText(issued.joinToString("、"){it.second.name})
            .apply {
                // The all-token route asks before sharing a valid subset of a mixed queue.
                if(staged.size>1) addAction(Notification.Action.Builder(null,"全部分享",action("stagedshare")).build())
            }
            .addAction(Notification.Action.Builder(null,"清空",action("clear")).build()).build())
        // Android controls clipping and scrolling. Issue all valid references as native children.
        issued.forEach{(token,item)->
            publish(token,3002,base().setContentTitle(item.name)
                .addAction(Notification.Action.Builder(null,"打开文件目录",action("stagedlocate",token)).build())
                .addAction(Notification.Action.Builder(null,"分享",action("stagedshare",token)).build())
                .addAction(Notification.Action.Builder(null,"移除",action("remove",token)).build()).build())
        }
        return changed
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
