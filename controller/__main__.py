"""Caravan heat controller. Simulated unless --live is given."""
import argparse, asyncio, collections, csv, hmac, json, os, secrets, signal, sys, tempfile, threading, time
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from . import core
from .devices import Live, Sim

HERE = Path(__file__).parent


def write_json(path, data):
    tmp = path.with_suffix(".tmp")
    with open(tmp, "w", opener=lambda p, f: os.open(p, f, 0o600)) as f:
        json.dump(data, f, indent=1)
    os.replace(tmp, path)


def read_json(path, default):
    return json.loads(path.read_text()) if path.exists() else default


class App:
    def __init__(self, folder, live, clock, speed=1.0):
        self.dir, self.live, self.clock, self.speed = folder, live, clock, speed
        folder.mkdir(parents=True, exist_ok=True)
        self.lock, self.wake, self.stopping = threading.RLock(), threading.Event(), False
        self.events = collections.deque(maxlen=100)
        self.points = collections.deque(maxlen=3000)
        self.csv = folder / "log.csv"
        if self.csv.exists():
            with open(self.csv) as f:
                for r in collections.deque(csv.reader(f), 3000):
                    self.points.append([float(r[0]), float(r[1]) if r[1] else None, int(r[3]) if r[3] else None])
        cfg = core.validate(read_json(folder / "config.json", core.defaults()))
        self.core = core.Core(cfg, read_json(folder / "state.json", None), clock(), self.event)
        self.dev = Live(lambda: self.core.cfg) if live else Sim(clock)

    def event(self, msg):
        now = self.clock()
        self.events.appendleft([now, msg])
        line = f"{datetime.fromtimestamp(now):%F %T} {msg}"
        print(line, flush=True)
        with open(self.dir / "events.log", "a") as f:
            f.write(line + "\n")

    def save(self):
        write_json(self.dir / "state.json", self.core.s)

    def ready(self):
        c = self.core.cfg
        return not self.live or (c["heater_addr"] and c["govee_addr"])

    async def cycle(self):
        now = self.clock()
        reading = None
        try:
            reading = await self.dev.temperature(self.wake.is_set)
        except Exception as e:
            print("thermometer:", repr(e), flush=True)
        with self.lock:
            self.wake.clear()
            if reading:
                self.core.observe_temp(self.clock(), *reading)
        status = await self.dev.heater()
        with self.lock:
            now = self.clock()
            self.core.observe_heater(now, status)
            cmds = self.core.decide(now)
            self.save()                          # before sending, so a crash can't lose who switched it on
        if cmds:
            status = await self.dev.heater(cmds)
            with self.lock:
                self.core.observe_heater(self.clock(), status)
                self.save()
        with self.lock:
            now, h = self.clock(), status or {}
            t = reading[0] if reading else None
            self.points.append([now, t, h.get("on")])
            with open(self.csv, "a", newline="") as f:
                csv.writer(f).writerow([round(now), "" if t is None else t, reading[1] if reading else "",
                                        h.get("on", ""), h.get("step", ""), h.get("V", ""), h.get("err", "")])

    async def run(self):
        while not self.stopping:
            began = time.monotonic()
            if self.ready():
                try:
                    await self.cycle()
                except Exception as e:           # keep going: a stopped loop can't turn the heater off
                    self.event(f"Controller error: {e!r}")
            wait = 5 if self.core.s["pending"] else self.core.cfg["poll_s"] / self.speed
            until = began + wait
            while time.monotonic() < until and not self.wake.is_set() and not self.stopping:
                await asyncio.sleep(0.2)
        if self.core.cfg["off_on_exit"] and self.core.auto_heating():
            self.event("Controller closing: turning the heater off")
            self.core.shut_down(self.clock())
            self.save()
            for _ in range(5):
                s = await self.dev.heater([(3, 0)])
                if s and not s["on"]:
                    self.core.observe_heater(self.clock(), s)
                    self.save()
                    self.event("Heater confirmed off")
                    return
            self.event("COULD NOT CONFIRM THE HEATER IS OFF")

    def view(self):
        with self.lock:
            c, now = self.core, self.clock()
            end, _ = core.window(c.cfg["schedule"], now)
            return {"now": now, "live": self.live, "ready": bool(self.ready()), "config": c.cfg,
                    "temp": c.temp(now), "temp_ts": c.temps[-1][0] if c.temps else None, "hum": c.hum,
                    "heater": c.heater, "heater_ts": c.heater_ts, "summary": c.summary(now),
                    "paused": bool(c.s["paused"]), "lockout": c.s["lockout"], "on": c.s["expected"],
                    "pending": bool(c.s["pending"]), "window_end": end,
                    "points": [p for p in self.points if now - p[0] < 86400], "events": list(self.events)[:30]}


