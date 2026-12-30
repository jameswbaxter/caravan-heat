package caravan.heat

import caravan.heat.core.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

internal fun ts(s: String) = LocalDateTime.parse(s).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

/** Heater timings from the live tests; caravan warmth roughly as logged on 25 December. */
class Sim(var t: Long, var air: Double) {
    var walls = air - 0.5
    var on = false; var step = 0; var since = t; var level = 1
    var sensorOk = true; var linkOk = true; var lights = true; var dip = 10.8; var fault = 0
    val sent = mutableListOf<Pair<Long, Command>>()

    fun advance(now: Long) {
        while (t < now) {
            t += 30_000
            val age = (t - since) / 1000
            if (on) step = if (age < 10) 1 else if (age < 240 || !lights) 2 else 3
            else if (step != 0) step = if (age < 240) 4 else 0
            val heat = when (step) { 3 -> 14.0 + 3 * (level - 1); 4 -> 3.0; else -> 0.0 }
            val h = 30 / 3600.0
            val leak = 5 * (air - walls)
            air += h * (heat - leak - 0.15 * (air - 15))
            walls += h * (leak * 0.16 - 0.05 * (walls - 15))
        }
    }

    fun switch(to: Boolean, now: Long) { on = to; since = now; step = if (to) 1 else 4 }

    fun heater(now: Long, cmds: List<Command> = emptyList()): HeaterStatus? {
        advance(now)
        if (!linkOk) return null
        for (c in cmds) {
            sent += now to c
            if (c.cmd == Protocol.POWER && (c.data == 1) != on) switch(c.data == 1, now)
            if (c.cmd == Protocol.LEVEL) level = c.data
        }
        val idle = !on && step == 0
        return HeaterStatus(on, step, if (idle) 0 else 1, if (idle) 0 else level, if (idle) 0.0 else if (step == 2) dip else 12.8, fault)
    }
}

class Rig(start: String = "2026-12-26T19:30", air: Double = 24.0, settings: Settings = Settings()) {
    var now = ts(start)
    val sim = Sim(now, air)
    val log = mutableListOf<String>()
    var core = Controller(settings.copy(enabled = true, heaterAddr = "AA:AA:AA:AA:AA:AA", goveeAddr = "BB:BB:BB:BB:BB:BB"), Memory(), now) { log += it }
    var deaf = false
    /** Skip cycles while there is nothing to control, as the service does. */
    var sleeps = false
    val awake = mutableListOf<Long>()
    private var slept = false
    val temps = mutableListOf<Pair<Long, Double>>()

    fun until(s: String) = apply {
        while (now < ts(s)) {
            sim.advance(now)
            if (sleeps && !core.active(now)) { slept = true; now += 60_000; continue }
            if (slept) core.woke(now)
            slept = false
            awake += now
            if (sim.sensorOk) core.observe(now, Reading(Math.round(sim.air * 10) / 10.0, 50.0, 100))
            core.observe(now, sim.heater(now))
            val c = core.decide(now)
            core.memory = Memory.fromJson(core.memory.toJson())      // as if the app were killed and restarted
            if (c.isNotEmpty()) core.observe(now, sim.heater(now, if (deaf) emptyList() else c))
            temps += now to sim.air
            now += 60_000
        }
    }

    val switches get() = sim.sent.filter { it.second.cmd == Protocol.POWER }.map { it.first to (it.second.data == 1) }
    val order get() = switches.map { it.second }
}

class ControllerTest {
    @Test fun normalNight() {
        val r = Rig().until("2026-12-27T12:00")
        assertTrue(r.switches.size >= 2)
        r.order.forEachIndexed { i, on -> assertEquals(i % 2 == 0, on) }
        for ((t, on) in r.switches) if (on) assertNotNull(Schedule.end(r.core.settings.schedule, t))
        r.switches.zipWithNext { a, b -> if (!a.second) assertTrue(b.first - a.first >= 30 * 60_000) }
        val night = r.temps.filter { it.first in ts("2026-12-26T21:30")..ts("2026-12-27T07:00") }.map { it.second }
        assertTrue(night.min() > 22 && night.max() < 28.5)
        assertFalse(r.sim.on)
    }

