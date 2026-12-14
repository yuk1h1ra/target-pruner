"""List start-time gaps of same-key requests inside one tab segment (detailed design §8.3 step 5).

Actions and main-frame commits split segments. The duplicate key is approximated from the method, host,
path (numeric and UUID segments as IDs) and query names, which is enough to choose `attr.repeatGapMs`.
"""
import json
import re
import sqlite3
import sys
from collections import defaultdict
from urllib.parse import urlsplit, parse_qsl


def key(method, url):
    parts = urlsplit(url)
    path = '/'.join('{id}' if re.fullmatch(r'\d+|[0-9a-f-]{36}', s) else s for s in parts.path.split('/'))
    query = ','.join(sorted(k for k, _ in parse_qsl(parts.query, keep_blank_values=True)))
    return method, parts.netloc, path, query


for case in sys.argv[1:]:
    db = sqlite3.connect(f'file:{case}?mode=ro', uri=True)
    rows = [(s, json.loads(p)) for s, p in db.execute('SELECT session, payload FROM browser_event')]
    rows.sort(key=lambda r: (r[1]['time'], r[0], r[1]['seq']))
    segment = defaultdict(int)
    groups = defaultdict(list)
    for session, e in rows:
        tab = (session, e.get('tabId'))
        if e['type'] == 'action' or (e['type'] == 'navigation' and e.get('event') == 'committed'
                                     and not e.get('frameId')):
            segment[tab] += 1
        elif e['type'] == 'request' and e.get('tabId', -1) >= 0:
            groups[(tab, segment[tab], key(e['method'], e['url']))].append((e['time'], e['url']))
    print('==', case)
    for (tab, seg, k), items in groups.items():
        if len(items) > 1:
            times = [t for t, _ in items]
            gaps = [b - a for a, b in zip(times, times[1:])]
            print(k[2], k[3], 'gaps_ms=', gaps, items[0][1][-40:])
