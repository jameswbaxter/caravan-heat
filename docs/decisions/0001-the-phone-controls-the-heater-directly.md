---
id: AH-DR-0001
title: "The phone controls the heater directly"
status: current
status_since: 2026-12-26
summary: "The Android app talks to the heater and thermometer itself from a foreground service, so the phone stays in the caravan while heating is scheduled. A laptop or ESP32 controller with the phone as a remote was set aside."
last_verified: 2026-12-30
relations:
  traces_to:
    - AH-SPEC-airheater-ble-protocol
---

# The phone controls the heater directly

## Context

The heater's own timer did not fire in two tests, so something else must send on and off at the right time ([AH-SPEC-airheater-ble-protocol](../specifications/airheater-ble-protocol.md)). The candidates were the phone, a laptop, and an ESP32 board in the caravan. The heater takes one Bluetooth connection at a time.

## Decision

- The Android app runs the control rules itself, in a `connectedDevice` foreground service with a permanent notification while it runs.
- The service holds a partial wake lock during a scheduled period and while the heater is on. An exact alarm restarts it if Android kills it.
- Outside the schedule with the heater off, the service stops to save the phone's battery, and an exact alarm starts it at the next period.
- The rules live in `caravan.heat.core`, with no Android code, so they run in unit tests against a simulated heater. The laptop version in [`controller/`](../../controller/) has the same rules in Python.

## Consequences

- No hardware to buy or wire, and no internet or home network involved.
- The phone must stay in the caravan while heating is scheduled.
- **If the phone dies, leaves or loses Bluetooth while the heater is on, the heater keeps running.** Nothing in the heater acts as a cut-off. The app turns the heater off when the phone battery is low, and warns after 5 minutes without contact, which reduces this risk and does not remove it.
