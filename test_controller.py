"""Whole nights against a simulated heater. Run: python3 -m unittest"""
import asyncio, unittest
from datetime import datetime
from controller import core
from controller.devices import Sim, parse

ts = lambda s: datetime.fromisoformat(s).timestamp()


class Rig:
    def __init__(self, start="2026-12-26 19:30", air=24.0, **cfg):
        self.now, self.log = ts(start), []
        self.sim = Sim(lambda: self.now, air)
        c = core.validate({**core.defaults(), "enabled": True, **cfg})
        self.core = core.Core(c, None, self.now, lambda m: self.log.append((self.now, m)))
        self.trace, self.deaf = [], False

    async def _cycle(self):
        r = await self.sim.temperature()
        if r:
            self.core.observe_temp(self.now, *r)
        self.core.observe_heater(self.now, await self.sim.heater())
        cmds = self.core.decide(self.now)
        if cmds:
            s = await self.sim.heater(() if self.deaf else cmds)
            self.core.observe_heater(self.now, s)
        self.trace.append((self.now, self.sim.air, self.sim.on))

    def until(self, when, do=None):
        while self.now < ts(when):
            asyncio.run(self._cycle())
            self.now += 60
        return self

    def switches(self):
        return [(t, d) for t, c, d in self.sim.sent if c == 3]

    def said(self, text):
        return any(text in m for _, m in self.log)


