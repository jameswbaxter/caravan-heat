package caravan.heat.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import caravan.heat.core.Settings
import caravan.heat.run.Point
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR
private const val SHORTEST = 15 * MINUTE

/** A stretch with the heater on. */
data class Run(val from: Long, val to: Long)

/** Joins the "on" readings into runs. A missed status doesn't split a run unless contact is lost for 10 minutes. */
fun runs(points: List<Point>, now: Long): List<Run> {
    val known = points.filter { it.on != null }
    val out = mutableListOf<Run>()
    known.forEachIndexed { i, p ->
        if (p.on == true) {
            val end = min(known.getOrNull(i + 1)?.at ?: now, p.at + 10 * MINUTE)
            if (out.lastOrNull()?.to == p.at) out[out.lastIndex] = out.last().copy(to = end) else out += Run(p.at, end)
        }
    }
    return out
}

/** The part of the history on screen. [end] 0 means it follows the newest reading. */
data class Window(val span: Long, val end: Long = 0) {
    fun fit(oldest: Long, now: Long): Window {
        val s = span.coerceIn(SHORTEST, max(HOUR, now - oldest))
        return if (end == 0L || end >= now) Window(s) else Window(s, max(end, min(oldest + s, now)))
    }

    /** Zooms by [zoom] around [at], a fraction of the width, then moves by [pan] widths. Positive pan shows older readings. */
    fun move(zoom: Float, at: Float, pan: Float, oldest: Long, now: Long): Window {
        val to = if (end == 0L) now else end
        val s = (span / zoom.toDouble()).toLong().coerceIn(SHORTEST, max(HOUR, now - oldest))
        val fixed = to - span + (span * at.toDouble()).toLong()
        return Window(s, fixed - (s * (at + pan.toDouble())).toLong() + s).fit(oldest, now)
    }
}

/** Round local times between [from] and [to], at most about [most] of them. */
fun ticks(from: Long, to: Long, most: Int, zone: ZoneId = ZoneId.systemDefault()): List<Long> {
    val step = listOf(5, 10, 15, 30, 60, 120, 180, 360, 720, 1440).firstOrNull { (to - from) / (it * MINUTE) < max(1, most) } ?: 1440
    val first = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
    return (0L..9L).flatMap { d -> (0 until 1440 step step).map { first.plusDays(d).atTime(it / 60, it % 60).atZone(zone).toInstant().toEpochMilli() } }
        .filter { it in from..to }.distinct()
}

private fun format(pattern: String, at: Long) = SimpleDateFormat(pattern, Locale.getDefault()).format(Date(at))

@Composable
fun History(points: List<Point>, s: Settings, now: Long, start: Window = Window(DAY)) {
    if (points.count { it.temp != null } < 2) return Dim("The chart appears after a few readings.")
    val oldest = points.first().at
    var span by rememberSaveable { mutableLongStateOf(start.span) }
    var end by rememberSaveable { mutableLongStateOf(start.end) }
    val w = Window(span, end).fit(oldest, now)
    val to = if (w.end == 0L) now else w.end
    fun show(n: Window) { span = n.span; end = n.end }

    Row(Modifier.fillMaxWidth().heightIn(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Dim("${format("EEE d MMM HH:mm", to - w.span)} to ${format("EEE HH:mm", to)}", Modifier.weight(1f))
        if (w.end != 0L) TextButton({ end = 0 }) { Text("Latest") }
    }
    Chart(points, s, w, now, ::show, Modifier.fillMaxWidth().height(220.dp))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        for ((name, length) in listOf("1 h" to HOUR, "3 h" to 3 * HOUR, "12 h" to 12 * HOUR, "24 h" to DAY, "3 days" to 3 * DAY, "7 days" to 7 * DAY)) {
            // Zooming with a button keeps the right-hand edge where it is.
            FilterChip(span == length, { show(Window(length, end)) }, { Text(name) })
        }
    }
    Dim("Drag to scroll and pinch to zoom, up to 7 days back. Shaded: heater on. Dashed: turn-on and turn-off temperatures. Gaps: asleep outside the schedule, or no reading.")
}

