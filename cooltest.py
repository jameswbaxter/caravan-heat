"""Cooling test: heater off, take the peak that follows as the maximum, relight at peak - DROP.

usage: cooltest.py HEATER_ADDR GOVEE_ADDR CSV
"""
import asyncio, csv, sys, time
from bleak import BleakClient, BleakScanner
from govee import COMPANY, decode as govee_decode
from heater import CH, frame

DROP = 4.0
MAX_OFF = 6 * 3600              # give up measuring; heater stays off


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


def peak_and_current(hist):
    """Highest and latest median of 3 consecutive readings, so one stray reading can't decide."""
    v = [t for _, t in hist]
    m = [sorted(v[i - 2:i + 1])[1] for i in range(2, len(v))]
    return (max(m), m[-1]) if m else (None, None)


async def temperature(addr, secs=20):
    got = []

    def on(dev, adv):
        d = adv.manufacturer_data.get(COMPANY)
        if dev.address == addr and d and len(d) >= 5:
            got.append(govee_decode(d))
    async with BleakScanner(on):
        await asyncio.sleep(secs)
    return got[-1] if got else None


async def heater_once(addr, cmds):
    dev = await BleakScanner.find_device_by_address(addr, timeout=15)
    if not dev:
        raise RuntimeError("heater not found")
    rx = []
    async with BleakClient(dev, timeout=20) as c:
        await c.start_notify(CH, lambda _, d: rx.append(bytes(d)), bluez={"use_start_notify": True})
        for cmd, data in cmds:
            await c.write_gatt_char(CH, frame(cmd, data), response=False)
            await asyncio.sleep(2.5)
    if not rx or len(rx[-1]) < 18 or rx[-1][:2] != b"\xaa\x66":
        raise RuntimeError("no status reply")
    d = rx[-1]
    return {"on": d[3], "step": d[5], "V": (d[12] << 8 | d[11]) / 10, "err": d[17]}


async def heater(addr, cmds=(), tries=8):
    for i in range(tries):
        try:
            return await heater_once(addr, [*cmds, (1, 0)])
        except Exception as e:
            log(f"heater attempt {i + 1} failed: {e!r}")
            await asyncio.sleep(5)
    return None


async def power(addr, want):
    for _ in range(3):
        s = await heater(addr, [(3, want)])
        if s and s["on"] == want:
            return s
    return None


async def main(haddr, gaddr, path):
    with open(path, "a", newline="") as f:
        out = csv.writer(f)
        hist = []

        async def sample(phase):
            t0 = time.time()
            try:
                r = await temperature(gaddr)
            except Exception as e:
                log(f"scan failed: {e!r}"); r = None
            now = time.time()
            if r:
                hist.append((now, r[0]))
                out.writerow([time.strftime("%F %T"), phase, r[0], r[1]]); f.flush()
            else:
                log("no thermometer reading")
            await asyncio.sleep(max(0, 60 - (time.time() - t0)))
            return r and r[0]

        s = await heater(haddr)
        log("start", s)
        if not s or s["on"] != 1 or s["err"]:
            log("ABORT: heater not running cleanly"); return
        s = await power(haddr, 0)
        log("OFF", s)
        if not s:
            log("ABORT: could not confirm heater off"); return
        off = time.time()
        hist.clear()
        announced = False
        while True:
            t = await sample("off")
            peak, cur = peak_and_current(hist)
            if t is not None and cur is not None:
                if not announced and cur <= peak - 0.3:
                    announced = True
                    log(f"PEAK {peak:.1f}, relight at {peak - DROP:.1f}")
                if cur <= peak - DROP:
                    break
            if time.time() - off > MAX_OFF:
                log("6 h without reaching lower bound; heater left OFF"); return
        log(f"reached lower after {(time.time() - off) / 60:.0f} min")
        for _ in range(20):                       # never relight during cooldown
            s = await heater(haddr)
            if s and s["on"] == 0 and s["step"] == 0:
                break
            await asyncio.sleep(30)
        else:
            log("ABORT: cooldown not confirmed, heater left off", s); return
        s = await power(haddr, 1)
        log("ON", s)
        for _ in range(20):
            await sample("relight")
            s = await heater(haddr)
            if s and (s["err"] or s["on"] != 1):
                log("RELIGHT PROBLEM", s); return
            if s and s["step"] == 3:
                log("HEATING", s); return
        log("RELIGHT NOT CONFIRMED", s)


if __name__ == "__main__":
    asyncio.run(main(*sys.argv[1:4]))
