#!/bin/sh
set -eu
mkdir -p "$HOME"
sh /work/build-probe.sh
Xvfb "$DISPLAY" -screen 0 1440x1000x24 -nolisten tcp &
until xdpyinfo >/dev/null 2>&1; do sleep .2; done
openbox >/tmp/openbox.log 2>&1 &
python3 /work/site.py >/tmp/site.log 2>&1 &
exec /opt/burp/BurpSuite
