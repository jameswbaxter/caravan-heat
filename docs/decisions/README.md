<!-- headwater:generated shelf_index. `headwater generate` writes this file, and `headwater generate --check` holds it. Edit the corpus, not this file. -->

# Decision records

The documents on this shelf, in the reading order this corpus derives.

- [The phone controls the heater directly](0001-the-phone-controls-the-heater-directly.md) — The Android app talks to the heater and thermometer itself from a foreground service, so the phone stays in the caravan while heating is scheduled. A laptop or ESP32 controller with the phone as a remote was set aside.
- [Control with on and off from an external thermometer](0002-control-with-on-and-off-from-an-external-thermometer.md) — The app switches the heater on and off between two temperatures read from a Govee H5075. The heater's timer, temperature mode and Auto Start/Stop are not used, because none of them worked in live tests.
- [A manual change pauses automatic heating](0003-a-manual-change-pauses-automatic-heating.md) — Switching the heater by hand, or with the app's own buttons, pauses automatic control until the next scheduled start or until the person resumes it. While paused, the app sends nothing.
- [Unclear or unsafe states end with the heater off](0004-unclear-or-unsafe-states-end-with-the-heater-off.md) — While the app is in charge it turns the heater off when it loses the thermometer, the phone battery is low, a fault shows or lighting takes too long. Faults, failed starts and deep battery dips also block automatic starts until a person clears them.
