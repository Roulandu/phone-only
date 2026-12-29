package com.phoneonly

import android.app.*
import android.content.Intent
import android.os.IBinder

class AgentForegroundService : Service() {
    override fun onBind(intent: Intent): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("local","本地推理",NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this,1,Intent(this,javaClass).setAction("stop"),PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this,"local").setSmallIcon(R.drawable.ic_inference)
            .setContentTitle("正在设备上生成").setContentIntent(open)
            .addAction(Notification.Action.Builder(null,"停止",stop).build()).build()
        startForeground(42,notification)
        if (intent?.action == "stop") {
            LocalRun.stop()
            stopSelf()
        }
        return START_NOT_STICKY
    }
}
