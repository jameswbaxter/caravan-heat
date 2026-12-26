"""Control rules. No Bluetooth, files or real clock here: callers pass in readings and the time."""
import re
from datetime import datetime, timedelta

# key: (label, group, unit, default, min, max). The web app builds its form from this.
NUMBERS = {
    "on_below": ("Turn on at or below", "Temperature", "°C", 23.0, 5, 34),
    "off_above": ("Turn off at or above", "Temperature", "°C", 27.0, 6, 35),
    "level": ("Power level", "Heater", "", 1, 1, 10),
    "min_run_min": ("Don't start with less than this left in the schedule", "Timing", "min", 60, 0, 600),
    "min_off_min": ("Stay off at least", "Timing", "min", 30, 5, 600),
    "poll_s": ("Check every", "Timing", "s", 60, 30, 300),
    "stale_min": ("Turn off if the thermometer is silent for", "Safety", "min", 5, 2, 30),
    "ignite_max_min": ("Give up if not heating after", "Safety", "min", 10, 6, 20),
    "min_ignition_v": ("Block further starts if ignition drops the battery below", "Safety", "V", 10.5, 9, 13),
    "passkey": ("Heater passkey", "Devices", "", 1234, 0, 9999),
}
WHOLE = {"level", "poll_s", "passkey"}
FLAGS = {
    "enabled": ("Automatic heating", "", False),
    "resume_next_window": ("After a manual change, go back to automatic at the next scheduled start", "Schedule", True),
    "off_on_exit": ("Turn the heater off if the controller is closed while it is heating", "Safety", True),
}
ADDRESSES = {"heater_addr": ("Heater address", "Devices", ""), "govee_addr": ("Thermometer address", "Devices", "")}
SCHEDULE = [{"start": "20:00", "end": "07:00", "days": [0, 1, 2, 3, 4, 5, 6]}]


def defaults():
    c = {k: v[3] for k, v in NUMBERS.items()}
    c.update({k: v[2] for k, v in {**FLAGS, **ADDRESSES}.items()})
    c["schedule"] = [dict(w, days=list(w["days"])) for w in SCHEDULE]
    return c


def validate(cfg):
    """Return a clean copy or raise ValueError with a message for the user."""
    if not isinstance(cfg, dict):
        raise ValueError("Settings must be an object")
    unknown = set(cfg) - set(defaults())
    if unknown:
        raise ValueError(f"Unknown setting: {sorted(unknown)[0]}")
    c = {**defaults(), **cfg}
    for k, (label, _, unit, _, lo, hi) in NUMBERS.items():
        v = c[k]
        if isinstance(v, bool) or not isinstance(v, (int, float)) or not lo <= v <= hi:
            raise ValueError(f"{label}: must be between {lo} and {hi} {unit}".strip())
        if k in WHOLE:
            if v != int(v):
                raise ValueError(f"{label}: must be a whole number")
            c[k] = int(v)
    if c["off_above"] - c["on_below"] < 1:
        raise ValueError("The turn-off temperature must be at least 1 °C above the turn-on temperature")
    for k, (label, *_) in FLAGS.items():
        if not isinstance(c[k], bool):
            raise ValueError(f"{label}: must be on or off")
    for k, (label, *_) in ADDRESSES.items():
        if not isinstance(c[k], str) or (c[k] and not re.fullmatch(r"([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}", c[k])):
            raise ValueError(f"{label}: must look like AA:BB:CC:DD:EE:FF")
        c[k] = c[k].upper()
    if not isinstance(c["schedule"], list) or len(c["schedule"]) > 20:
        raise ValueError("Schedule: at most 20 periods")
    clean = []
    for w in c["schedule"]:
        if not isinstance(w, dict):
            raise ValueError("Schedule: bad period")
        for k in ("start", "end"):
            if not isinstance(w.get(k), str) or not re.fullmatch(r"([01]\d|2[0-3]):[0-5]\d", w[k]):
                raise ValueError("Schedule: times must be HH:MM")
        days = w.get("days")
        if not isinstance(days, list) or not days or any(type(d) is not int or not 0 <= d <= 6 for d in days):
            raise ValueError("Schedule: pick at least one day for each period")
        clean.append({"start": w["start"], "end": w["end"], "days": sorted(set(days))})
    c["schedule"] = clean
    return c


