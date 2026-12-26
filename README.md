# Caravan Heat

An Android app that heats a caravan from a cheap Bluetooth diesel heater, on a schedule and
between two temperatures, because the heater can't do either by itself. It is a sibling of
Caravan Water, the replacement for the eFlow app.

- **An Android app** with the temperature, a 24-hour chart, a schedule, on/off, a widget and
  every setting. The phone controls the heater directly, so it stays in the caravan.
- **A laptop controller** in Python with the same rules, and a simulated heater.
- **The heater's Bluetooth protocol**, reverse engineered from AirHeaterBLE 2.2.000 and
  checked against a real heater.

![The Heat tab while heating, the Settings tab, and the Heat tab in the dark theme with automatic starts blocked](docs/images/screens.png)

<img src="docs/images/widget.png" alt="The home-screen widget with the temperature and a Turn off button" width="400">

**Status:** the app reads a real heater and thermometer from the phone, and its control rules
pass their tests against a simulated heater. Its on and off buttons have worked on the real
heater once. Automatic heating has not yet been run overnight.

**If the phone dies or loses Bluetooth while the heater is on, the heater keeps running.**
Have a working carbon monoxide alarm.

| I want to… | Read |
|---|---|
| build the app and put it on my phone | [Build and install the app](docs/how-to/build-and-install-the-app.md) |
| try it on the real heater | [Make the first live run](docs/how-to/make-the-first-live-run.md) |
| know exactly what the app does | [Caravan Heat Android app](docs/specifications/caravan-heat-app.md) |
| talk to the heater from my own code | [Heater Bluetooth protocol](docs/specifications/airheater-ble-protocol.md) |
| know why it works the way it does | [Decision records](docs/decisions/README.md) |

## Laptop controller

The same rules in Python, useful as a simulator. It turns the heater on
and off from an external Govee H5075 thermometer, on a schedule, with a web app for every
setting. The rules live in `controller/core.py`; `test_controller.py` runs
them through simulated nights.

```sh
./run.sh                          # simulation at 60x, touches nothing real
./run.sh --live                   # the real heater; automatic heating starts disabled
./run.sh --live --host 0.0.0.0    # also reachable from a phone on the same network
python3 -m unittest               # tests
```

Open the full link it prints, including the part after `#`: that is the access key. The
connection is plain HTTP, so use it only on a network you trust.

- Heats only inside the schedule, between the turn-on and turn-off temperatures.
- Turns off if the thermometer goes quiet, the heater reports a fault, or it doesn't light in time. A fault, a failed start or a deep battery dip blocks further automatic starts until cleared in the app.
- A change made by hand pauses it until "Back to automatic" or the next scheduled start. While paused it will not turn the heater off.
- **If the computer dies or loses Bluetooth while heating, the heater keeps running.** There is no independent cut-off.
- The Govee phone app silences the thermometer while it is connected.

## Images

The screenshots are not taken from a phone. Paparazzi renders the app's own screens with
data from the simulated heater:

```sh
scripts/update-doc-images.sh
```

## Web page

`site/` is the page at <https://jameswbaxter.github.io/caravan-heat/>, plain HTML and CSS. A push to
`main` publishes it (`.github/workflows/pages.yml`). `site.css` is shared with the
[Caravan Water](https://github.com/jameswbaxter/caravan-water) page, so change both copies together.

## Documentation is checked

The pages under `docs/` follow a taxonomy that [headwater](https://headwater.tools/) checks.
The configuration is in `.headwater/`, and CI runs the same checks.

```sh
headwater check --strict      # 0 findings expected
headwater generate            # rewrite the shelf indexes after adding a page
```

## Prior art

- [diesel-heater-ble](https://pypi.org/project/diesel-heater-ble/): Python, the AA55, AA66 and other families
- [bderleta/vevor-ble-bridge](https://www.github.com/bderleta/vevor-ble-bridge): MQTT bridge built on the AirHeaterBLE protocol
- [ESPHome BLE control for Hcalory / AirHeater](https://community.home-assistant.io/t/esphome-working-ble-control-for-hcalory-airheater-diesel-heaters/976231)

None of these, as far as their descriptions go, cover the timer commands or the "2.1" frame.

## Reproducing the decompile

```sh
for p in $(adb shell pm path com.clj.airheater | sed 's/package://'); do adb pull "$p"; done
unzip -o base.apk 'assets/apps/*'
npx prettier --parser babel assets/apps/__UNI__9A3735B/www/app-service.js > app-service.pretty.js
grep -n '"at common/bluetooth/version/2.1/' app-service.pretty.js   # module locations
```

## Not affiliated

This is an independent, personal project. It is not made by or affiliated with the makers of AirHeaterBLE, and it contains none of the app's code.
