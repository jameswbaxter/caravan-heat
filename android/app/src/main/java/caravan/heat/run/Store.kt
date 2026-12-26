package caravan.heat.run

import android.content.Context
import android.util.Log
import caravan.heat.core.Memory
import caravan.heat.core.Settings
import java.io.File

data class Point(val at: Long, val temp: Double?, val on: Boolean?)
data class Event(val at: Long, val text: String)

/** Settings, controller memory, readings and activity, all on the phone. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("heat", Context.MODE_PRIVATE)
    private val csv = File(context.filesDir, "readings.csv")
    private val activity = File(context.filesDir, "activity.txt")

    // commit, not apply: these must be on disk before a command goes to the heater.
    var settings: Settings
        get() = read("settings", Settings.Companion::fromJson) ?: Settings()
        set(v) { prefs.edit().putString("settings", v.toJson()).commit() }
    var memory: Memory
        get() = read("memory", Memory.Companion::fromJson) ?: Memory()
        set(v) { prefs.edit().putString("memory", v.toJson()).commit() }

    private fun <T> read(key: String, parse: (String) -> T): T? =
        prefs.getString(key, null)?.let { runCatching { parse(it) }.onFailure { e -> Log.e("HeatStore", key, e) }.getOrNull() }

    fun add(p: Point, line: String) = csv.appendText("${p.at},${p.temp ?: ""},${p.on?.let { if (it) 1 else 0 } ?: ""},$line\n")
    fun add(e: Event) = activity.appendText("${e.at} ${e.text}\n")

    fun points(since: Long): List<Point> = tail(csv, 40_000).mapNotNull { l ->
        val f = l.split(',')
        val at = f.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
        if (at < since || f.size < 3) null else Point(at, f[1].toDoubleOrNull(), f[2].toIntOrNull()?.let { it == 1 })
    }

    fun events(): List<Event> = tail(activity, 2_000).mapNotNull { l ->
        l.substringBefore(' ').toLongOrNull()?.let { Event(it, l.substringAfter(' ')) }
    }.takeLast(60).reversed()

    /** Reads a log, trimming it once it holds twice [keep] lines. */
    private fun tail(f: File, keep: Int): List<String> {
        if (!f.exists()) return emptyList()
        val lines = f.readLines()
        if (lines.size > keep * 2) f.writeText(lines.takeLast(keep).joinToString("\n", postfix = "\n"))
        return lines.takeLast(keep)
    }
}
