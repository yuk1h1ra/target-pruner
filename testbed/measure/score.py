"""Compare the mock shop truth, Firefox observer and Burp case by response ID."""
import argparse
import csv
import json
import re
import sqlite3
from collections import Counter, defaultdict
from pathlib import Path

PREFIX = 'http://shop.mock:8090/shop/measure/'
HEADER = re.compile(rb'^X-Mock-Response-Id: (\d+)\r?$', re.I | re.M)
NAVIGATION = {
    '': 'TOP',
    'orders': 'TOP > Sign in',
    'page/2': 'TOP > Sign in > Next page',
    'search?q=boots': 'TOP > Sign in > Keyword（Enter）',
    'account': 'TOP > Sign in > Account tab',
    **{f'item/{i}': f'TOP > Sign in > Order {i}' for i in range(1, 7)},
}


def truth(ledger, cached):
    records = defaultdict(dict)
    for line in ledger.read_text(encoding='utf-8').splitlines():
        row = json.loads(line)
        if row['kind'] == 'browser' and (row['requestId'], row['url']) in cached:
            continue
        if row['kind'] in records[row['id']]:
            raise ValueError(f'Duplicate ledger entry: {row}')
        records[row['id']][row['kind']] = row

    for response_id, record in sorted(records.items()):
        server = record['server']
        browser = record.get('browser')
        expected = record.get('origin')
        if browser and (server['method'], server['url']) != (browser['method'], browser['url']):
            raise ValueError(f'Browser observer disagrees with server: {response_id}')
        key = server['url'].removeprefix(PREFIX)
        if key.startswith('api/'):
            if not expected:
                raise ValueError(f'No page-origin receipt for response {response_id}')
            route = expected['route']
        else:
            route = NAVIGATION[key]
        yield server, browser, route


def validate_workload(answers):
    actual = Counter((s['method'], s['url'].removeprefix(PREFIX)) for s, _, _ in answers)
    required = Counter({
        ('GET', ''): 1, ('POST', 'orders'): 1, ('GET', 'orders'): 1,
        ('GET', 'page/2'): 1, ('GET', 'search?q=boots'): 1, ('GET', 'account'): 1,
        ('GET', 'api/account/profile'): 1, ('GET', 'api/cart/view'): 1, ('GET', 'api/cart/count'): 4,
    })
    for i in range(1, 7):
        required['GET', f'item/{i}'] = 1
        for endpoint in ('summary', 'prices', 'stock', 'refresh', 'check', 'twin'):
            required['GET', f'api/orders/{i}/{endpoint}'] = 2 if endpoint == 'twin' else 1
        for method in ('PUT', 'PATCH', 'DELETE'):
            required[method, f'api/orders/{i}/state'] = 1
    # Back can make another GET to the orders page, depending on Firefox's cache.
    extra = actual - required
    extra.pop(('GET', 'orders'), None)
    if required - actual or extra:
        raise ValueError(f'Unexpected workload: missing={required - actual}, extra={extra}')


def case_rows(case):
    events = {}
    cached = set()
    with sqlite3.connect(case.resolve().as_uri() + '?mode=ro', uri=True) as db:
        db.row_factory = sqlite3.Row
        for session, seq, payload in db.execute('SELECT session, seq, payload FROM browser_event'):
            event = json.loads(payload)
            if event['type'] == 'request':
                events[f'{session}:{seq}'] = event
            elif event['type'] == 'requestDone' and event['fromCache']:
                cached.add((event['requestId'], event['url']))
        exchanges = db.execute(
            'SELECT * FROM exchange WHERE url LIKE ? ORDER BY captureNo', (PREFIX + '%',)).fetchall()
        gaps, = db.execute('SELECT count(*) FROM gap').fetchone()
    by_id = {}
    unkeyed = []
    for row in exchanges:
        header = (row['response'] or b'').partition(b'\r\n\r\n')[0]
        match = HEADER.search(header)
        if not match:
            unkeyed.append(row)
            continue
        response_id = int(match[1])
        if response_id in by_id:
            raise ValueError(f'Duplicate saved response ID: {response_id}')
        by_id[response_id] = row
    return events, by_id, unkeyed, gaps, cached


