"""Score a Firefox/Burp M5 run using the mock shop truth table."""
import argparse
import csv
import json
import sqlite3
import xml.etree.ElementTree as ET
from urllib.parse import urlsplit
from collections import defaultdict
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('case', type=Path)
parser.add_argument('--proxy-history', type=Path, help='Burp HTTP history exported with all filters off')
parser.add_argument('--answers', type=Path)
args = parser.parse_args()
answer_path = args.answers or Path(__file__).resolve().parents[1] / 'answers' / 'click-origin.csv'
db = sqlite3.connect(args.case.resolve().as_uri() + '?mode=ro', uri=True)
db.row_factory = sqlite3.Row
capture = db.execute('''
    SELECT captureNo, method, url, source, linkConfidence, linkReason, reviewCleared,
           automaticRoute, transitionOverride, browserRequestId, respondedAt IS NOT NULL AS responseSaved
    FROM exchange ORDER BY captureNo
''').fetchall()
observations = {}
for session, seq, payload in db.execute('SELECT session, seq, payload FROM browser_event'):
    event = json.loads(payload)
    if event['type'] == 'request':
        observations[f'{session}:{seq}'] = (event['method'], event['url'])
by_request = defaultdict(list)
for row in capture:
    by_request[row['method'], row['url']].append(row)

lost = wrong = wrong_confirmed = review = checked = matches = wrong_join = 0
with answer_path.open(encoding='utf-8') as answers:
    for expected in csv.DictReader(answers):
        key = expected['method'], expected['url']
        actual = by_request[key].pop(0) if by_request[key] else None
        if actual is None:
            lost += 1
            print(f'#{expected["step"]} missing {key[0]} {key[1]}')
            continue
        checked += 1
        needs_review = actual['linkConfidence'] != 'CONFIRMED' and not actual['reviewCleared']
        review += needs_review
        expected_source = expected['source']
        automatic = expected_source == 'AUTO'
        if automatic:
            expected_source = 'BOTH'
        incorrect = (actual['automaticRoute'] or '') != expected['route']
        # A background poll belongs to the active page, with no confirming click.
        if automatic and not needs_review:
            incorrect = True
        wrong += incorrect
        wrong_confirmed += incorrect and actual['linkConfidence'] == 'CONFIRMED'
        matches += actual['source'] == 'BOTH'
        observation = None if expected_source == 'BURP' else key
        wrong_join += actual['source'] != expected_source or observations.get(actual['browserRequestId']) != observation
        print(f'#{expected["step"]:>2} row {actual["captureNo"]:>3} {key[0]} {key[1]} '
              f'{actual["source"]} {actual["linkConfidence"]} {actual["automaticRoute"]!r} '
              f'reason={actual["linkReason"]!r} override={actual["transitionOverride"]!r}')
bridge = [row for row in capture if row['url'].startswith('http://127.0.0.1:17321/')]
background = [row for row in capture if '/shop/cart/count' in row['url']]
print(f'expected={checked + lost} captured={checked} missing={lost} matched_both={matches} wrong_source_or_join={wrong_join}')
print(f'wrong_route={wrong} wrongly_confirmed={wrong_confirmed} needs_review={review}/{checked} '
      f'({(100 * review / checked if checked else 0):.1f}%)')
print(f'polling_rows={len(background)} bridge_rows={len(bridge)} bridge_browser_requests='
      f'{sum(url.startswith("http://127.0.0.1:17321/") for _, url in observations.values())}')
if args.proxy_history:
    items = ET.parse(args.proxy_history).findall('item')
    bridge_items = [
        item for item in items
        if urlsplit(item.findtext('url', '')).netloc == '127.0.0.1:17321'
    ]
    print(f'proxy_history_rows={len(items)} bridge_proxy_history_rows={len(bridge_items)}')
    assert items and not bridge_items