    @Test fun disabledSendsNothing() {
        val r = Rig(air = 15.0)
        r.core.change(r.core.settings.copy(enabled = false))
        r.until("2026-12-27T09:00")
        assertTrue(r.sim.sent.isEmpty())
    }

    @Test fun offAtScheduleEnd() {
        val r = Rig("2026-12-27T05:30", 10.0).until("2026-12-27T06:55")
        assertTrue(r.sim.on)
        assertFalse(r.until("2026-12-27T07:03").sim.on)
    }

    @Test fun noStartNearTheEnd() = assertTrue(Rig("2026-12-27T06:10", 10.0).until("2026-12-27T08:00").switches.isEmpty())

    @Test fun silentThermometerTurnsOff() {
        val r = Rig(air = 15.0).until("2026-12-26T20:20")
        assertTrue(r.sim.on)
        r.sim.sensorOk = false
        assertFalse(r.until("2026-12-26T20:28").sim.on)
        assertFalse(r.until("2026-12-26T23:00").sim.on)
    }

    @Test fun lowPhoneBatteryTurnsOffAndBlocks() {
        val r = Rig(air = 15.0).until("2026-12-26T20:20")
        r.core.phoneLow = true
        r.until("2026-12-26T23:00")
        assertEquals(listOf(true, false), r.order)
    }

    @Test fun manualOffLastsUntilNextStart() {
        val r = Rig(air = 15.0).until("2026-12-26T20:20")
        r.sim.switch(false, r.now)
        r.until("2026-12-27T19:50")
        assertEquals(1, r.switches.size)
        assertTrue(r.core.paused)
        r.sim.air = 15.0
        assertTrue(r.until("2026-12-27T20:05").sim.on)
    }

    @Test fun manualOnIsLeftAlone() {
        val r = Rig("2026-12-26T12:00", 20.0).until("2026-12-26T12:10")
        r.sim.switch(true, r.now)
        r.until("2026-12-26T19:50")
        assertTrue(r.sim.on && r.switches.isEmpty())
    }

    @Test fun sleepsOutsideTheSchedule() {
        val r = Rig("2026-12-26T12:00", 15.0).apply { sleeps = true }.until("2026-12-28T12:00")
        assertTrue(r.order.size >= 4)
        assertFalse(r.sim.on)
        assertTrue(r.awake.all { t -> listOf("26T20:00" to "27T07:05", "27T20:00" to "28T07:05").any { (a, b) -> t in ts("2026-12-$a")..ts("2026-12-$b") } })
    }

    @Test fun staysAwakeUntilTheHeaterIsOff() {
        val r = Rig("2026-12-27T05:30", 10.0).apply { sleeps = true }.until("2026-12-27T06:55")
        r.sim.linkOk = false
        assertTrue(r.until("2026-12-27T09:00").sim.on)
        r.sim.linkOk = true
        assertFalse(r.until("2026-12-27T09:02").sim.on)
        assertFalse(r.core.active(r.now))
    }

    @Test fun scheduledStartTakesOverAHeaterSwitchedOnDuringSleep() {
        val r = Rig("2026-12-27T05:30", 10.0).apply { sleeps = true }.until("2026-12-27T18:00")
        r.sim.switch(true, r.now)
        r.sim.sensorOk = false
        r.until("2026-12-27T20:03")
        assertFalse(r.core.paused)
        assertTrue(r.core.autoHeating && r.sim.on)      // the silent thermometer still gets its 5 minutes
        assertFalse(r.until("2026-12-27T20:08").sim.on)
    }

    @Test fun buttonsPauseAndResume() {
        val r = Rig("2026-12-26T21:00", 25.0).until("2026-12-26T21:05")
        r.core.act(r.now, Action.ON)
        assertTrue(r.until("2026-12-26T21:20").sim.on)
        r.core.act(r.now, Action.OFF)
        assertFalse(r.until("2026-12-26T21:22").sim.on)
        assertTrue(r.core.paused)
        r.core.act(r.now, Action.RESUME)
        assertFalse(r.core.paused)
    }

    @Test fun keepsTryingToStopAnUnreachableHeater() {
        val r = Rig("2026-12-27T05:30", 10.0).until("2026-12-27T06:55")
        r.sim.linkOk = false
        assertTrue(r.until("2026-12-27T07:20").sim.on)
        r.sim.linkOk = true
        assertFalse(r.until("2026-12-27T07:22").sim.on)
    }

