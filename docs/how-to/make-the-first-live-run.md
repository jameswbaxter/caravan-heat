---
id: AH-HOW-make-the-first-live-run
title: "Make the first live run"
status: current
status_since: 2026-12-26
summary: "Connect the app to the real heater and thermometer, light and stop the heater once by hand, then hand it one evening of automatic heating while someone is awake."
last_verified: 2026-12-26
---

# Make the first live run

## Before you start

- A working carbon monoxide alarm in the caravan, and someone there and awake for the whole run.
- The Govee and AirHeaterBLE apps force-stopped, and any laptop controller closed.
- The phone charging, in the caravan.
- The caravan battery monitor's app open, to watch the voltage while the heater lights.

## Steps

1. Open **Caravan Heat**, allow **Nearby devices** and notifications, and tap **Allow** on the battery warning.
2. In **Settings → Devices**, tap **Find devices nearby**, choose the heater and the thermometer, and tap **Save**.
3. On the **Heat** tab, wait for a temperature and "Heater off".
4. Lock the phone for 5 minutes, then check that the reading time has moved on.
5. Tap **Turn on**. Watch it go through lighting to heating, and note the lowest voltage on the battery monitor.
6. Tap **Turn off**, and wait for "Heater off" after the cooldown.
7. Turn on **Automatic heating** for one evening, and stay awake for at least one start and one stop.

## How to know it worked

- Step 4 shows a reading less than 2 minutes old, so the thermometer is heard with the screen off.
- Step 5 reaches "heating" in about 4 minutes, with no fault.
- The activity list shows "Heater confirmed on" and "Heater confirmed off" for each change.
- If the battery monitor stays above about 12.3 V while the heater reports under 11 V, the loss is in the wiring. Check the fuse holder, connectors and earth before using the heater again.
- If no temperature appears, check that the Govee app is not connected to the thermometer.
