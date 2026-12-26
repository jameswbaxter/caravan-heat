"""Read-only probe: connect, subscribe, send status query (cmd 1) only."""
import asyncio, sys
from bleak import BleakClient, BleakScanner

ADDR = sys.argv[1]
CH = "0000ffe1-0000-1000-8000-00805f9b34fb"
KEY = b"password"


def legacy(cmd, data=0, pk=1234):
    f = bytearray([0xAA, 0x55, pk // 100, pk % 100, cmd, data & 0xFF, data >> 8, 0])
    f[7] = sum(f[2:7]) & 0xFF
    return bytes(f)


def xor8(b):
    return bytes(x ^ KEY[i % 8] for i, x in enumerate(b))


async def main():
    dev = await BleakScanner.find_device_by_address(ADDR, timeout=15)
    if not dev:
        print("not found"); return
    async with BleakClient(dev, timeout=20) as c:
        for s in []:
            print("svc", s.uuid)
            for ch in s.characteristics:
                print("   ", ch.uuid, ch.properties)

        def on(_, d: bytearray):
            print("RX", len(d), d.hex(" "))
            print("   xor'password':", xor8(d).hex(" "))

        await c.start_notify(CH, on, bluez={"use_start_notify": True})
        await asyncio.sleep(2)  # catch any unsolicited handshake (AA 77)
        for name, frame in [("plain", legacy(1)), ("xor", xor8(legacy(1)))]:
            print("TX", name, frame.hex(" "))
            await c.write_gatt_char(CH, frame, response=False)
            await asyncio.sleep(4)
        await c.stop_notify(CH)


asyncio.run(main())
