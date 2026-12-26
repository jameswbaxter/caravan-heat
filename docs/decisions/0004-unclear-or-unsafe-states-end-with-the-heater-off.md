---
id: AH-DR-0004
title: "Unclear or unsafe states end with the heater off"
status: current
status_since: 2026-12-26
summary: "While the app is in charge it turns the heater off when it loses the thermometer, the phone battery is low, a fault shows or lighting takes too long. Faults, failed starts and deep battery dips also block automatic starts until a person clears them."
last_verified: 2026-12-26
---

# Unclear or unsafe states end with the heater off

## Context

This is a fuel heater that runs while people sleep. The Bluetooth link drops connections, a reply does not prove that the heater acted, and the heater reports 0 V when idle, so the battery cannot be checked before a start.

## Decision

- The app turns the heater off when there is no temperature reading for 5 minutes, the phone is unplugged and below 15%, the heater reports a fault, or it has not reached heating within 10 minutes.
- An off command repeats until a status read shows the heater off. An on command is tried 3 times, then replaced by off.
- A fault, a failed start, or an ignition that takes the supply below 10.5 V blocks further automatic starts until a person clears it. A deep dip lets the current run finish.
- Automatic heating is off on a new install.

## Consequences

- A marginal battery stops automatic heating with a notification, instead of failing to light repeatedly.
- The heater can go off on a cold night because of a lost thermometer. That is the intended direction of failure.
