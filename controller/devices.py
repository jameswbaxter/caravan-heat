"""Real and simulated heater + thermometer. Each has temperature(stop) and heater(cmds)."""
import asyncio, random
from datetime import datetime


class Live:
    def __init__(self, cfg):
        self.cfg = cfg                       # callable returning the current settings

    async def temperature(self, stop):
        from bleak import BleakScanner
        from govee import COMPANY, decode
        got, addr = [], self.cfg()["govee_addr"]

        def on(dev, adv):
            d = adv.manufacturer_data.get(COMPANY)
            if dev.address == addr and d and len(d) >= 5:
                got.append(decode(d))
        async with BleakScanner(on):
            for _ in range(20):              # wakes early when the app sends a command
                if stop():
                    break
                await asyncio.sleep(1)
        return got[-1][:2] if got else None

    async def heater(self, cmds=()):
        for attempt in range(3):             # the heater often drops the first connection
            try:
                return await asyncio.wait_for(self._once([*cmds, (1, 0)]), 50)
            except Exception as e:
                err = e
                await asyncio.sleep(3)
        print("heater unreachable:", repr(err), flush=True)
        return None

    async def _once(self, cmds):
        from bleak import BleakClient, BleakScanner
        from heater import CH, frame
        cfg = self.cfg()
        dev = await BleakScanner.find_device_by_address(cfg["heater_addr"], timeout=12)
        if not dev:
            raise RuntimeError("not found")
        rx = []
        async with BleakClient(dev, timeout=15) as c:
            await c.start_notify(CH, lambda _, d: rx.append(bytes(d)), bluez={"use_start_notify": True})
            for cmd, data in cmds:
                rx.clear()
                await c.write_gatt_char(CH, frame(cmd, data, cfg["passkey"]), response=False)
                await asyncio.sleep(2.5)
        return parse(rx[-1] if rx else b"")


def parse(d):
    """Short AA66 status frame that answers a status query. Checksum covers bytes 3-18, not the echoed command."""
    if len(d) != 20 or d[:3] != b"\xaa\x66\x01" or d[19] != sum(d[3:19]) & 0xFF:
        raise RuntimeError("no valid status reply")
    return {"on": d[3], "step": d[5], "mode": d[8], "level": d[9], "V": (d[12] << 8 | d[11]) / 10,
            "shell": d[14] << 8 | d[13], "err": d[17]}


class Sim:
    """Heater timings from the live tests; caravan warmth tuned roughly to the 25 December log."""

    def __init__(self, clock, air=24.0, outside=15.0):
        self.clock, self.air, self.walls, self.outside = clock, air, air - 0.5, outside
        self.t = clock()
        self.on, self.step, self.since, self.level = 0, 0, self.t, 1
        self.sensor_ok = self.link_ok = self.lights = True
        self.dip, self.err, self.sent = 10.8, 0, []

    def advance(self):
        now = self.clock()
        while self.t < now:
            dt = min(30, now - self.t)
            self.t += dt
            age = self.t - self.since
            if self.on:
                self.step = 1 if age < 10 else 2 if age < 240 or not self.lights else 3
            elif self.step:
                self.step = 4 if age < 240 else 0
            heat = 14 + 3 * (self.level - 1) if self.step == 3 else 3 if self.step == 4 else 0
            h = dt / 3600
            leak = 5.0 * (self.air - self.walls)
            self.air += h * (heat - leak - 0.15 * (self.air - self.outside))
            self.walls += h * (leak * 0.16 - 0.05 * (self.walls - self.outside))

    async def temperature(self, stop=None):
        self.advance()
        return (round(self.air, 1), 50.0) if self.sensor_ok else None

    async def heater(self, cmds=()):
        self.advance()
        if not self.link_ok:
            return None
        for cmd, data in cmds:
            self.sent.append((self.t, cmd, data))
            if cmd == 3 and data != self.on:
                self.on, self.since, self.step = data, self.t, 1 if data else 4
            if cmd == 4:
                self.level = data
        idle = not self.on and not self.step
        return {"on": self.on, "step": self.step, "mode": 0 if idle else 1, "level": 0 if idle else self.level,
                "V": 0.0 if idle else self.dip if self.step == 2 else 12.8,
                "shell": 0 if idle else 160, "err": self.err}
