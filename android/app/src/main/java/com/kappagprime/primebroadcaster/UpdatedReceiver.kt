package com.kappagprime.primebroadcaster

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

// Android ha appena installato la versione nuova (e chiuso quella vecchia): si prova a riaprire l'app da sola.
// Se Android non lo permette (succede quando l'app non è in primo piano), resta un avviso da toccare per aprirla.
class UpdatedReceiver : BroadcastReceiver() {
    companion object {
        private const val CHANNEL = "aggiornamenti"
        private const val ID = 4711

        fun clearNotice(context: Context) {
            try { context.getSystemService(NotificationManager::class.java).cancel(ID) } catch (_: Exception) {}
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = context.getSharedPreferences("updater", Context.MODE_PRIVATE)
        // solo se l'aggiornamento è partito dall'app da poco (non per un'installazione fatta a mano dal browser)
        if (System.currentTimeMillis() - prefs.getLong("install_at", 0L) > 15 * 60_000L) return
        val open = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        try {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null)
                nm.createNotificationChannel(NotificationChannel(CHANNEL, L.t("Aggiornamenti"), NotificationManager.IMPORTANCE_HIGH))
            val pi = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify(ID, NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(L.t("Prime Broadcaster aggiornata"))
                .setContentText(L.t("Tocca per aprire la versione nuova."))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build())
        } catch (_: Exception) {}
        try { context.startActivity(open) } catch (_: Exception) {}
    }
}
