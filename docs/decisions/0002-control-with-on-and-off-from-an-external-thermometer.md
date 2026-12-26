---
id: AH-DR-0002
title: "Control with on and off from an external thermometer"
status: current
status_since: 2026-12-26
summary: "The app switches the heater on and off between two temperatures read from a Govee H5075. The heater's timer, temperature mode and Auto Start/Stop are not used, because none of them worked in live tests."
last_verified: 2026-12-26
relations:
  traces_to:
    - AH-SPEC-airheater-ble-protocol
---

# Control with on and off from an external thermometer

## Context

The caravan gets too hot at power level 1, the lowest level. In live tests the heater's temperature mode ran no cooler than level 1, its Auto Start/Stop did not stop it in 13 minutes, and its timer did not fire. Its room reading stayed at 28 °C for over a day, while an external thermometer read 25 °C. Power on and off worked.

## Decision

- The app uses power on (`cmd 3 = 1`) and off (`cmd 3 = 0`), and sets the power level once per start.
- Temperature comes from the Govee H5075's broadcasts. The app uses the median of the last 3 readings, so one stray reading cannot switch the heater.
- Defaults are on at 23 °C and off at 27 °C, from 20:00 to 07:00, with at least 30 minutes off. Every value is a setting.

## Consequences

- A wide range means few ignitions. Each one pulled the supply down to about 10.6 V in the live test.
- The Govee stops broadcasting while its own app is connected, and the heater is then turned off after 5 minutes without a reading.
