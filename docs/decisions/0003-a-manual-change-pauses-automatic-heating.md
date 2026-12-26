---
id: AH-DR-0003
title: "A manual change pauses automatic heating"
status: current
status_since: 2026-12-26
summary: "Switching the heater by hand, or with the app's own buttons, pauses automatic control until the next scheduled start or until the person resumes it. While paused, the app sends nothing."
last_verified: 2026-12-26
---

# A manual change pauses automatic heating

## Context

The heater can be switched at its own panel or in AirHeaterBLE at any time. During the cooling test it was turned back on by hand, and a controller that only follows temperature would have fought that.

## Decision

- The app records which state it asked for. A different state that it did not ask for is a manual change.
- The app's **Turn on** and **Turn off** buttons count as manual changes too.
- A pause ends at the next scheduled start, or when the person taps **Back to automatic**. The automatic return can be turned off in the settings.
- What the app asked for is saved before the command is sent, so a restart cannot mistake its own command for a manual one.

## Consequences

- A person always wins over the schedule.
- A heater turned on by hand is not turned off at the end of the schedule, at the upper temperature, or when the thermometer goes quiet.