@Composable
private fun Chart(points: List<Point>, s: Settings, w: Window, now: Long, show: (Window) -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val measure = rememberTextMeasurer()
    val style = TextStyle(colors.onSurfaceVariant, 12.sp)
    val gutter = with(LocalDensity.current) { 36.dp.toPx() }
    val oldest = points.first().at
    val all = remember(points, now) { runs(points, now) }
    val to = if (w.end == 0L) now else w.end
    val from = to - w.span
    // One reading beyond each edge, so the line runs off the side instead of stopping short.
    val shown = remember(points, from, to) {
        val a = points.indexOfFirst { it.at >= from }.let { if (it < 0) points.size else it }
        val b = points.indexOfLast { it.at <= to }
        val part = points.subList(max(0, a - 1), min(points.size, b + 2)).filter { it.temp != null }
        val every = part.size / 1500 + 1
        part.filterIndexed { i, _ -> i % every == 0 }
    }
    val temps = shown.map { it.temp!! }
    val visible = all.filter { it.to > from && it.from < to }
    val current by rememberUpdatedState(w)
    val latest by rememberUpdatedState(now)
    val first by rememberUpdatedState(oldest)
    val update by rememberUpdatedState(show)

    val gestures = Modifier.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var view = current
            var moved = Offset.Zero
            var ours = false
            do {
                val e = awaitPointerEvent()
                if (!ours) {
                    if (e.changes.any { it.isConsumed }) break
                    moved += e.calculatePan()
                    // Up and down still scrolls the page.
                    if (e.changes.count { it.pressed } > 1) ours = true
                    else if (abs(moved.x) > viewConfiguration.touchSlop && abs(moved.x) > abs(moved.y)) ours = true
                    else if (abs(moved.y) > viewConfiguration.touchSlop) break
                }
                if (ours) {
                    val c = e.calculateCentroid(useCurrent = false)
                    if (c != Offset.Unspecified) {
                        val width = size.width - gutter
                        view = view.move(e.calculateZoom(), ((c.x - gutter) / width).coerceIn(0f, 1f), e.calculatePan().x / width, first, latest)
                        update(view)
                    }
                    e.changes.forEach { it.consume() }
                }
            } while (e.changes.any { it.pressed })
        }
    }

    val spoken = (if (temps.isEmpty()) "No temperature readings in this period" else "Temperature from ${temps.min()} to ${temps.max()} degrees") +
        if (visible.isEmpty()) ". Heater not on" else ". Heater on " + visible.takeLast(6).joinToString { "${format("EEE HH:mm", it.from)} to ${format("HH:mm", it.to)}" }
    Canvas(modifier.then(gestures).semantics { contentDescription = spoken }) {
        val top = 20.dp.toPx()
        val bottom = size.height - 22.dp.toPx()
        val lo = floor(min(temps.minOrNull() ?: s.onBelow, s.onBelow) - 1)
        val hi = ceil(max(temps.maxOrNull() ?: s.offAbove, s.offAbove) + 1)
        fun x(t: Long) = gutter + ((t - from).toDouble() / (to - from) * (size.width - gutter)).toFloat()
        fun y(t: Double) = top + ((hi - t) / (hi - lo)).toFloat() * (bottom - top)

        clipRect(gutter, 0f, size.width, size.height) {
            var free = gutter
            for (r in visible) {
                val a = x(r.from)
                val width = max(x(r.to) - a, 1f)
                drawRect(colors.secondaryContainer, Offset(a, top), Size(width, bottom - top))
                drawRect(colors.primary, Offset(a, bottom - 3.dp.toPx()), Size(width, 3.dp.toPx()))
                // On and off times above each run, wherever they fit without touching the one before.
                val label = measure.measure(if (r.to >= now) "${format("HH:mm", r.from)}–" else "${format("HH:mm", r.from)}–${format("HH:mm", r.to)}", style)
                val left = (a + width / 2 - label.size.width / 2).coerceIn(gutter, size.width - label.size.width)
                if (left >= free) {
                    drawText(label, topLeft = Offset(left, 0f))
                    free = left + label.size.width + 8.dp.toPx()
                }
            }
        }
        var free = gutter
        for (t in ticks(from, to, ((size.width - gutter) / 56.dp.toPx()).toInt())) {
            drawLine(colors.outlineVariant, Offset(x(t), top), Offset(x(t), bottom), 1.dp.toPx())
            val time = format("HH:mm", t)
            val label = measure.measure(if (time == "00:00") format("EEE d", t) else time, style)
            val left = x(t) - label.size.width / 2
            if (left < free || left + label.size.width > size.width) continue
            drawText(label, topLeft = Offset(left, bottom + 4.dp.toPx()))
            free = left + label.size.width + 6.dp.toPx()
        }
        for (t in listOf(s.onBelow, s.offAbove)) {
            drawLine(colors.outline, Offset(gutter, y(t)), Offset(size.width, y(t)), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f)))
            val label = measure.measure("${Settings.show(t)}°", style)
            drawText(label, topLeft = Offset(0f, y(t) - label.size.height / 2))
        }
        val path = Path()
        var last = 0L
        for (p in shown) {
            if (p.at - last > 15 * MINUTE) path.moveTo(x(p.at), y(p.temp!!)) else path.lineTo(x(p.at), y(p.temp!!))
            last = p.at
        }
        clipRect(gutter, 0f, size.width, size.height) {
            drawPath(path, colors.primary, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
