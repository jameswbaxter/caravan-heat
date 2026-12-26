"""Minimal legacy (gen 1, AA55/AA66) heater client for bench tests.

usage: heater.py ADDR status
       heater.py ADDR send CMD DATA [CMD DATA ...]
"""
import asyncio, sys, time
from bleak import BleakClient, BleakScanner

CH = "0000ffe1-0000-1000-8000-00805f9b34fb"
PASSKEY = 1234


def frame(cmd, data=0, pk=PASSKEY):
    f = bytearray([0xAA, 0x55, pk // 100, pk % 100, cmd, data & 0xFF, (data >> 8) & 0xFF, 0])
    f[7] = sum(f[2:7]) & 0xFF
    return bytes(f)


def decode(d):
    if len(d) < 18 or d[0] != 0xAA:
        return ""
    return (f"onOff={d[3]} step={d[5]} mode={d[8]} lvl={d[9]} "
            f"V={(d[12] << 8 | d[11]) / 10} shell={d[14] << 8 | d[13]} room={d[16] << 8 | d[15]} err={d[17]}")


async def run(addr, cmds):
    dev = await BleakScanner.find_device_by_address(addr, timeout=20)
    if not dev:
        print(time.strftime("%H:%M:%S"), "not found"); return
    async with BleakClient(dev, timeout=20) as c:
        got = [0]

        def on(_, d):
            got[0] += 1
            print(time.strftime("%H:%M:%S"), "RX", len(d), d.hex(" "), decode(d))
        notifying = False
        for attempt in range(4):
            try:
                await c.start_notify(CH, on, bluez={"use_start_notify": attempt % 2 == 0})
                notifying = True
                break
            except Exception as e:
                print(time.strftime("%H:%M:%S"), "notify attempt", attempt, "failed:", e)
                await asyncio.sleep(1.5)
        for cmd, data in cmds:
            f = frame(cmd, data)
            print(time.strftime("%H:%M:%S"), "TX", f"cmd={cmd} data={data}", f.hex(" "))
            await c.write_gatt_char(CH, f, response=False)
            n0 = got[0]
            await asyncio.sleep(2.5)
            if not notifying or got[0] == n0:
                d = await c.read_gatt_char(CH)
                print(time.strftime("%H:%M:%S"), "READ", len(d), bytes(d).hex(" "), decode(d))


if __name__ == "__main__":
    addr, op, *rest = sys.argv[1:]
    cmds = [(1, 0)] if op == "status" else [(int(rest[i]), int(rest[i + 1])) for i in range(0, len(rest), 2)]
    asyncio.run(run(addr, cmds))
