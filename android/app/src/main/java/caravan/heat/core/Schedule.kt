package caravan.heat.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

object Schedule {
    private fun spans(periods: List<Period>, t: LocalDateTime) = periods.flatMap { p ->
        (-9L..8L).map { t.toLocalDate().plusDays(it) }.filter { it.dayOfWeek.value - 1 in p.days }.map { day ->
            day.atTime(p.start) to (if (p.end > p.start) day else day.plusDays(1)).atTime(p.end)
        }
    }

    private fun local(now: Long, zone: ZoneId) = LocalDateTime.ofInstant(Instant.ofEpochMilli(now), zone)
    private fun LocalDateTime.ms(zone: ZoneId) = atZone(zone).toInstant().toEpochMilli()

    /** When the current period ends, joining periods that touch, or null outside the schedule. */
    fun end(periods: List<Period>, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val t = local(now, zone)
        val s = spans(periods, t)
        var end = s.filter { it.first <= t && t < it.second }.maxOfOrNull { it.second } ?: return null
        while (end < t.plusDays(6)) end = s.filter { it.first <= end && end < it.second }.maxOfOrNull { it.second } ?: break
        return end.ms(zone)
    }

    fun lastStart(periods: List<Period>, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val t = local(now, zone)
        return spans(periods, t).filter { it.first <= t }.maxOfOrNull { it.first }?.ms(zone)
    }

    fun nextStart(periods: List<Period>, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val t = local(now, zone)
        return spans(periods, t).filter { it.first > t }.minOfOrNull { it.first }?.ms(zone)
    }
}
