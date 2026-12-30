package caravan.heat.core

import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

enum class Action { ON, OFF, RESUME, CLEAR }

data class Pending(val on: Boolean, val auto: Boolean, val tries: Int = 0)

/** Everything that must survive the process being killed. Times are epoch milliseconds, 0 = unknown. */
data class Memory(
    val expected: Boolean? = null,
    val auto: Boolean = false,
    val pending: Pending? = null,
    val pausedAt: Long = 0,
    val lockout: String? = null,
    val onSince: Long = 0,
    val offSince: Long = 0,
    val heatingSeen: Boolean = false,
    val lowestVolts: Double = 0.0,
    val levelTodo: Boolean = false,
) {
    fun toJson() = JSONObject().apply {
        expected?.let { put("expected", it) }
        put("auto", auto); put("pausedAt", pausedAt); put("onSince", onSince); put("offSince", offSince)
        put("heatingSeen", heatingSeen); put("lowestVolts", lowestVolts); put("levelTodo", levelTodo)
        lockout?.let { put("lockout", it) }
        pending?.let { put("pending", JSONObject().put("on", it.on).put("auto", it.auto).put("tries", it.tries)) }
    }.toString()

    companion object {
        fun fromJson(text: String): Memory {
            val j = JSONObject(text)
            return Memory(
                if (j.has("expected")) j.getBoolean("expected") else null, j.optBoolean("auto"),
                j.optJSONObject("pending")?.let { Pending(it.getBoolean("on"), it.getBoolean("auto"), it.getInt("tries")) },
                j.optLong("pausedAt"), if (j.has("lockout")) j.getString("lockout") else null,
                j.optLong("onSince"), j.optLong("offSince"), j.optBoolean("heatingSeen"),
                j.optDouble("lowestVolts", 0.0), j.optBoolean("levelTodo"),
            )
        }
    }
}

/** The control rules. No Android, Bluetooth or clock in here: callers pass in readings and the time. */
class Controller(settings: Settings, var memory: Memory = Memory(), private var began: Long, private val log: (String) -> Unit = {}) {
    var settings = settings
        private set
    private var temps = listOf<Pair<Long, Double>>()
    var reading: Reading? = null
        private set
    var readingAt = 0L
        private set

    /** Last status, or null while the heater can't be reached. */
    var heater: HeaterStatus? = null
        private set
    var heaterAt = 0L
        private set
    var phoneLow = false

    private val minute = 60_000L

    /** True while there is something to control. Outside the schedule with the heater off, the app can sleep. */
    fun active(now: Long) = memory.pending != null ||
        settings.enabled && (memory.expected == true || Schedule.end(settings.schedule, now) != null)

    /** Cycles are starting again after a sleep, so the thermometer gets its full grace time. */
    fun woke(now: Long) { began = now }

    fun observe(now: Long, r: Reading) {
        temps = temps.takeLast(9) + (now to r.temp)
        reading = r
        readingAt = now
    }

    /** Median of the last 3 fresh readings, so one stray reading can't decide. Null once the thermometer goes quiet. */
    fun temp(now: Long): Double? = temps.filter { now - it.first <= settings.staleMin * minute }.map { it.second }
        .takeLast(3).sorted().let { it.getOrNull((it.size - 1) / 2) }

    fun observe(now: Long, h: HeaterStatus?) {
        heater = h ?: run { heater = null; return }
        val seen = heaterAt
        heaterAt = now
        val p = memory.pending
        val was = memory.expected
        when {
            p != null -> if (h.on == p.on) {
                memory = memory.copy(pending = null)
                if (h.on != was) changed(now, h.on, p.auto)
                log("Heater confirmed ${word(h.on)}")
            }
            was == null -> {
                changed(now, h.on, false)
                if (!h.on) memory = memory.copy(offSince = 0)
                else if (settings.enabled) pause(now, "Heater was already running")
            }
            h.on != was -> {
                changed(now, h.on, false)
                if (settings.enabled && h.fault == 0) {
                    // A change found just after waking was made before this scheduled start, so the start ends its pause.
                    val start = Schedule.lastStart(settings.schedule, now) ?: 0
                    val slept = seen < start && now - start < 15 * minute && Schedule.end(settings.schedule, now) != null
                    pause(if (slept) start - 1 else now, "Heater was switched ${word(h.on)} outside the app")
                }
            }
        }
        if (h.fault != 0 && memory.lockout == null) lock("Heater fault code ${h.fault}")
        if (h.on && !memory.heatingSeen) {
            if (h.volts > 0) memory = memory.copy(lowestVolts = if (memory.lowestVolts > 0) min(memory.lowestVolts, h.volts) else h.volts)
            if (h.step == Protocol.STEP_HEATING) {
                memory = memory.copy(heatingSeen = true)
                val v = memory.lowestVolts
                log("Heating. Lowest voltage while lighting: $v V")
                if (v > 0 && v < settings.minIgnitionV) lock("Battery fell to $v V while lighting")
            }
        }
    }

    private fun word(on: Boolean) = if (on) "on" else "off"

    private fun changed(now: Long, on: Boolean, auto: Boolean) {
        memory = memory.copy(
            expected = on, auto = auto, heatingSeen = false, lowestVolts = 0.0, levelTodo = on && auto,
            onSince = if (on) now else memory.onSince, offSince = if (on) memory.offSince else now,
        )
    }