class Nights(unittest.TestCase):
    def test_normal_night(self):
        r = Rig().until("2026-12-27 12:00")
        sw = r.switches()
        self.assertGreaterEqual(len(sw), 2)
        self.assertEqual([d for _, d in sw], [1, 0] * (len(sw) // 2))
        for t, d in sw:
            self.assertTrue(core.window(core.SCHEDULE, t)[0] or d == 0)
        for (a, x), (b, y) in zip(sw, sw[1:]):
            if x == 0:
                self.assertGreaterEqual(b - a, 1800)
        self.assertEqual(r.sim.on, 0)
        night = [a for t, a, _ in r.trace if t > ts("2026-12-26 21:30") and t < ts("2026-12-27 07:00")]
        self.assertGreater(min(night), 22); self.assertLess(max(night), 28.5)

    def test_disabled_sends_nothing(self):
        r = Rig(enabled=False, air=15).until("2026-12-27 09:00")
        self.assertEqual(r.sim.sent, [])

    def test_off_at_schedule_end(self):
        r = Rig("2026-12-27 05:30", air=10).until("2026-12-27 06:55")
        self.assertEqual(r.sim.on, 1)
        r.until("2026-12-27 07:03"); self.assertEqual(r.sim.on, 0)

    def test_no_start_near_end(self):
        r = Rig("2026-12-27 06:10", air=10).until("2026-12-27 08:00")
        self.assertEqual(r.switches(), [])

    def test_thermometer_lost_turns_off(self):
        r = Rig(air=15).until("2026-12-26 20:20"); self.assertEqual(r.sim.on, 1)
        r.sim.sensor_ok = False
        r.until("2026-12-26 20:28"); self.assertEqual(r.sim.on, 0)
        r.until("2026-12-26 23:00"); self.assertEqual(r.sim.on, 0)

    def test_manual_off_is_respected_until_next_start(self):
        r = Rig(air=15).until("2026-12-26 20:20")
        r.sim.on, r.sim.since = 0, r.now
        r.until("2026-12-27 19:50")
        self.assertEqual(len(r.switches()), 1); self.assertTrue(r.core.s["paused"])
        r.sim.air = 15
        r.until("2026-12-27 20:05"); self.assertEqual(r.sim.on, 1)

    def test_manual_on_is_left_alone(self):
        r = Rig("2026-12-26 12:00", air=20).until("2026-12-26 12:10")
        r.sim.on, r.sim.since = 1, r.now
        r.until("2026-12-26 19:50")
        self.assertEqual((r.sim.on, r.switches()), (1, []))

    def test_app_buttons_and_resume(self):
        r = Rig("2026-12-26 21:00", air=25).until("2026-12-26 21:05")
        r.core.user(r.now, "on"); r.until("2026-12-26 21:20"); self.assertEqual(r.sim.on, 1)
        r.core.user(r.now, "off"); r.until("2026-12-26 21:22"); self.assertEqual(r.sim.on, 0)
        self.assertTrue(r.core.s["paused"])
        r.core.user(r.now, "resume"); self.assertIsNone(r.core.s["paused"])

    def test_heater_unreachable_when_it_must_stop(self):
        r = Rig("2026-12-27 05:30", air=10).until("2026-12-27 06:55")
        r.sim.link_ok = False
        r.until("2026-12-27 07:20"); self.assertEqual(r.sim.on, 1)
        r.sim.link_ok = True
        r.until("2026-12-27 07:22"); self.assertEqual(r.sim.on, 0)

    def test_ignored_on_command_stops_trying(self):
        r = Rig(air=15); r.deaf = True
        r.until("2026-12-26 23:00")
        self.assertTrue(r.said("did not accept"))
        self.assertEqual(r.core.s["expected"], 0); self.assertIsNone(r.core.s["pending"])

    def test_failure_to_light(self):
        r = Rig(air=15); r.sim.lights = False
        r.until("2026-12-26 23:00")
        self.assertEqual([d for _, d in r.switches()], [1, 0]); self.assertTrue(r.core.s["lockout"])

    def test_fault_blocks_restart(self):
        r = Rig(air=15).until("2026-12-26 20:20"); r.sim.err = 3
        r.until("2026-12-26 20:22"); r.sim.err = 0
        r.until("2026-12-26 23:00")
        self.assertEqual([d for _, d in r.switches()], [1, 0])

    def test_battery_dip_blocks_next_start_only(self):
        r = Rig(air=20); r.sim.dip = 10.1
        r.until("2026-12-27 06:00")
        self.assertEqual([d for _, d in r.switches()], [1, 0]); self.assertTrue(r.said("10.1 V"))

    def test_restart_keeps_ownership(self):
        r = Rig(air=15).until("2026-12-26 20:20")
        r.core = core.Core(r.core.cfg, r.core.s, r.now, r.core.log)
        r.until("2026-12-26 20:25")
        self.assertIsNone(r.core.s["paused"]); self.assertTrue(r.core.auto_heating())

    def test_closing_is_not_a_manual_change(self):
        r = Rig(air=15).until("2026-12-26 20:20")
        r.core.shut_down(r.now)
        r.core.observe_heater(r.now, asyncio.run(r.sim.heater([(3, 0)])))
        self.assertIsNone(r.core.s["paused"]); self.assertEqual(r.core.s["expected"], 0)

    def test_disabling_turns_off(self):
        r = Rig(air=15).until("2026-12-26 20:20")
        r.core.set_config(r.now, {**r.core.cfg, "enabled": False})
        r.until("2026-12-26 20:22"); self.assertEqual(r.sim.on, 0)

    def test_level_applied(self):
        r = Rig(air=15, level=3).until("2026-12-26 20:20")
        self.assertEqual(r.sim.level, 3)


class Settings(unittest.TestCase):
    def test_bad_values(self):
        for bad in ({"on_below": 27}, {"level": 1.5}, {"nope": 1}, {"enabled": 1}, {"poll_s": float("nan")},
                    {"schedule": [{"start": "25:00", "end": "07:00", "days": [0]}]},
                    {"schedule": [{"start": "20:00", "end": "07:00", "days": []}]}, {"heater_addr": "x"}):
            with self.assertRaises(ValueError, msg=bad):
                core.validate({**core.defaults(), **bad})

    def test_real_frames(self):
        for h, on, step, v in (("aa6601010003640001010081 00a1001c000000a8", 1, 3, 12.9),
                               ("aa6601000000000000000000000000 1c0000001c", 0, 0, 0.0),
                               ("aa66010100026400010100 6f0035001c00000029", 1, 2, 11.1)):
            s = parse(bytes.fromhex(h)); self.assertEqual((s["on"], s["step"], s["V"]), (on, step, v))
        with self.assertRaises(RuntimeError):
            parse(bytes.fromhex("aa6601010003640001010081 00a1001c000000a9"))


if __name__ == "__main__":
    unittest.main()
