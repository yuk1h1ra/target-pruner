import argparse
import csv
import itertools
import re
import sqlite3
from pathlib import Path


def database(path):
    connection = sqlite3.connect(path.resolve().as_uri() + '?mode=ro', uri=True)
    connection.row_factory = sqlite3.Row
    return connection


def capture(connection):
    rows = connection.execute('''SELECT exchange.*, groupNo FROM exchange
                                 LEFT JOIN dup_group USING (dupKey) ORDER BY captureNo''').fetchall()
    by_step = {}
    for row in rows:
        head = row['request'].split(b'\r\n\r\n', 1)[0]
        tag = re.search(rb'^X-M3-Step:[ \t]*(\d{2})\r?$', head, re.MULTILINE | re.IGNORECASE)
        if not tag or tag[1] in by_step:
            raise ValueError(f'Missing or duplicate step in captureNo={row["captureNo"]}')
        by_step[tag[1].decode()] = row
    return by_step


def score(actual, answers):
    unknown = set(actual) - set(answers)
    if unknown:
        raise ValueError(f'Unexpected steps: {sorted(unknown)}')
    missing = set(answers) - set(actual)
    false_selected, missed_selected, other_mismatches = [], [], []
    for step, row in sorted(actual.items()):
        expected = answers[step]
        if (row['method'], row['url']) != (expected['method'], expected['url']):
            other_mismatches.append((step, 'method/url'))
        if row['groupNo'] is None:
            other_mismatches.append((step, 'group number'))
        if bool(row['inScope']) != expected['url'].startswith('http://shop.mock:8090/shop/'):
            other_mismatches.append((step, 'target scope'))
        if row['responseOmitted'] == row['inScope'] or (row['response'] is None) == row['inScope']:
            other_mismatches.append((step, 'response policy'))
        if row['selected'] and expected['selected'] == '0':
            false_selected.append(step)
        if not row['selected'] and expected['selected'] == '1':
            missed_selected.append(step)
        expected_note = 'パスパラメーターではない場合、診断対象外です' if expected['path_note'] == '1' else ''
        if row['note'] != expected_note:
            other_mismatches.append((step, 'note'))
        print(f"{step} capture={row['captureNo']:02d} selected={row['selected']} "
              f"group={row['groupNo']} expected={expected['group']} mime={row['responseMime']}")
    false_merges, missed_merges = [], []
    for a, b in itertools.combinations(sorted(actual), 2):
        expected_same = answers[a]['group'] == answers[b]['group']
        actual_same = actual[a]['groupNo'] == actual[b]['groupNo']
        if actual_same and not expected_same:
            false_merges.append((a, b))
        if expected_same and not actual_same:
            missed_merges.append((a, b))
    unlinked = sum(row['linkConfidence'] != 'CONFIRMED' and not row['reviewCleared'] for row in actual.values())
    print(f'Captured: {len(actual)}/{len(answers)}, missing: {sorted(missing)}')
    print(f'Selection false positives ({len(false_selected)}): {false_selected}')
    print(f'Selection misses ({len(missed_selected)}): {missed_selected}')
    print(f'False merges ({len(false_merges)}): {false_merges}')
    print(f'Missed duplicate pairs ({len(missed_merges)}): {missed_merges}')
    print(f'Other mismatches: {other_mismatches}')
    print(f'Deduplication review: not applicable; attribution pending: {unlinked}/{len(actual)}')
    return bool(missing or false_selected or missed_selected or false_merges or missed_merges or other_mismatches)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('case', type=Path)
    parser.add_argument('--snapshot', type=Path)
    parser.add_argument('--compare', type=Path)
    args = parser.parse_args()
    with (Path(__file__).parents[1] / 'answers' / 'same-request.csv').open(newline='') as source:
        answers = {row['step']: row for row in csv.DictReader(source)}
    with database(args.case) as current:
        actual = capture(current)
        failed = score(actual, answers)
        if args.snapshot:
            with sqlite3.connect(args.snapshot) as snapshot:
                current.backup(snapshot)
        if args.compare:
            with database(args.compare) as snapshot:
                before = capture(snapshot)
                if {step: dict(row) for step, row in before.items()} != {step: dict(row) for step, row in actual.items()}:
                    raise SystemExit('Restart comparison failed')
                print(f'Restart comparison: all {len(actual)} rows and group numbers match byte-for-byte')
        raise SystemExit(int(failed))
