---
id: AH-SPEC-airheater-ble-protocol
title: "AirHeaterBLE diesel heater Bluetooth protocol"
status: current
status_since: 2026-12-26
summary: "How the AirHeaterBLE app finds, authenticates and controls a diesel air heater over BLE, across its three protocol generations, with the timer (scheduled on/off) commands and the live test results."
last_verified: 2026-12-26
---

# AirHeaterBLE diesel heater Bluetooth protocol

## Scope

Reverse engineered from **AirHeaterBLE 2.2.000** (`com.clj.airheater`, versionCode 22000),
pulled from the phone with `adb` on 2026-12-24 and decompiled with jadx 1.5.7.

The APK is a DCloud **uni-app**: the Java is only the framework shell. All device logic is
JavaScript in `assets/apps/__UNI__9A3735B/www/app-service.js` (2.5 MB, minified). Source
file names survive in the log calls (`"at common/bluetooth/version/2.1/encrypt.js:20"`),
which is how the modules below were located:

| Module | What it holds |
|---|---|
| `common/bluetooth/BluetoothManager.js` | scan filter, GATT UUIDs, deviceSn extraction |
| `common/bluetooth/useBluetooth.js` | legacy frame builder, protocol-version detection, v2 XOR |
| `common/bluetooth/parseBluetoothData.js` | legacy status decoding (AA55 / AA66) |
| `common/bluetooth/version/2.1/*.js` | the "2.1" protocol: frame, encryption, timers, settings |
| `pages-home/time/index.vue` | the timer screen (both protocol families) |

**Checked against one real heater, on 2026-12-24.** It is legacy generation 1: plain
`AA 55` requests, plain 20-byte `AA 66` replies. The GATT layout, the status frame and power
on and off are confirmed. Its timer, temperature mode and Auto Start/Stop were tried and did
not do what the app's code suggests; see the live test log below. Generations 2 and 3 are
described from the app's code only.

## Behavior

### Discovery and GATT

- The scan accepts names starting with `BYD-MD-`, `BYD-`, `BAC-` (and `BYDOTA-`/`BACOTA-` in OTA mode).
- `deviceSn` is the MAC without colons on Android. Elsewhere it is the part of the name after the last `-` if that part is ≥ 12 characters.

| Role | UUID |
|---|---|
| Control service | `FFE0` |
| Write **and** notify | `FFE1` (HM-10 style, one characteristic) |
| YModem OTA | service `FFF0`, notify `FFF1`, write `FFF2` |
| OTA (WCH) | service `FEE0`, characteristic `FEE1` |

All are 16-bit UUIDs on the Bluetooth base UUID, `0000xxxx-0000-1000-8000-00805f9b34fb`.

### Protocol generations

The app tells the generations apart by the first reply (`checkBtVersion`):

| App name | Reply starts | Frame |
|---|---|---|
| `deviceVersion 1` | `AA` (`AA 55` or `AA 66`) | 8-byte legacy, plain |
| `deviceVersion 2` | neither, but XOR-decrypts to `AA 55`/`AA 66` | 8-byte legacy, XOR `"password"` |
| `deviceVersion 3` ("2.1") | `AA 77` handshake | `FE AA` variable-length, double XOR |

Community libraries ([diesel-heater-ble], [vevor-ble-bridge]) cover generations 1–2. None
of the descriptions found mention generation 3's `FE AA` frame or the timer commands.

### Legacy frame (generations 1 and 2)

Request, 8 bytes:

```
AA 55  pk_hi pk_lo  cmd  data_lo data_hi  sum
```

- `pk_hi = passkey / 100`, `pk_lo = passkey % 100`. The default passkey is **1234**.
- `sum = (b2 + b3 + b4 + b5 + b6) & 0xFF`.
- Generation 2 XORs each 8-byte block with the ASCII bytes of `password` (for both requests and replies).

| cmd | Meaning | data |
|---|---|---|
| 1 | status query | 0 |
| 3 | power | 1 = on, 0 = off |
| 10 | **set heater clock** | minutes since midnight (`60·h + m`) |
| 11 | **timer start time** | minutes since midnight |
| 12 | **timer run duration** | minutes; 0 = "Max" (run until stopped) |
| 13 | **timer enable** | 1 = on, 0 = off |
| 14–17, 19–23 | settings (level, temperature, units, altitude, and so on) | not mapped yet |

The app sends `cmd 10` with the phone's time whenever the timer screen opens, so the
heater's clock is kept by the heater itself.

#### Status reply

`AA 55` short form: `onOff` at byte 3, error at byte 4 (`AA 66`: byte 17), `runStep` at byte 5,
altitude at bytes 6–7, `runM` (mode: 1 = level, 2 = temperature) at byte 8, level/target at bytes 9–10,
voltage ×10 at bytes 11–12, shell temperature at bytes 13–14, room temperature at bytes 15–16.