    @Test fun ignoredOnCommandGivesUp() {
        val r = Rig(air = 15.0).apply { deaf = true }.until("2026-12-26T23:00")
        assertTrue(r.log.any { "did not accept" in it })
        assertNull(r.core.memory.pending)
    }

    @Test fun failureToLightIsNotRetried() {
        val r = Rig(air = 15.0).apply { sim.lights = false }.until("2026-12-26T23:00")
        assertEquals(listOf(true, false), r.order)
        assertNotNull(r.core.memory.lockout)
    }

    @Test fun faultBlocksRestart() {
        val r = Rig(air = 15.0).until("2026-12-26T20:20")
        r.sim.fault = 3; r.until("2026-12-26T20:22"); r.sim.fault = 0
        assertEquals(listOf(true, false), r.until("2026-12-26T23:00").order)
    }

    @Test fun batteryDipFinishesTheRunThenBlocks() {
        val r = Rig(air = 20.0).apply { sim.dip = 10.1 }.until("2026-12-27T06:00")
        assertEquals(listOf(true, false), r.order)
        assertTrue(r.log.any { "10.1 V" in it })
    }

    @Test fun disablingTurnsOff() {
        val r = Rig(air = 15.0).until("2026-12-26T20:20")
        r.core.change(r.core.settings.copy(enabled = false))
        assertFalse(r.until("2026-12-26T20:22").sim.on)
    }

    @Test fun levelIsApplied() = assertEquals(3, Rig(air = 15.0, settings = Settings(level = 3)).until("2026-12-26T20:20").sim.level)

    @Test fun schedule() {
        val all = Settings().schedule
        assertNull(Schedule.end(all, ts("2026-12-26T19:59")))
        assertEquals(ts("2026-12-27T07:00"), Schedule.end(all, ts("2026-12-26T20:00")))
        assertEquals(ts("2026-12-27T07:00"), Schedule.end(all, ts("2026-12-27T03:00")))
        assertNull(Schedule.end(all, ts("2026-12-27T07:00")))
        assertEquals(ts("2026-12-27T20:00"), Schedule.nextStart(all, ts("2026-12-26T20:00")))
        val split = listOf(Period(LocalTime.of(20, 0), LocalTime.MIDNIGHT, setOf(5)), Period(LocalTime.MIDNIGHT, LocalTime.of(7, 0), setOf(6)))
        assertEquals(ts("2026-12-27T07:00"), Schedule.end(split, ts("2026-12-26T21:00")))
    }

    @Test fun settings() {
        val s = Settings(onBelow = 21.5, level = 2, heaterAddr = "AA:BB:CC:DD:EE:FF")
        assertEquals(s, Settings.fromJson(s.toJson()))
        assertNull(s.problem())
        for (bad in listOf(s.copy(onBelow = 27.0), s.copy(enabled = true), s.copy(heaterAddr = "x"), s.copy(level = 0), s.copy(onBelow = Double.NaN),
            s.copy(schedule = listOf(Period(LocalTime.NOON, LocalTime.MIDNIGHT, emptySet()))))) assertNotNull(bad.problem())
    }

    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun realFrames() {
        assertArrayEquals(hex("aa550c220100002f"), Protocol.frame(Command(1, 0), 1234))
        assertArrayEquals(hex("aa550c2203010032"), Protocol.frame(Command(3, 1), 1234))
        val a = "aa 66 01 01 00 03 64 00 01 01 00 81 00 a1 00 1c 00 00 00"
        assertEquals(HeaterStatus(true, 3, 1, 1, 12.9, 0), Protocol.status(hex("$a a8")))
        assertNull(Protocol.status(hex("$a a9")))
        assertEquals(HeaterStatus(false, 0, 0, 0, 0.0, 0), Protocol.status(hex("aa66010000000000000000000000001c0000001c")))
        assertEquals(Reading(25.3, 57.9, 100), Protocol.govee(hex("0003de8b6400")))
        assertEquals(-1.2, Protocol.govee(hex("00802fd46400"))!!.temp, 0.001)
    }
}
