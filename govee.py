"""Listen for Govee H5075 adverts. usage: govee.py ADDR [SECONDS]"""
import asyncio, sys, time
from bleak import BleakScanner

COMPANY = 0xEC88


def decode(d):
    """bytes 1-3: big-endian, sign bit + temp*10000 + humidity*10; byte 4: battery %."""
    raw = int.from_bytes(d[1:4], "big")
    sign = -1 if raw & 0x800000 else 1
    raw &= 0x7FFFFF
    return sign * (raw // 1000) / 10, (raw % 1000) / 10, d[4]


async def main(addr, secs):
    last = [None]

    def on(dev, adv):
        d = adv.manufacturer_data.get(COMPANY)
        if dev.address != addr or not d or len(d) < 5:
            return
        v = decode(d)
        if v != last[0]:
            last[0] = v
            print(time.strftime("%H:%M:%S"), f"temp={v[0]}C hum={v[1]}% batt={v[2]}% rssi={adv.rssi} raw={d.hex()}", flush=True)

    async with BleakScanner(on):
        await asyncio.sleep(secs)
    if last[0] is None:
        print("no adverts heard")


if __name__ == "__main__":
    asyncio.run(main(sys.argv[1], float(sys.argv[2]) if len(sys.argv) > 2 else 45))
