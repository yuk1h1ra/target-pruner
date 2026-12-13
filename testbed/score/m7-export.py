"""Compare the M7 default CSV against the edited mock-shop case truth."""
import argparse
import csv
import hashlib
from itertools import zip_longest
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("actual", type=Path)
args = parser.parse_args()
expected_path = Path(__file__).resolve().parents[1] / "answers" / "m7-export.csv"
actual_bytes = args.actual.read_bytes()
assert actual_bytes.startswith(b"\xef\xbb\xbf"), "Missing UTF-8 BOM"
assert b"\n" not in actual_bytes.replace(b"\r\n", b""), "Found non-CRLF line ending"
with expected_path.open(newline="", encoding="utf-8") as expected_file, \
        args.actual.open(newline="", encoding="utf-8-sig") as actual_file:
    expected = list(csv.reader(expected_file))
    actual = list(csv.reader(actual_file))

assert actual[0] == expected[0], "Unexpected CSV header"
print(f"UTF-8 BOM and CRLF PASS; actual={len(actual) - 1} expected={len(expected) - 1} data rows")
print(f"SHA-256: {hashlib.sha256(actual_bytes).hexdigest()}")
differences = 0
for number, (want, got) in enumerate(zip_longest(expected[1:], actual[1:]), 1):
    if want != got:
        differences += 1
        print(f"Row {number}: expected {want!r}, actual {got!r}")
print(f"Different rows: {differences}")
raise SystemExit(bool(differences))
