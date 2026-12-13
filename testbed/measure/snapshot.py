"""Export a shareable SQLite snapshot and timing summary for the local fixture."""
import argparse
import json
import math
import sqlite3
from pathlib import Path

from score import PREFIX

LEDGER = 'http://127.0.0.1:8092/'
FAVICON = 'http://shop.mock:8090/favicon.ico'


def snapshot(source, destination):
    with sqlite3.connect(source.resolve().as_uri() + '?mode=ro', uri=True) as live, \
            sqlite3.connect(':memory:') as copy:
        live.backup(copy)
        urls = [url for url, in copy.execute('SELECT DISTINCT url FROM exchange')]
        delays = []
        event_count = 0
        for payload, received in copy.execute('SELECT payload, receivedAt FROM browser_event'):
            event_count += 1
            event = json.loads(payload)
            urls.extend(event[key] for key in ('url', 'pageUrl') if event.get(key))
            if event['type'] == 'request' and event['url'].startswith(PREFIX):
                delays.append(received - event['time'])
        external = {url for url in urls if url != FAVICON and not url.startswith((PREFIX, LEDGER))}
        if external:
            raise ValueError('The case includes traffic outside the measurement fixture')
        copy.execute('PRAGMA secure_delete=ON')
        copy.execute("UPDATE meta SET token='', pairedOrigin=NULL")
        copy.commit()
        copy.execute('VACUUM')
        destination.touch(exist_ok=False)
        with sqlite3.connect(destination) as output:
            copy.backup(output)
            output.execute('PRAGMA journal_mode=DELETE')
        delays.sort()
        stats = copy.execute('SELECT source, count(*) FROM exchange GROUP BY source ORDER BY source').fetchall()
        print(f'browser_events={event_count} exchange_counts={dict(stats)}')
        if delays:
            print(f'shop_request_events={len(delays)} receipt_min_ms={delays[0]} '
                  f'receipt_p95_ms={delays[math.ceil(len(delays) * 0.95) - 1]} receipt_max_ms={delays[-1]}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('capture', type=Path)
    parser.add_argument('destination', type=Path)
    args = parser.parse_args()
    snapshot(args.capture, args.destination)
