"""Compare the rows of a case copied before a Burp restart with the same case after reopening it."""
import argparse
import sqlite3
from pathlib import Path

COLUMNS = ('id', 'captureNo', 'manualRank', 'request', 'response', 'selected', 'note',
           'transitionOverride', 'reviewCleared', 'editedFields')

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('before', type=Path)
parser.add_argument('after', type=Path)
args = parser.parse_args()


def rows(path):
    db = sqlite3.connect(path.resolve().as_uri() + '?mode=ro', uri=True)
    return {row[0]: row for row in db.execute(f'SELECT {", ".join(COLUMNS)} FROM exchange')}


before, after = rows(args.before), rows(args.after)
missing = sorted(set(before) - set(after))
changed = sorted(key for key in set(before) & set(after) if before[key] != after[key])
for key in changed:
    fields = [name for name, old, new in zip(COLUMNS, before[key], after[key]) if old != new]
    print(f'changed {key} captureNo={before[key][1]} fields={fields}')
for key in missing:
    print(f'missing {key} captureNo={before[key][1]}')
print(f'before={len(before)} after={len(after)} added={len(set(after) - set(before))} '
      f'missing={len(missing)} changed={len(changed)}')
print('PASS' if not missing and not changed else 'FAIL')
