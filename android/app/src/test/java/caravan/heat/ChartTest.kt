package caravan.heat

import caravan.heat.run.Point
import caravan.heat.ui.Run
import caravan.heat.ui.Window
import caravan.heat.ui.runs
import caravan.heat.ui.ticks
import org.junit.Assert.*
import org.junit.Test

class ChartTest {
    private val min = 60_000L
    private val hour = 60 * min
    private val now = ts("2026-12-29T09:00")
    private val oldest = now - 72 * hour

    @Test fun runsJoinAndSplit() {
        fun p(m: Int, on: Boolean?) = Point(m * min, 20.0, on)
        assertEquals(listOf(Run(1 * min, 4 * min)), runs(listOf(p(0, false), p(1, true), p(2, null), p(3, true), p(4, false)), 9 * min))
        assertEquals(listOf(Run(0, 10 * min), Run(60 * min, 61 * min)), runs(listOf(p(0, true), p(60, true)), 61 * min))
    }

    @Test fun dragAndZoom() {
        val day = Window(24 * hour)
        assertEquals(Window(24 * hour, now - 12 * hour), day.move(1f, 0.5f, 0.5f, oldest, now))
        assertEquals(day, day.move(1f, 0.5f, -0.5f, oldest, now))                                   // not into the future
        assertEquals(oldest + 24 * hour, day.move(1f, 0.5f, 20f, oldest, now).end)                  // not past the oldest reading
        assertEquals(Window(12 * hour, now - 6 * hour), day.move(2f, 0.5f, 0f, oldest, now))        // the middle stays put
        assertEquals(15 * min, day.move(10_000f, 0.5f, 0f, oldest, now).span)
        assertEquals(Window(72 * hour), day.move(0.001f, 0.5f, 0f, oldest, now))
    }

    @Test fun roundTicks() {
        assertEquals(listOf("06:00", "07:00", "08:00", "09:00").map { ts("2026-12-29T$it") }, ticks(now - 3 * hour, now, 6))
        assertTrue(ticks(now - 168 * hour, now, 6).size <= 8)
    }
}