`AA 66` long form (about 48 bytes) adds the timer state:

| Bytes | Field | Meaning |
|---|---|---|
| 19–20 | `sttime` | heater clock, minutes (big-endian) |
| 21–22 | `autotime` | timer start, minutes (big-endian) |
| 23–24 | `runTi` | timer duration, minutes (big-endian) |
| 25 | `isAuto` | timer enabled |
| 28 | `tankvolume` | |
| 29 | `oilpumptype` | |
| 44 | `motherboardVersion` | |

Note that the long form is **big-endian**, while the request's data field is little-endian.

**So the app gives a generation 1/2 heater one daily timer: one start time and one duration.** On the real generation 1 heater it did not fire.

#### Observed on the real heater (2026-12-24)

Request `aa 55 0c 22 01 00 00 2f` (status, passkey 1234). Reply, plain, 20 bytes:

```
aa 66 01 01 00 03 64 00 01 01 00 81 00 a6 00 1c 00 00 00 ad
```

| Bytes | Value | Meaning |
|---|---|---|
| 3 | 01 | onOff: running |
| 5 | 03 | runStep 3 |
| 6–7 | 0x0064 | altitude 100 (little-endian) |
| 8 | 01 | runM 1 = level mode |
| 9 | 01 | level 1 |
| 11–12 | 0x0081 | 12.9 V (0 when idle) |
| 13–14 | 0x00a6 | shell temperature 166 |
| 15–16 | 0x001c | room temperature 28 |
| 17 | 00 | error code (AA66) none |

Byte 19 is the low byte of the sum of bytes 3 to 18. It leaves out the echoed command at byte 2.

The reply is the **short** form: it ends at byte 19, before the long form's timer fields
(bytes 19–25), so the timer state cannot be read back from this status reply.

BlueZ note: subscribing through `AcquireNotify` fails with "Unlikely Error". Use
`StartNotify` (bleak: `bluez={"use_start_notify": True}`).

### "2.1" frame (generation 3)

```
offset 0  1  2    3    4      5      6     7     [8 9]       data…   last
       FE AA ver  pkg  len_lo len_hi cmd_1 cmd_2 [mesh id]   …       sum
```

- `ver` is `00` for heaters and `0A` for the AC variant. `pkg` is `00`.
- `len` is the total frame length, little-endian.
- `sum` is the low byte of the sum of every earlier byte.
- Before sending, the whole frame is XORed with the ASCII bytes of `passwordA2409PW` (repeating), and then with the uppercased `deviceSn` (the MAC without colons, repeating). Replies are decrypted the same way.
- Replies set the high bit of `cmd_1` (`0x80 | cmd_1`). Multi-byte fields are little-endian.

| cmd_1/cmd_2 | Meaning |
|---|---|
| 06/00 | auth: password as `pw % 100`, `pw / 100`. Reply byte 8 = 1 means OK. |
| 00/00 | status |
| 01/00, 01/01 | run commands: `run_mode`, `run_param`, `remain_run_time` (LE16) |
| **02/00** | **read timers** (9-byte request) |
| **02/02** | **write one timer slot** |
| 03/00 | read settings |
| 03/01 | write settings, which also sets the clock: `current_time = 60·h + m + 0x8000`, plus year, month, day and weekday in the fields that are otherwise temp_comp, language, oil_volume and pump_model |

#### Timer read reply (02/00)

- Byte 8: low nibble `timer_total` (number of slots, up to 15), high nibble `schedule_type`.
- Then one record per slot, 8 bytes each, starting at byte 9:

| Offset in record | Field |
|---|---|
| 0 | `is_enabled`: 0/1 for duration mode, 128/129 for start/end mode (off/on) |
| 1 | `week` |
| 2 | start hour |
| 3 | start minute |
| 4–5 | `run_time_m` LE16, or end hour and end minute in start/end mode |
| 6 | `run_mode` |
| 7 | `run_param` (level or temperature) |

With `schedule_type == 1` ("MULTI_WEEKLY") a record is 6 bytes and has no mode or param.

`week` values:

| Value | Meaning |
|---|---|
| 255 | every day |
| 0 or 254 | once |
| otherwise | bitmask, bit 0 = Monday … bit 6 = Sunday |

#### Timer write (02/02)

```
byte 8        timer_total, with schedule_type << 4 when it is set
byte 9        timer_index        (only if timer_total > 1)
then          is_enabled, week, HH, MM, run_lo, run_hi (or endHH, endMM), run_mode, run_param
```

Each write replaces one slot. With `timer_total == 1` the app forces `week = 255` (daily).

The app shows four UI modes, chosen from what the heater reports:

- `SINGLE_DAILY`
- `SINGLE_DAILY_START_END`
- `MULTI_WEEKLY` (`schedule_type == 1`)
- `MULTI_WEEKLY_START_END`