def window(schedule, now):
    """(end of the current period or None, latest start at or before now or None)."""
    t = datetime.fromtimestamp(now)
    spans = []
    for w in schedule:
        for back in range(-1, 9):
            day = (t - timedelta(days=back)).replace(hour=0, minute=0, second=0, microsecond=0)
            if day.weekday() in w["days"]:
                sh, sm = map(int, w["start"].split(":"))
                eh, em = map(int, w["end"].split(":"))
                a, b = day.replace(hour=sh, minute=sm), day.replace(hour=eh, minute=em)
                spans.append((a, b if b > a else b + timedelta(days=1)))
    starts = [a for a, _ in spans if a <= t]
    end = max((b for a, b in spans if a <= t < b), default=None)
    while end:                                    # join periods that touch or overlap
        later = max((b for a, b in spans if a <= end < b), default=None)
        if not later or (later - t).days > 6:
            break
        end = later
    return (end.timestamp() if end else None), (max(starts).timestamp() if starts else None)


def fresh_state():
    return {"expected": None, "owner": "manual", "pending": None, "paused": None, "lockout": None,
            "on_since": None, "off_since": None, "heating_seen": False, "ign_min": None, "level_todo": False}


class Core:
    def __init__(self, cfg, state=None, boot=0.0, log=lambda msg: None):
        self.cfg, self.s, self.boot, self.log = cfg, {**fresh_state(), **(state or {})}, boot, log
        self.temps, self.hum = [], None          # [(ts, °C)]
        self.heater, self.heater_ts = None, None  # last status; None while unreachable

    # ---- readings
    def observe_temp(self, now, temp, hum=None):
        self.temps = [x for x in self.temps if now - x[0] < 1800] + [(now, temp)]
        self.hum = hum

    def temp(self, now):
        """Median of the last 3 fresh readings, or None if the thermometer has gone quiet."""
        v = [t for ts, t in self.temps if now - ts <= self.cfg["stale_min"] * 60][-3:]
        return sorted(v)[(len(v) - 1) // 2] if v else None

    def observe_heater(self, now, o):
        self.heater = o
        if o is None:
            return
        self.heater_ts = now
        s, on, p = self.s, 1 if o["on"] else 0, self.s["pending"]
        if p:
            if on == p["want"]:
                s["pending"] = None
                if on != s["expected"]:
                    self._changed(now, on, p["owner"])
                self.log(f"Heater confirmed {'on' if on else 'off'}")
        elif s["expected"] is None:
            self._changed(now, on, "manual")
            if not on:
                s["off_since"] = None             # unknown; a finished cooldown is checked before starting
            elif self.cfg["enabled"]:
                self._pause(now, "Heater was already running")
        elif on != s["expected"]:
            self._changed(now, on, "manual")
            if self.cfg["enabled"] and not o["err"]:
                self._pause(now, f"Heater was switched {'on' if on else 'off'} outside the controller")
        if o["err"] and not s["lockout"]:
            self._lock(f"Heater fault code {o['err']}")
        if on and not s["heating_seen"]:
            if o["V"] > 0:
                s["ign_min"] = min(s["ign_min"] or 99, o["V"])
            if o["step"] == 3:
                s["heating_seen"] = True
                self.log(f"Heating. Lowest voltage while lighting: {s['ign_min']} V")
                if s["ign_min"] and s["ign_min"] < self.cfg["min_ignition_v"]:
                    self._lock(f"Battery fell to {s['ign_min']} V while lighting")

    def _changed(self, now, on, owner):
        self.s.update(expected=on, owner=owner, heating_seen=False, ign_min=None,
                      level_todo=bool(on and owner == "auto"))
        self.s["on_since" if on else "off_since"] = now

    def _pause(self, now, why):
        self.s.update(paused=now, owner="manual")
        self.log(f"{why}. Automatic heating paused")

    def _lock(self, why):
        self.s["lockout"] = why
        self.log(f"{why}. Automatic starts blocked until cleared")

    # ---- the user, through the app
    def user(self, now, action):
        s = self.s
        if action in ("on", "off"):
            if self.cfg["enabled"]:
                self._pause(now, f"Turned {action} from the app")
            else:
                self.log(f"Turned {action} from the app")
            self._command(now, 1 if action == "on" else 0, "manual")
        elif action == "resume":
            s.update(paused=None, owner="auto")
            self.log("Back to automatic")
        elif action == "clear":
            s["lockout"] = None
            self.log("Block on automatic starts cleared")
        else:
            raise ValueError("Unknown action")

    def set_config(self, now, cfg):
        was, self.cfg = self.cfg, cfg
        s = self.s
        if cfg["enabled"] and not was["enabled"]:
            s.update(paused=None, owner="auto")
            self.log("Automatic heating enabled")
        elif was["enabled"] and not cfg["enabled"]:
            self.log("Automatic heating disabled")
            if self.auto_heating():
                self._command(now, 0, "auto")
        if cfg["level"] != was["level"] and self.auto_heating():
            s["level_todo"] = True

    # ---- decisions
    def auto_heating(self):
        s = self.s
        want = s["pending"]["want"] if s["pending"] else s["expected"]
        return want == 1 and (s["pending"] or s)["owner"] == "auto" and not s["paused"]

    def _command(self, now, want, owner):
        self.s["pending"] = {"want": want, "owner": owner, "since": now, "tries": 0}

    def stop_reason(self, now):
        c, s = self.cfg, self.s
        if self.heater and self.heater["err"]:
            return f"heater fault code {self.heater['err']}"
        last = max([ts for ts, _ in self.temps] + [self.boot])
        if now - last > c["stale_min"] * 60:
            return "no reading from the thermometer"
        if not window(c["schedule"], now)[0]:
            return "outside the schedule"
        t = self.temp(now)
        if t is not None and t >= c["off_above"]:
            return f"{t:.1f} °C reached"
        if s["expected"] == 1 and not s["heating_seen"] and now - s["on_since"] > c["ignite_max_min"] * 60:
            return "it did not reach heating in time"
        return None

    def wait_reason(self, now):
        """Why it isn't starting, or None if it should start now."""
        c, s = self.cfg, self.s
        end, _ = window(c["schedule"], now)
        if s["lockout"]:
            return f"Blocked: {s['lockout']}"
        if not end:
            return "Outside the schedule"
        if end - now < c["min_run_min"] * 60:
            return "Too close to the end of the schedule"
        t = self.temp(now)
        if t is None:
            return "Waiting for the thermometer"
        if t > c["on_below"]:
            return f"Warm enough, starts at {c['on_below']:g} °C"
        if self.heater is None:
            return "Can't reach the heater"
        if self.heater["step"] != 0:
            return "Heater is still cooling down"
        if s["off_since"] and now - s["off_since"] < c["min_off_min"] * 60:
            return "Resting after the last run"
        return None

    def decide(self, now):
        """Commands to send now: a list of (cmd, data), or None."""
        c, s = self.cfg, self.s
        if s["paused"] and c["enabled"] and c["resume_next_window"]:
            start = window(c["schedule"], now)[1]
            if start and start > s["paused"]:
                s.update(paused=None, owner="auto")
                self.log("Scheduled start: back to automatic")
        if c["enabled"] and not s["paused"] and not (s["pending"] and s["pending"]["want"] == 0):
            if self.auto_heating() or s["expected"] == 1:
                why = self.stop_reason(now)
                if why:
                    self.log(f"Turning off: {why}")
                    if why.startswith("it did not"):
                        self._lock("The heater did not light")
                    self._command(now, 0, "auto")
            elif not s["pending"] and self.wait_reason(now) is None:
                self.log(f"Turning on: {self.temp(now):.1f} °C")
                self._command(now, 1, "auto")
        p = s["pending"]
        if p:
            if p["want"] == 1 and p["tries"] >= 3:
                s["pending"] = None               # state is re-read each cycle; a late start shows up as a change
                self._lock("The heater did not accept the on command")
                self._command(now, 0, p["owner"])
                p = s["pending"]
            p["tries"] += 1
            return [(3, p["want"])]
        if self.auto_heating() and s["level_todo"] and s["heating_seen"] and self.heater:
            if self.heater["mode"] == 1 and self.heater["level"] == c["level"]:
                s["level_todo"] = False
            else:
                return [(2, 1), (4, c["level"])]
        return None

    def shut_down(self, now):
        """Record our own switch-off on exit, so it isn't mistaken for a manual change."""
        self._command(now, 0, "auto")

    def summary(self, now):
        c, s = self.cfg, self.s
        if s["pending"]:
            return f"Turning {'on' if s['pending']['want'] else 'off'}, waiting for the heater to confirm"
        if not c["enabled"]:
            return "Automatic heating is disabled"
        if s["paused"]:
            return "Paused after a manual change"
        if s["expected"] == 1:
            return f"Heating until {c['off_above']:g} °C"
        return self.wait_reason(now) or "Starting"
