package caravan.heat.run

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import caravan.heat.R
import caravan.heat.ui.MainActivity

object Notices {
    const val RUNNING = 1
    private const val ALERT = 2

    private fun manager(c: Context) = c.getSystemService(NotificationManager::class.java).also {
        it.createNotificationChannel(NotificationChannel("running", "Heat control running", NotificationManager.IMPORTANCE_LOW))
        it.createNotificationChannel(NotificationChannel("alerts", "Heater problems", NotificationManager.IMPORTANCE_HIGH))
    }

    fun open(c: Context): PendingIntent =
        PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    fun off(c: Context): PendingIntent =
        PendingIntent.getBroadcast(c, 2, Intent(c, OffReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)

    fun running(c: Context, v: View): Notification {
        manager(c)
        val b = Notification.Builder(c, "running").setSmallIcon(R.drawable.ic_flame).setOngoing(true).setOnlyAlertOnce(true)
            .setContentTitle(listOfNotNull(v.temp?.let { "$it°" }, if (v.expectedOn) "heater on" else "heater off").joinToString(", "))
            .setContentText(v.summary).setContentIntent(open(c)).setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (v.expectedOn) b.addAction(Notification.Action.Builder(null, "Turn off", off(c)).build())
        return b.build()
    }

    fun alert(c: Context, text: String) = manager(c).notify(
        ALERT, Notification.Builder(c, "alerts").setSmallIcon(R.drawable.ic_flame).setContentTitle("Caravan Heat").setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open(c)).build(),
    )

    fun clearAlert(c: Context) = manager(c).cancel(ALERT)
}