### Open questions

1. Does a timer set from AirHeaterBLE itself fire? The app sends the same frames that failed here.
2. What do the setting commands 14 to 23 accept?

[diesel-heater-ble]: https://pypi.org/project/diesel-heater-ble/
[vevor-ble-bridge]: https://www.github.com/bderleta/vevor-ble-bridge

### Live test log (2026-12-24)

- The app's own name table (`Xc` in `parseBluetoothData.js`) confirms the legacy commands: 0/1 readData, 2 setMode, 3 onOff, 4 setGearOrTemp, 5 setModeData, 6 pumpOil, 10 setTime, 11 setAutoStartTime, 12 setAutoDuration, 13 setAutoSwitch, 14 setLanguage, 15 setTempUnit, 16 setTankSize, 17 setPumpType, 18 setAutoStartStop, 19 setAltUnit, 20 setTempOffset, 21 setBacklight, 22 setGearComp, 23 enterOTA.
- A plain `AA 55`/`AA 66` reply is always parsed as the **short** frame (`AA66Or55Old`), which has no timer fields. The timer readback (`isAuto`, `autotime`, `runTi`) exists only in the long frame, which the app parses only for encrypted gen 2 heaters.
- Every command gets a status reply whose byte 2 echoes the command number. cmds 10–13 were accepted this way.
- **Timer test 1:** at 22:02 the clock was set, start 22:15, duration 10, timer enabled, then the heater was switched off (cmd 3 = 0). It went to run step 4 (cooling), then 0. **The heater did not start at 22:15** (seen by eye).
- With the heater fully off, replies are all zero except the room temperature: the main board looks asleep.
- From about 22:30 the heater accepted a connection and then dropped it within a second, every time, including after clearing the BlueZ cache.
- **Timer test 2:** clock set, start 22:32, duration 10, enabled, sent while the main board was idle. **It did not start** (seen by eye). Timers set through cmds 10-13 have failed 2 out of 2; a timer set from AirHeaterBLE itself has not been tried.
- **Power on (cmd 3 = 1)** works from idle: ignition (step 2) from 22:38, heating (step 3) at 22:42. Supply dipped from 13.1 V to 10.6 V during ignition and recovered to 12.6 V.
- The dropped connections cleared up without a known cause. Clients must retry and confirm the result with a status read.
- **Temperature mode (cmd 2 = 2, cmd 4 = 20):** accepted. Byte 9 = target, byte 10 = 0, which the app displays as level 1. With the reported room temperature at 28 it kept burning, shell steady at 161-164: no cooler than level 1.
- **Auto Start/Stop (cmd 18 = 1)** in temperature mode, target 20, room 28: **no shutdown in 13 minutes** (27 polls, none missed). The short frame has no field showing whether the switch is on.
- The reported room temperature (bytes 15-16) read 28 in every reply from 22:01 to 23:06, with the heater on and off. It may not be a live room reading; check it against a thermometer.
- **External thermometer:** a Govee H5075 is readable from its adverts alone, no connection (`govee.py`). At 23:21-23:22, just after being moved, it read 25.3 rising to 25.5 while the heater still reported 28.

### Cooling test (2026-12-24 to 2026-12-25)

Data: `cooltest-2026-12-24.csv`. Heater confirmed off at 23:30:50, step 4 (cooling).

- The peak fell in a gap in the readings (23:28-23:35): the Govee stops advertising while its phone app is connected. First reading after the gap: 27.0.
- The heater was switched by hand overnight. Its user confirmed that warming means on and cooling means off; the times below are inferred from the temperature, not from heater status.

| Period | Heater | Temperature | Rate |
|---|---|---|---|
| 23:35-23:45 | off (confirmed 23:30) | 27.0 to 26.0 | -6.8 C/h |
| 23:45-00:07 | off | 25.9 to 25.0 | -2.7 C/h |
| 00:08-00:38 | on (inferred) | 25.1 to 26.8 | +3.3 C/h |
| 00:38-02:00 | on (inferred) | 26.9 to 28.3 | +1.0 C/h |
| 02:18-02:48 | off (inferred) | 28.4 to 27.9 | -1.1 C/h |
| 02:48-03:38 | off (inferred) | 27.9 to 27.2 | -0.8 C/h |
| 03:38-05:30 | unclear | level, 27.2-27.5 | 0 |

- Cooling was much slower after two hours of heating than after the first switch-off. Heater level overnight and outside temperature were not recorded.
- The heater can be switched by hand at any time, so a controller needs a rule for manual changes.
- The lower bound (22.9) was not reached in 6 h, so the script ended at 05:31 with no relight. The relight path is untested.
- 2026-12-26 11:57: heater idle, no fault, still reporting room 28 while the Govee read 25.3-25.4.
- A controller must poll the heater state as well as the temperature, in every phase.
