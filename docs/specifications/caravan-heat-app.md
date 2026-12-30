---
id: AH-SPEC-caravan-heat-app
title: "Caravan Heat Android app"
status: current
status_since: 2026-12-26
summary: "What the Caravan Heat app shows and does: the Heat and Settings tabs, the widget and notifications, when it turns the heater on and off, its safety rules, and what it stores."
last_verified: 2026-12-30
relations:
  traces_to:
    - AH-SPEC-airheater-ble-protocol
    - AH-DR-0001
    - AH-DR-0002
    - AH-DR-0003
    - AH-DR-0004
---

# Caravan Heat Android app

## Scope

Caravan Heat (`caravan.heat`) heats one caravan with one legacy generation 1 diesel heater and one Govee H5075 thermometer. It runs on Android 12 (API 31) and later. It speaks the protocol in [AH-SPEC-airheater-ble-protocol](airheater-ble-protocol.md). The source is under [`android/`](../../android/).

On a Pixel 10 Pro XL it reads the real heater and thermometer. **Turn on** and **Turn off** have worked on the real heater. The automatic rules have run against a simulated heater only.

## Behavior

![The Heat tab while heating, the Settings tab, and the Heat tab in the dark theme with automatic starts blocked](../images/screens.png)

### Heat tab

- The Govee's temperature, large, with one line saying what the app is doing or waiting for, the heater's state and supply voltage, and the time of the last reading.
- A switch for automatic heating, with the current or next scheduled period.
- **Turn on** and **Turn off**, which pause automatic heating ([AH-DR-0003](../decisions/0003-a-manual-change-pauses-automatic-heating.md)). **Back to automatic** shows while paused.
- A history chart covering up to 7 days, with each heater run shaded and its on and off times above it where they fit. Dragging sideways scrolls, pinching zooms from 15 minutes to 7 days, and buttons set common ranges. **Latest** returns to the newest reading.
- The 6 newest activity entries, with **Show more** for up to 40.
- Warnings for missing Bluetooth permission, Bluetooth off, battery limits, and blocked starts.

### Settings tab

- Schedule periods, each with a start, an end and the days it starts on. An end at or before the start is on the next day. Periods that touch count as one.
- Temperatures, power level, timings, safety limits, heater passkey and both device addresses.
- **Find devices nearby** lists heaters named `BYD-` or `BAC-` and thermometers named `GVH5075`.
- Changes apply when **Save** is tapped, which also closes the keyboard. A value out of range is refused with the reason.

| Setting | Default |
|---|---|
| Schedule | 20:00 to 07:00, every day |
| Turn on at or below | 23 °C |
| Turn off at or above | 27 °C |
| Power level | 1 |
| Don't start with less than this left in the schedule | 60 min |
| Stay off at least | 30 min |
| Check every | 60 s |
| Turn off if the thermometer is silent for | 5 min |
| Give up if not heating after | 10 min |
| Block more starts if lighting drops the battery below | 10.5 V |
| Turn off if the phone is unplugged and below | 15% |
| Go back to automatic at the next scheduled start | on |

### Control cycle

- Each cycle listens for the thermometer for up to 25 seconds, connects to the heater and reads its status, then decides. The thermometer is skipped while a command is waiting, so **Turn off** is not held up by it. A command is followed by another status read.
- It starts the heater when automatic heating is on and not paused, starts are not blocked, a scheduled period has enough time left, the temperature is at or below the lower limit, the heater is idle, and the minimum off time has passed.
- It stops the heater at the upper limit, at the end of the schedule, and for the reasons in [AH-DR-0004](../decisions/0004-unclear-or-unsafe-states-end-with-the-heater-off.md).
- Turning automatic heating off stops a run that the app started.

### Background, notifications and widget

- A foreground service runs during scheduled periods while automatic heating is on, while the heater was last seen on with automatic heating on, while a command is waiting, or while the app is open. It starts again after being killed, and after a phone restart or app update if it is needed.
- Outside the schedule, once the heater is confirmed off, the service stops. There is then no Bluetooth, wake lock, permanent notification or temperature history. One exact alarm wakes the app at the next scheduled start, and is set again after a restart, an app update or a clock or time zone change.
- A heater switched on by hand while the app is asleep is noticed when the app is opened or at the next scheduled start. At a scheduled start, automatic heating takes it over.
- The service's notification shows the temperature and state, with **Turn off** while the heater is on.
- A separate alert appears when starts are blocked, and when the heater was last seen running and has been out of reach for 5 minutes.
- One 4×1 widget shows the same, or when the app will next wake, with **Turn off** while the heater is on. It has no control that turns the heater on.

### Stored data

- `shared_prefs/heat.xml`: settings, and the controller's memory of what it asked for.
- `files/readings.csv`: time, temperature, heater on, run step, voltage, fault and humidity for each cycle.
- `files/activity.txt`: what the app did and why.
- Nothing leaves the phone. The app has no internet permission.
