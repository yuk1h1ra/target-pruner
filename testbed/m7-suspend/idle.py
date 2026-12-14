"""Watch Chromium's extension service worker and the case's bridge.lastReceived once a second.

usage: python3 idle.py <case> <seconds> <log>
Writes one line per change: wall-clock ms, what changed, and the gap since the previous receive.
"""
import json
import sqlite3
import sys
import time
import urllib.request

case, seconds, log = sys.argv[1], int(sys.argv[2]), sys.argv[3]
db = sqlite3.connect("file:" + case + "?mode=ro", uri=True)


def worker():
    try:
        targets = json.load(urllib.request.urlopen("http://127.0.0.1:9223/json", timeout=2))
    except OSError:
        return None
    return any(t["type"] == "service_worker" and t["url"].endswith("/background.js") for t in targets)


def received():
    row = db.execute("select value from settings where key='bridge.lastReceived'").fetchone()
    return int(row[0]) if row else 0


with open(log, "w") as out:
    start = time.time()
    last_seen, alive = received(), worker()
    out.write(f"{int(start * 1000)} start lastReceived={last_seen} worker={alive}\n")
    gaps = []
    while time.time() - start < seconds:
        time.sleep(1)
        now = int(time.time() * 1000)
        value, state = received(), worker()
        if value != last_seen:
            gap = value - last_seen if last_seen else 0
            if last_seen:
                gaps.append(gap)
            out.write(f"{now} received lastReceived={value} gap={gap}\n")
            last_seen = value
        if state != alive:
            out.write(f"{now} worker {'started' if state else 'stopped'}\n")
            alive = state
        out.flush()
    if gaps:
        gaps.sort()
        out.write(f"summary receives={len(gaps)} min={gaps[0]} median={gaps[len(gaps) // 2]} max={gaps[-1]}\n")
