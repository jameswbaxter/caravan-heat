package caravan.heat.run

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.PowerManager
import android.util.Log
import caravan.heat.core.Action
import caravan.heat.core.Schedule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Runs the control cycles as a foreground service, so Android keeps it going with the screen off. */
class HeatService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var lock: PowerManager.WakeLock
    private var running = false          // main thread only, like lastId
    private var lastId = 0

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "caravan.heat:control")
        lock.setReferenceCounted(false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        val heat = Heat.get(this)
        lastId = id
        try {
            startForeground(Notices.RUNNING, Notices.running(this, heat.view.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: Exception) {            // for example, Bluetooth permission was taken away
            Log.e("HeatService", "can't run in the foreground", e)
            if (heat.settings.enabled) Notices.alert(this, "Heat control stopped. Open the app to start it again.")
            watchdog(this, heat, retry = false)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            heat.woke()
            lock.acquire(15 * 60_000L)      // before returning, or the phone could doze off again after the alarm
            scope.launch { loop(heat) }
        }
        return START_STICKY
    }

    private suspend fun loop(heat: Heat) {
        while (heat.needed) {
            // Held through each cycle, and between cycles while the timing matters. The timeout is a backstop.
            lock.acquire(15 * 60_000L)
            val began = System.currentTimeMillis()
            watchdog(this, heat)
            heat.cycle()
            getSystemService(android.app.NotificationManager::class.java).notify(Notices.RUNNING, Notices.running(this, heat.view.value))
            if (!heat.active(System.currentTimeMillis())) lock.release()
            val gap = if (heat.view.value.busy) 5_000L else heat.settings.pollS * 1000L
            // Don't wait past the end of the period: that is when the heater goes off and the app goes to sleep.
            val next = minOf(began + gap, Schedule.end(heat.settings.schedule, began) ?: Long.MAX_VALUE)
            withTimeoutOrNull((next - System.currentTimeMillis()).coerceAtLeast(1_000)) { heat.wake.receive() }
        }
        if (lock.isHeld) lock.release()
        withContext(Dispatchers.Main) {
            if (heat.needed) {              // something arrived while stopping
                scope.launch { loop(heat) }
                return@withContext
            }
            running = false
            watchdog(this@HeatService, heat)
            heat.publish()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(lastId)                // does nothing if another start is already on its way
        }
    }

    override fun onDestroy() {
        scope.cancel()
        if (lock.isHeld) lock.release()
    }

    companion object {
        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, HeatService::class.java))
            } catch (e: Exception) {
                Log.e("HeatService", "can't start", e)
                if (Heat.get(context).settings.enabled) Notices.alert(context, "Heat control isn't running. Open the app to start it again.")
            }
        }

        /** Sets the one alarm: the next scheduled start, or sooner while running, in case Android kills the service. */
        fun watchdog(context: Context, heat: Heat, retry: Boolean = heat.active(System.currentTimeMillis())) {
            val alarms = context.getSystemService(AlarmManager::class.java)
            val pi = PendingIntent.getBroadcast(context, 1, Intent(context, WakeReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            if (!heat.settings.enabled) return alarms.cancel(pi)
            val now = System.currentTimeMillis()
            val at = listOfNotNull(if (retry) now + 10 * 60_000L else null, Schedule.nextStart(heat.settings.schedule, now)).minOrNull()
                ?: return alarms.cancel(pi)
            if (alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }
}

/** Alarms, phone restart, app updates and clock changes all lead here. */
class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val heat = Heat.get(context)
        if (heat.needed) heat.kick() else HeatService.watchdog(context, heat)
    }
}

/** The "Turn off" button on the notification and widget. Turning on always goes through the app. */
class OffReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Heat.get(context).act(Action.OFF)
}
