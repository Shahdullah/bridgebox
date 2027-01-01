package com.bridgebox

import android.app.*
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.IBinder

/** Keeps sending and receiving alive while another app is open. */
class Keep : Service() {
    private var lock: WifiManager.WifiLock? = null
    override fun onBind(i: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("keep", "Transfers", NotificationManager.IMPORTANCE_LOW))
        runCatching { startForeground(1, Notification.Builder(this, "keep").setSmallIcon(R.drawable.icon_fg)
            .setContentTitle("Bridgebox is ready").setContentText("Sending and receiving on Wi-Fi").build()) }
        Prefs.load(this)
        Peers.start(this)
        if (lock == null) lock = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "bridgebox").apply { acquire() }
        return START_STICKY
    }

    override fun onDestroy() { lock?.release() }
}
