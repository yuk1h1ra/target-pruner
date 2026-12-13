"""Compare the M6 Burp export and verify cells pasted into Calc."""
import argparse
import csv
import hashlib
import io
import sqlite3
import zipfile
from html.parser import HTMLParser
from pathlib import Path
from xml.etree import ElementTree

HEADERS = ("No.", "メソッド", "URL", "パラメーター", "遷移", "備考欄")
URL = "http://shop.mock:8090/shop/measure"
PATH_NOTE = "パスパラメーターではない場合、診断対象外です"
REVIEW_NOTE = PATH_NOTE + "／遷移要確認"
SIGN_IN = "TOP > Sign in"
ORDER = SIGN_IN + " > Order 1"
API = "/api/orders/1"

# Recorded testbed operations and request payloads, in the expected tree order.
EXPECTED = [
    ("POST", "/orders", "user=demo", SIGN_IN, ""),
    ("GET", "/item/1", "", ORDER, PATH_NOTE),
    ("GET", API + "/summary", "", ORDER + " > Load details", PATH_NOTE),
    ("GET", API + "/prices", "", ORDER + " > Load details", PATH_NOTE),
    ("GET", API + "/stock", "", ORDER + " > Load details", PATH_NOTE),
    ("PUT", API + "/state", '{"quantity":2}', ORDER + " > Replace order", ""),
    ("PATCH", API + "/state", '{"status":"ready"}', ORDER + " > Edit status", ""),
    ("DELETE", API + "/state", "", ORDER + " > Remove order", ""),
    ("GET", API + "/twin", "", ORDER + " > Parallel twins", REVIEW_NOTE),
    ("GET", API + "/check", "", ORDER + " > Quick check", REVIEW_NOTE),
    ("GET", API + "/refresh", "", ORDER + " > Quick check", REVIEW_NOTE),
    ("GET", "/page/2", "", SIGN_IN + " > Next page", PATH_NOTE),
    ("GET", "/search?q={文字列}", "q=boots", SIGN_IN + " > Keyword（Enter）", ""),
]
CALC_NOTES = [
    (2, "0007"),
    (4, "12345678901234567890"),
    (5, '一行目\n二行目, "引用" & <タグ>'),
    (6, "=1+2"),
    (7, "a" * 32800),
]
SUFFIX = "…（以下省略）"
OFFICE = "{urn:oasis:names:tc:opendocument:xmlns:office:1.0}"
TABLE = "{urn:oasis:names:tc:opendocument:xmlns:table:1.0}"
TEXT = "{urn:oasis:names:tc:opendocument:xmlns:text:1.0}"


def compare_csv(actual_path, expected_path):
    stream = io.StringIO(newline="")
    writer = csv.writer(stream)
    writer.writerow(HEADERS)
    for index, (method, path, parameters, transition, note) in enumerate(EXPECTED, 1):
        writer.writerow((index, method, URL + path, parameters, transition, note))
    expected = stream.getvalue().encode("utf-8-sig")
    expected_path.write_bytes(expected)
    actual = actual_path.read_bytes()
    assert actual == expected, "CSV differs from the expected bytes"
    print(f"CSV byte comparison PASS: {len(EXPECTED)} rows, {len(actual)} bytes")
    print(f"SHA-256: {hashlib.sha256(actual).hexdigest()}")


def prepare_calc(case):
    if not case.is_file():
        raise FileNotFoundError(case)
    with sqlite3.connect(case) as db:
        db.executemany(
            """UPDATE exchange SET note=?, editedFields='["note"]' WHERE captureNo=?""",
            ((value, number) for number, value in CALC_NOTES),
        )


class ClipboardTable(HTMLParser):
    def __init__(self):
        super().__init__()
        self.rows = []
        self.cell = None

    def handle_starttag(self, tag, attrs):
        if tag == "tr":
            self.rows.append([])
        elif tag == "td":
            self.cell = []
        elif tag == "br" and self.cell is not None:
            self.cell.append("\n")

    def handle_endtag(self, tag):
        if tag == "td":
            self.rows[-1].append("".join(self.cell))
            self.cell = None

    def handle_data(self, data):
        if self.cell is not None:
            self.cell.append(data)


def check_calc(path, clipboard_path):
    clipboard = ClipboardTable()
    clipboard.feed(clipboard_path.read_text(encoding="utf-8"))
    with zipfile.ZipFile(path) as archive:
        document = ElementTree.fromstring(archive.read("content.xml"))
    sheet = document.find(f".//{TABLE}table")
    rows = sheet.findall(f"{TABLE}table-row")
    for index, (_, expected) in enumerate(CALC_NOTES, 1):
        cell = rows[index].findall(f"{TABLE}table-cell")[5]
        assert cell.get(f"{OFFICE}value-type") == "string", (index, cell.attrib)
        assert f"{TABLE}formula" not in cell.attrib, (index, cell.attrib)
        paragraphs = cell.findall(f"{TEXT}p")
        actual = "\n".join("".join(paragraph.itertext()) for paragraph in paragraphs)
        shortened = len(expected) > 32767
        if shortened:
            expected = expected[:32767 - len(SUFFIX)] + SUFFIX
        assert clipboard.rows[index][5] == expected, (index, "clipboard value differs")
        if shortened and actual != expected:
            assert actual.replace("\n", "") == expected, (index, len(actual), len(expected))
            print(f"Calc F{index + 1}: string, clipboard {len(expected)} characters with suffix; "
                  f"Calc inserted {actual.count(chr(10))} line breaks")
        else:
            assert actual == expected, (index, len(actual), len(expected), actual[:80])
            print(f"Calc F{index + 1}: string, {len(actual)} characters, value preserved")


parser = argparse.ArgumentParser()
commands = parser.add_subparsers(dest="command", required=True)
csv_parser = commands.add_parser("csv")
csv_parser.add_argument("actual", type=Path)
csv_parser.add_argument("expected", type=Path)
commands.add_parser("prepare-calc").add_argument("case", type=Path)
calc_parser = commands.add_parser("calc")
calc_parser.add_argument("ods", type=Path)
calc_parser.add_argument("clipboard", type=Path)
args = parser.parse_args()
if args.command == "csv":
    compare_csv(args.actual, args.expected)
elif args.command == "prepare-calc":
    prepare_calc(args.case)
else:
    check_calc(args.ods, args.clipboard)
