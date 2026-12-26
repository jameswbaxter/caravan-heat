#!/bin/sh
# Start the heat controller, keeping the computer awake while it runs.
cd "$(dirname "$0")" || exit 1
[ -d pylib/bleak ] || python3 -m pip install -q --target pylib -r requirements.txt || exit 1
PYTHONPATH=pylib exec systemd-inhibit --what=sleep:idle:handle-lid-switch --why="heat controller" python3 -m controller "$@"