def score(case, ledger, output):
    events, exchanges, unkeyed, gaps, cached = case_rows(case)
    answers = list(truth(ledger, cached))
    validate_workload(answers)
    events_by_key = defaultdict(list)
    for ref, event in events.items():
        events_by_key[event['requestId'], event['method'], event['url'], event['tabId']].append(ref)
    counts, reasons = Counter(), Counter()
    fields = ['response_id', 'method', 'url', 'expected_route', 'observer_request_id',
              'expected_browser_ref', 'capture', 'actual_browser_ref', 'actual_route', 'source',
              'confidence', 'reason', 'unmatched', 'wrong_join', 'wrong_route', 'wrong_normalized_route',
              'confirmed_poll', 'review']
    with output.open('w', newline='', encoding='utf-8') as stream:
        writer = csv.DictWriter(stream, fields, lineterminator='\n')
        writer.writeheader()
        for server, browser, expected_route in answers:
            response_id = server['id']
            method, url = server['method'], server['url']
            row = exchanges.pop(response_id, None)
            refs = events_by_key[browser['requestId'], method, url, browser['tabId']] if browser else []
            if len(refs) > 1:
                raise ValueError(f'Ambiguous recorder identity: {response_id} {refs}')
            expected_ref = next(iter(refs), None)
            counts['missing_observer'] += browser is None
            counts['missing_browser'] += expected_ref is None
            result = dict(response_id=response_id, method=method, url=url, expected_route=expected_route,
                          observer_request_id=browser and browser['requestId'], expected_browser_ref=expected_ref)
            if row is None:
                counts['missing_burp'] += 1
                writer.writerow(result)
                continue
            if (row['method'], row['url']) != (method, url):
                raise ValueError(f'Saved response attached to wrong Burp request: {response_id}')
            confirmed = row['linkConfidence'] == 'CONFIRMED'
            review = not confirmed and not row['reviewCleared']
            unmatched = row['source'] != 'BOTH' or row['browserRequestId'] is None
            wrong_join = not unmatched and row['browserRequestId'] != expected_ref
            wrong_route = row['automaticRoute'] != expected_route
            # Section 7.1 deliberately groups order detail pages by template.
            # Accept the representative order for nested actions only.
            normalized = re.sub(r'( > Order )[1-6]( > )', r'\g<1>1\2', expected_route)
            wrong_normalized_route = wrong_route and row['automaticRoute'] != normalized
            # Cart polling belongs to the view. A confirmed link with the same
            # visible route is still wrong if the recorder treated it as a click.
            confirmed_poll = confirmed and url.endswith('/api/cart/count')
            counts['unmatched'] += unmatched
            counts['wrong_join'] += wrong_join
            counts['wrong_route'] += wrong_route
            counts['wrong_normalized_route'] += wrong_normalized_route
            counts['confirmed_poll'] += confirmed_poll
            counts['wrong_confirmed'] += confirmed and (unmatched or wrong_join or wrong_route or confirmed_poll)
            counts['wrong_confirmed_normalized'] += confirmed and (
                unmatched or wrong_join or wrong_normalized_route or confirmed_poll)
            counts['review'] += review
            if review:
                reasons[row['linkReason']] += 1
            writer.writerow(dict(result, capture=row['captureNo'], actual_browser_ref=row['browserRequestId'],
                                 actual_route=row['automaticRoute'], source=row['source'],
                                 confidence=row['linkConfidence'], reason=row['linkReason'], unmatched=int(unmatched),
                                 wrong_join=int(wrong_join),
                                 wrong_route=int(wrong_route), wrong_normalized_route=int(wrong_normalized_route),
                                 confirmed_poll=int(confirmed_poll), review=int(review)))
    captured = len(answers) - counts['missing_burp']
    review_ratio = counts['review'] / captured if captured else 0
    print(f'expected={len(answers)} captured={captured} review_ratio={review_ratio:.2%} '
          f'unkeyed_rows={len(unkeyed)} unknown_response_ids={sorted(exchanges)} gaps={gaps} cached_requests={len(cached)}')
    print(json.dumps(dict(counts), ensure_ascii=False, sort_keys=True))
    print(json.dumps(dict(reasons), ensure_ascii=False, sort_keys=True))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('case', type=Path)
    parser.add_argument('ledger', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    score(args.case, args.ledger, args.output)