def handler(app, token):
    class H(BaseHTTPRequestHandler):
        timeout = 20

        def log_message(self, *a):
            pass

        def reply(self, code, body, kind="application/json"):
            body = body if isinstance(body, bytes) else json.dumps(body).encode()
            self.send_response(code)
            for k, v in (("Content-Type", kind), ("Content-Length", str(len(body))), ("Cache-Control", "no-store"),
                         ("X-Frame-Options", "DENY"), ("Referrer-Policy", "no-referrer")):
                self.send_header(k, v)
            self.end_headers()
            self.wfile.write(body)

        def allowed(self):
            if hmac.compare_digest(self.headers.get("X-Token", "").encode(), token.encode()):
                return True
            self.reply(403, {"error": "Open the app with the full link printed by the controller"})

        def do_GET(self):
            if self.path == "/":
                self.reply(200, (HERE / "index.html").read_bytes(), "text/html; charset=utf-8")
            elif self.path == "/api/state" and self.allowed():
                self.reply(200, app.view())
            elif self.path == "/api/spec" and self.allowed():
                self.reply(200, {"numbers": core.NUMBERS, "flags": core.FLAGS, "addresses": core.ADDRESSES,
                                 "whole": sorted(core.WHOLE)})
            elif not self.path.startswith("/api/"):
                self.reply(404, {"error": "Not found"})

        def do_POST(self):
            if not self.allowed():
                return
            try:
                n = int(self.headers.get("Content-Length", 0))
                if not 0 < n <= 20000:
                    raise ValueError("Bad request size")
                body = json.loads(self.rfile.read(n))
                if not isinstance(body, dict):
                    raise ValueError("Bad request")
                with app.lock:
                    if self.path == "/api/config":
                        cfg = core.validate({**app.core.cfg, **body})
                        if cfg["enabled"] and app.live and not (cfg["heater_addr"] and cfg["govee_addr"]):
                            raise ValueError("Set the heater and thermometer addresses first")
                        write_json(app.dir / "config.json", cfg)
                        app.core.set_config(app.clock(), cfg)
                    elif self.path == "/api/action":
                        app.core.user(app.clock(), body.get("action"))
                    else:
                        return self.reply(404, {"error": "Not found"})
                    app.save()
                    app.wake.set()
                self.reply(200, app.view())
            except ValueError as e:
                self.reply(400, {"error": str(e)})
    return H


def main():
    p = argparse.ArgumentParser(prog="controller", description=__doc__)
    p.add_argument("--live", action="store_true", help="control the real heater")
    p.add_argument("--host", default="127.0.0.1", help="address to listen on; use 0.0.0.0 to reach it from a phone")
    p.add_argument("--port", type=int, default=8787)
    p.add_argument("--data", type=Path, default=HERE.parent / "data")
    p.add_argument("--speed", type=float, default=60, help="simulation speed (default 60x)")
    p.add_argument("--sim-start", help="simulation start, YYYY-MM-DDTHH:MM")
    a = p.parse_args()
    if a.live:
        folder, clock, speed = a.data, time.time, 1.0
    else:
        folder, speed = Path(tempfile.mkdtemp(prefix="heat-sim-")), a.speed
        t0, r0 = datetime.fromisoformat(a.sim_start).timestamp() if a.sim_start else time.time(), time.monotonic()
        clock = lambda: t0 + (time.monotonic() - r0) * speed
    app = App(folder, a.live, clock, speed)
    tok = folder / "token.json"
    if not tok.exists():
        write_json(tok, secrets.token_urlsafe(18))
    token = read_json(tok, None)
    srv = ThreadingHTTPServer((a.host, a.port), handler(app, token))
    srv.daemon_threads = True
    threading.Thread(target=srv.serve_forever, daemon=True).start()

    def stop(*_):
        app.stopping = True
        app.wake.set()
    signal.signal(signal.SIGTERM, stop)
    signal.signal(signal.SIGINT, stop)
    print(f"{'LIVE' if a.live else 'SIMULATION'}  data in {folder}\nOpen http://{a.host if a.host != '0.0.0.0' else '<this computer>'}:{a.port}/#{token}", flush=True)
    asyncio.run(app.run())
    srv.shutdown()


if __name__ == "__main__":
    main()
