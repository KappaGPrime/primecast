package com.kappagprime.primebroadcaster

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat

// Tiene viva la diretta dal telefono anche con lo schermo spento o l'app in secondo piano.
class LiveService : Service() {
    companion object {
        private const val CHANNEL = "live"
        private const val NOTIFICATION_ID = 2
        private const val ACTION_STOP = "stop"

        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"

        // projection: permesso di Android per prendere i suoni degli overlay (facoltativo)
        fun start(context: Context, code: Int = 0, projection: Intent? = null) {
            val i = Intent(context, LiveService::class.java)
            if (projection != null) i.putExtra(EXTRA_CODE, code).putExtra(EXTRA_DATA, projection)
            ContextCompat.startForegroundService(context, i)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LiveService::class.java))
        }
    }

    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("WakelockTimeout")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Live.stopLive()
            stopSelf()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, L.t("Diretta dal telefono"), NotificationManager.IMPORTANCE_LOW))
        }
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or (if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0) or
            (if (data != null || Live.hasProjection) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0)
        try {
            startForeground(NOTIFICATION_ID, notification(), type)
        } catch (e: Exception) {
            Live.error = L.t("Android non ha permesso di avviare la diretta: ${e.message}")
            Live.stopLive()
            stopSelf()
            return START_NOT_STICKY
        }
        if (data != null) {
            try {
                val mp = getSystemService(android.media.projection.MediaProjectionManager::class.java)
                    .getMediaProjection(intent.getIntExtra(EXTRA_CODE, 0), data)
                if (mp != null) {
                    mp.registerCallback(object : android.media.projection.MediaProjection.Callback() {
                        override fun onStop() { Live.projectionStopped(mp) }
                    }, null)
                    Live.setProjection(mp)
                }
            } catch (e: Exception) {
                android.util.Log.w("PB-LiveService", "suoni degli overlay: ${e.message}")
            }
        }
        if (wifiLock == null) {
            wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "PrimeBroadcaster:live").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PrimeBroadcaster:live").apply {
                    setReferenceCounted(false)
                    acquire()
                }
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 3, Intent(this, LiveService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(if (Live.phase == Live.Phase.PREVIEW) L.t("Prime Broadcaster: cattura dello schermo") else L.t("In diretta su ${Auth.platformLabel}"))
            .setContentText(L.t("Prime Broadcaster"))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, L.t("Termina la diretta"), stop).build())
            .build()
    }

    override fun onDestroy() {
        wifiLock?.release()
        wakeLock?.release()
        wifiLock = null
        wakeLock = null
        super.onDestroy()
    }
}