    private fun pause(now: Long, why: String) {
        memory = memory.copy(pausedAt = now, auto = false)
        log("$why. Automatic heating paused")
    }

    private fun lock(why: String) {
        memory = memory.copy(lockout = why)
        log("$why. Automatic starts blocked until cleared")
    }

    private fun command(on: Boolean, auto: Boolean) {
        memory = memory.copy(pending = Pending(on, auto))
    }

    fun act(now: Long, a: Action) {
        when (a) {
            Action.ON, Action.OFF -> {
                val on = a == Action.ON
                if (settings.enabled) pause(now, "Turned ${word(on)} in the app") else log("Turned ${word(on)} in the app")
                command(on, false)
            }
            Action.RESUME -> { memory = memory.copy(pausedAt = 0, auto = true); log("Back to automatic") }
            Action.CLEAR -> { memory = memory.copy(lockout = null); log("Block on automatic starts cleared") }
        }
    }

    fun change(new: Settings) {
        val old = settings
        val heating = autoHeating
        settings = new
        if (new.enabled && !old.enabled) {
            memory = memory.copy(pausedAt = 0, auto = true)
            log("Automatic heating enabled")
        } else if (old.enabled && !new.enabled) {
            log("Automatic heating disabled")
            if (heating) command(false, true)
        }
        if (new.level != old.level && heating) memory = memory.copy(levelTodo = true)
    }

    val paused get() = memory.pausedAt > 0

    val autoHeating: Boolean
        get() {
            val p = memory.pending
            return !paused && if (p != null) p.on && p.auto else memory.expected == true && memory.auto
        }

    private fun stopReason(now: Long): String? {
        val s = settings
        val t = temp(now)
        return when {
            (heater?.fault ?: 0) != 0 -> "heater fault code ${heater?.fault}"
            now - max(readingAt, began) > s.staleMin * minute -> "no reading from the thermometer"
            phoneLow -> "phone battery is low"
            Schedule.end(s.schedule, now) == null -> "outside the schedule"
            t != null && t >= s.offAbove -> "$t °C reached"
            memory.expected == true && !memory.heatingSeen && now - memory.onSince > s.igniteMaxMin * minute -> NOT_LIT
            else -> null
        }
    }

    /** Why it isn't starting, or null if it should start now. */
    fun waitReason(now: Long): String? {
        val s = settings
        val end = Schedule.end(s.schedule, now)
        val t = temp(now)
        val h = heater
        return when {
            memory.lockout != null -> "Automatic starts are blocked"
            end == null -> "Outside the schedule"
            end - now < s.minRunMin * minute -> "Too close to the end of the schedule"
            phoneLow -> "Phone battery is low"
            t == null -> "Waiting for the thermometer"
            t > s.onBelow -> "Warm enough, starts at ${Settings.show(s.onBelow)}°"
            h == null -> "Can't reach the heater"
            h.step != 0 -> "Heater is still cooling down"
            memory.offSince > 0 && now - memory.offSince < s.minOffMin * minute -> "Resting after the last run"
            else -> null
        }
    }

    /** Commands to send now. The caller saves [memory] first, so a crash can't lose who switched the heater. */
    fun decide(now: Long): List<Command> {
        if (paused && settings.enabled && settings.resumeNextWindow &&
            (Schedule.lastStart(settings.schedule, now) ?: 0) > memory.pausedAt
        ) {
            memory = memory.copy(pausedAt = 0, auto = true)
            log("Scheduled start: back to automatic")
        }
        if (settings.enabled && !paused && memory.pending?.on != false) {
            if (autoHeating || memory.expected == true) {
                stopReason(now)?.let {
                    log("Turning off: $it")
                    if (it == NOT_LIT) lock("The heater did not light")
                    command(false, true)
                }
            } else if (memory.pending == null && waitReason(now) == null) {
                log("Turning on: ${temp(now)} °C")
                command(true, true)
            }
        }
        memory.pending?.let {
            if (it.on && it.tries >= 3) {
                lock("The heater did not accept the on command")
                command(false, it.auto)
            }
            val p = memory.pending!!
            memory = memory.copy(pending = p.copy(tries = p.tries + 1))
            return listOf(Command(Protocol.POWER, if (p.on) 1 else 0))
        }
        val h = heater
        if (autoHeating && memory.levelTodo && memory.heatingSeen && h != null) {
            if (h.mode == 1 && h.level == settings.level) memory = memory.copy(levelTodo = false)
            else return listOf(Command(Protocol.MODE, 1), Command(Protocol.LEVEL, settings.level))
        }
        return emptyList()
    }

    fun summary(now: Long): String {
        val p = memory.pending
        return when {
            !settings.hasDevices -> "Choose your heater and thermometer"
            p != null -> "Turning ${word(p.on)}, waiting for the heater"
            !settings.enabled -> if (memory.expected == true) "Running, automatic heating is off" else "Automatic heating is off"
            paused -> "Paused after a manual change"
            memory.expected == true -> "Heating until ${Settings.show(settings.offAbove)}°"
            else -> waitReason(now) ?: "Starting"
        }
    }

    private companion object {
        const val NOT_LIT = "it did not reach heating in time"
    }
}
