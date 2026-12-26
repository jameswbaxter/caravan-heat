package caravan.heat.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalTime

/** One allowed heating period. [days] are the days it starts on, 0 = Monday. An end at or before the start is the next day. */
data class Period(val start: LocalTime, val end: LocalTime, val days: Set<Int>)

data class Settings(
    val enabled: Boolean = false,
    val onBelow: Double = 23.0,
    val offAbove: Double = 27.0,
    val level: Int = 1,
    val minRunMin: Int = 60,
    val minOffMin: Int = 30,
    val pollS: Int = 60,
    val staleMin: Int = 5,
    val igniteMaxMin: Int = 10,
    val minIgnitionV: Double = 10.5,
    val minPhonePercent: Int = 15,
    val passkey: Int = 1234,
    val resumeNextWindow: Boolean = true,
    val heaterAddr: String = "",
    val goveeAddr: String = "",
    val schedule: List<Period> = listOf(Period(LocalTime.of(20, 0), LocalTime.of(7, 0), (0..6).toSet())),
) {
    val hasDevices get() = heaterAddr.isNotEmpty() && goveeAddr.isNotEmpty()

    /** The first problem, worded for the person, or null. */
    fun problem(): String? {
        for (n in NUMBERS) {
            val v = n.get(this)
            if (v.isNaN() || v < n.min || v > n.max) return "${n.label}: must be ${show(n.min)} to ${show(n.max)} ${n.unit}".trim()
        }
        if (offAbove - onBelow < 1) return "The turn-off temperature must be at least 1 °C above the turn-on temperature"
        for (a in listOf(heaterAddr, goveeAddr)) {
            if (a.isNotEmpty() && !ADDRESS.matches(a)) return "Device addresses must look like AA:BB:CC:DD:EE:FF"
        }
        if (schedule.any { it.days.isEmpty() }) return "Pick at least one day for each period"
        if (enabled && !hasDevices) return "Choose the heater and thermometer first"
        return null
    }

    fun toJson() = JSONObject().apply {
        put("enabled", enabled); put("resumeNextWindow", resumeNextWindow)
        for (n in NUMBERS) put(n.key, n.get(this@Settings))
        put("heaterAddr", heaterAddr); put("goveeAddr", goveeAddr)
        put("schedule", JSONArray(schedule.map { p ->
            JSONObject().put("start", p.start.toString()).put("end", p.end.toString()).put("days", JSONArray(p.days.sorted()))
        }))
    }.toString()

    companion object {
        private val ADDRESS = Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")

        fun show(v: Double) = if (v % 1.0 == 0.0) v.toInt().toString() else v.toString()

        fun fromJson(text: String): Settings {
            val j = JSONObject(text)
            var s = Settings(
                enabled = j.optBoolean("enabled", false),
                resumeNextWindow = j.optBoolean("resumeNextWindow", true),
                heaterAddr = j.optString("heaterAddr"), goveeAddr = j.optString("goveeAddr"),
            )
            for (n in NUMBERS) if (j.has(n.key)) s = n.set(s, j.getDouble(n.key))
            j.optJSONArray("schedule")?.let { a ->
                s = s.copy(schedule = (0 until a.length()).map { i ->
                    val p = a.getJSONObject(i)
                    val d = p.getJSONArray("days")
                    Period(LocalTime.parse(p.getString("start")), LocalTime.parse(p.getString("end")), (0 until d.length()).map(d::getInt).toSet())
                })
            }
            return s
        }
    }
}

/** A numeric setting. The settings screen builds its form from this list. */
class Num(
    val key: String, val group: String, val label: String, val unit: String, val min: Double, val max: Double, val whole: Boolean,
    val get: (Settings) -> Double, val set: (Settings, Double) -> Settings,
)

val NUMBERS = listOf(
    Num("onBelow", "Temperature", "Turn on at or below", "°C", 5.0, 34.0, false, { it.onBelow }, { s, v -> s.copy(onBelow = v) }),
    Num("offAbove", "Temperature", "Turn off at or above", "°C", 6.0, 35.0, false, { it.offAbove }, { s, v -> s.copy(offAbove = v) }),
    Num("level", "Heater", "Power level", "", 1.0, 10.0, true, { it.level.toDouble() }, { s, v -> s.copy(level = v.toInt()) }),
    Num("minRunMin", "Timing", "Don't start with less than this left in the schedule", "min", 0.0, 600.0, true, { it.minRunMin.toDouble() }, { s, v -> s.copy(minRunMin = v.toInt()) }),
    Num("minOffMin", "Timing", "Stay off at least", "min", 5.0, 600.0, true, { it.minOffMin.toDouble() }, { s, v -> s.copy(minOffMin = v.toInt()) }),
    Num("pollS", "Timing", "Check every", "s", 30.0, 300.0, true, { it.pollS.toDouble() }, { s, v -> s.copy(pollS = v.toInt()) }),
    Num("staleMin", "Safety", "Turn off if the thermometer is silent for", "min", 2.0, 30.0, true, { it.staleMin.toDouble() }, { s, v -> s.copy(staleMin = v.toInt()) }),
    Num("igniteMaxMin", "Safety", "Give up if not heating after", "min", 6.0, 20.0, true, { it.igniteMaxMin.toDouble() }, { s, v -> s.copy(igniteMaxMin = v.toInt()) }),
    Num("minIgnitionV", "Safety", "Block more starts if lighting drops the battery below", "V", 9.0, 13.0, false, { it.minIgnitionV }, { s, v -> s.copy(minIgnitionV = v) }),
    Num("minPhonePercent", "Safety", "Turn off if the phone is unplugged and below", "%", 5.0, 50.0, true, { it.minPhonePercent.toDouble() }, { s, v -> s.copy(minPhonePercent = v.toInt()) }),
    Num("passkey", "Devices", "Heater passkey", "", 0.0, 9999.0, true, { it.passkey.toDouble() }, { s, v -> s.copy(passkey = v.toInt()) }),
)
