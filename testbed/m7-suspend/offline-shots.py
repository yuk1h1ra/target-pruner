"""Take screenshots of Burp at set times after the case's last browser receive.

Stop the browser first, so no more batches arrive. The script reads bridge.lastReceived once,
then waits until each offset (seconds) and saves the X display as <prefix>-<offset>s.png.

usage: python3 offline-shots.py <case> <prefix> <log> <offset>...
"""
import sqlite3
import subprocess
import sys
import time

case, prefix, log, offsets = sys.argv[1], sys.argv[2], sys.argv[3], [int(value) for value in sys.argv[4:]]
db = sqlite3.connect("file:" + case + "?mode=ro", uri=True)
last = int(db.execute("SELECT value FROM settings WHERE key='bridge.lastReceived'").fetchone()[0])
with open(log, "w") as out:
    out.write(f"lastReceived={last} origin={db.execute('SELECT pairedOrigin FROM meta').fetchone()[0]}\n")
    for offset in offsets:
        time.sleep(max(0.0, (last + offset * 1000) / 1000 - time.time()))
        path = f"{prefix}-{offset}s.png"
        subprocess.run(["import", "-window", "root", path], check=True)
        now = int(time.time() * 1000)
        again = int(db.execute("SELECT value FROM settings WHERE key='bridge.lastReceived'").fetchone()[0])
        out.write(f"{path} taken={now} sinceLastReceive={now - last} lastReceivedNow={again}\n")
