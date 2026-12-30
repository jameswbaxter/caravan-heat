package caravan.heat.run

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.util.Log
import caravan.heat.ble.Radio
import caravan.heat.core.Action
import caravan.heat.core.Controller
import caravan.heat.core.HeaterStatus
import caravan.heat.core.Reading
import caravan.heat.core.Schedule
import caravan.heat.core.Settings
import caravan.heat.widget.HeatWidget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class View(
    val now: Long = 0, val settings: Settings = Settings(), val temp: Double? = null, val reading: Reading? = null, val readingAt: Long = 0,
    val heater: HeaterStatus? = null, val expectedOn: Boolean = false, val summary: String = "", val paused: Boolean = false,
    val busy: Boolean = false, val lockout: String? = null, val points: List<Point> = emptyList(), val events: List<Event> = emptyList(),
)

/** The one controller in this process. The service runs its cycles; the screens and widget send it actions. */
@SuppressLint("StaticFieldLeak") // Application context.
class Heat private constructor(private val context: Context) {
    private val store = Store(context)
    val radio = Radio(context)
    private val boot = System.currentTimeMillis()
    private var events = store.events()
    private var points = store.points(boot - HISTORY)
    private val controller = Controller(store.settings, store.memory, boot, ::log)
    private val state = MutableStateFlow(View())
    val view: StateFlow<View> = state
    val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile var visible = false
    private var unreachableSince = 0L
    private var warned = false

    init { publish() }

    private fun log(text: String) {
        val e = Event(System.currentTimeMillis(), text)
        Log.i("Heat", text)
        store.add(e)
        events = (listOf(e) + events).take(60)
    }

    /** True while there is a reason to keep the service alive. */
    val needed get() = visible || active(System.currentTimeMillis())

    /** True while the timing matters, so the phone's processor must stay awake. */
    fun active(now: Long) = synchronized(this) { controller.active(now) }

    fun woke() = synchronized(this) { controller.woke(System.currentTimeMillis()) }

    fun show() { visible = true; publish() }

    /** The app left the screen. Ends the current wait if that was the only reason to run. */
    fun hide() { visible = false; if (!needed) wake.trySend(Unit) }

    val settings get() = synchronized(this) { controller.settings }

    fun act(a: Action) {
        synchronized(this) { controller.act(System.currentTimeMillis(), a); store.memory = controller.memory }
        publish()
        kick()
    }

    /** Saves [s], or returns what's wrong with it. */
    fun change(s: Settings): String? {
        s.problem()?.let { return it }
        synchronized(this) { controller.change(s); store.settings = s; store.memory = controller.memory }
        publish()
        kick()
        return null
    }

    fun kick() {
        wake.trySend(Unit)
        HeatService.start(context)
    }

    suspend fun cycle() {
        val s = settings
        if (!s.hasDevices || !permitted(context)) { publish(); return }
        // A waiting command goes first: listening can take 25 seconds when the thermometer is quiet.
        val waiting = synchronized(this) { controller.memory.pending != null }
        val reading = if (waiting) null else guard { radio.thermometer(s.goveeAddr) }
        synchronized(this) {
            reading?.let { controller.observe(System.currentTimeMillis(), it) }
            controller.phoneLow = phoneLow(s.minPhonePercent)
        }
        var status = guard { radio.heater(s.heaterAddr, s.passkey) }
        val cmds = synchronized(this) {
            val now = System.currentTimeMillis()
            controller.observe(now, status)
            controller.decide(now).also { store.memory = controller.memory }
        }
        publish()
        if (cmds.isNotEmpty()) {
            status = guard { radio.heater(s.heaterAddr, s.passkey, cmds) }
            synchronized(this) { controller.observe(System.currentTimeMillis(), status); store.memory = controller.memory }
        }
        val now = System.currentTimeMillis()
        val p = Point(now, reading?.temp, status?.on)
        synchronized(this) {
            store.add(p, "${status?.step ?: ""},${status?.volts ?: ""},${status?.fault ?: ""},${reading?.humidity ?: ""}")
            points = points.filter { now - it.at < HISTORY } + p
        }
        publish()
        warn(now, status)
    }

    private suspend fun <T> guard(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Heat", "radio", e)
        null
    }

    private fun warn(now: Long, status: HeaterStatus?) = synchronized(this) {
        unreachableSince = if (status != null) 0 else if (unreachableSince == 0L) now else unreachableSince
        val lost = unreachableSince > 0 && now - unreachableSince > 5 * 60_000 && controller.memory.expected == true
        val problem = if (lost) "Can't reach the heater, and it was last seen running. Check it by hand." else controller.memory.lockout
        if (problem != null && !warned) Notices.alert(context, problem)
        if (problem == null && warned) Notices.clearAlert(context)
        warned = problem != null
    }

    private fun phoneLow(percent: Int): Boolean {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        return level in 0 until percent && i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0
    }

    fun publish() {
        state.value = synchronized(this) {
            val c = controller
            val now = System.currentTimeMillis()
            // The widget keeps showing this until the app wakes, so leave out a temperature that would go stale.
            val asleep = c.settings.enabled && !needed
            val next = Schedule.nextStart(c.settings.schedule, now)
            val summary = if (!asleep || c.memory.lockout != null) c.summary(now) else if (next == null) "Nothing scheduled"
                else "Asleep until ${SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date(next))}"
            View(now, c.settings, if (asleep) null else c.temp(now), c.reading, c.readingAt, c.heater, c.memory.expected == true, summary, c.paused && c.settings.enabled,
                c.memory.pending != null, c.memory.lockout, points, events)
        }
        HeatWidget.update(context, state.value)
    }

    companion object {
        private const val HISTORY = 7 * 86_400_000L
        @Volatile private var it: Heat? = null
        fun get(context: Context) = it ?: synchronized(this) { it ?: Heat(context.applicationContext).also { h -> it = h } }

        val PERMISSIONS = arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        fun permitted(c: Context) = PERMISSIONS.all { p -> c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED }
    }
}
