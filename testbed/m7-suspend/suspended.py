"""List the browser events and exchanges recorded since a time, to check what happened while the worker was stopped.

usage: python3 suspended.py <case> <since-ms> <log>
"""
import json
import sqlite3
import sys

case, since, log = sys.argv[1], int(sys.argv[2]), sys.argv[3]
db = sqlite3.connect("file:" + case + "?mode=ro", uri=True)
with open(log, "w") as out:
    for session, seq, payload, received in db.execute(
            "SELECT session, seq, payload, receivedAt FROM browser_event ORDER BY receivedAt, seq"):
        event = json.loads(payload)
        if event["time"] >= since:
            what = event.get("label") or event.get("url") or ""
            out.write(f"event seq={seq} {event['type']} {event.get('event', '')} {what} time={event['time']} "
                      f"received={received} delay={received - event['time']}\n")
    for row in db.execute("""SELECT captureNo, url, source, linkConfidence, linkReason, automaticRoute, requestedAt
                             FROM exchange WHERE requestedAt >= ? ORDER BY captureNo""", (since,)):
        out.write("exchange " + " | ".join(str(value) for value in row) + "\n")
    seqs = db.execute("SELECT count(*), min(seq), max(seq) FROM browser_event").fetchone()
    out.write(f"gap rows={db.execute('SELECT count(*) FROM gap').fetchone()[0]} "
              f"events={seqs[0]} seq={seqs[1]}..{seqs[2]}\n")
