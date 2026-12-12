"""Capture M4 fixture traffic and verify the GUI edits in the saved case."""
import argparse
import hashlib
import json
import sqlite3
from pathlib import Path
from urllib.request import ProxyHandler, build_opener


TARGETS = [
    "/shop/orders/41",
    "/shop/orders/42",
    "/shop/cart?action=add",
    "/shop/cart?action=remove",
    "/shop/download?id=7",
    "/outside",
    "/shop/static.png",
]


def replay():
    opener = build_opener(ProxyHandler({"http": "http://127.0.0.1:8080"}))
    for target in TARGETS:
        with opener.open("http://shop.mock:8090" + target, timeout=10) as response:
            body = response.read()
            print(response.status, target, len(body), hashlib.sha256(body).hexdigest())


def verify(path, snapshot):
    with sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True) as db:
        db.row_factory = sqlite3.Row
        rows = db.execute("SELECT * FROM exchange ORDER BY manualRank, captureNo").fetchall()
        assert [row["captureNo"] for row in rows] == [5, 2, 1, 3, 4, 6, 7]
        by_number = {row["captureNo"]: row for row in rows}
        note = by_number[1]
        assert not note["selected"] and note["note"] == "M4 checked\nSecond line"
        assert note["transitionOverride"] == "TOP > Orders > Detail"
        assert note["reviewCleared"] and by_number[2]["reviewCleared"] and by_number[2]["selected"]
        assert note["dupKey"] != by_number[2]["dupKey"]
        assert by_number[3]["dupKey"] == by_number[4]["dupKey"]
        assert by_number[6]["responseOmitted"] and by_number[6]["response"] is None
        large = by_number[5]["response"]
        assert large.split(b"\r\n\r\n", 1)[1] == bytes(range(256)) * 12288
        overrides = [list(row) for row in db.execute(
            "SELECT kind, host, scopeKey, decision FROM override ORDER BY kind, host, scopeKey"
        )]
        assert overrides == [
            ["PARAM", "shop.mock", "action", "LITERAL"],
            ["SEGMENT", "shop.mock", '[[""],["shop"],["orders"]]', "LITERAL"],
        ]
        display = json.loads(db.execute("SELECT value FROM settings WHERE key='ui.display'").fetchone()[0])
        assert display["sort"] == [{"index": 0, "order": "ASCENDING"}]
        top_url = db.execute("SELECT value FROM settings WHERE key='path.topUrl'").fetchone()[0]
        assert top_url == "http://shop.mock:8090/shop/"
        data = []
        for row in rows:
            fields = dict(row)
            for key in ("request", "response"):
                raw = fields[key]
                fields[key] = None if raw is None else [len(raw), hashlib.sha256(raw).hexdigest()]
            data.append(fields)
            print(f'#{row["captureNo"]} rank={row["manualRank"]} selected={row["selected"]} '
                  f'reviewCleared={row["reviewCleared"]} request={fields["request"]} response={fields["response"]}')
        print("Overrides:", overrides)
        print("Display sort:", display["sort"])
        print("TOP URL:", top_url)
        result = {"rows": data, "display": display, "overrides": overrides, "topUrl": top_url}
        if snapshot.exists():
            assert json.loads(snapshot.read_text()) == result
            print("PASS: GUI edits, stable numbers, display and raw message digests match the pre-restart snapshot")
        else:
            snapshot.write_text(json.dumps(result, ensure_ascii=False))
            print("PASS: pre-restart persisted edits match the test scenario")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--case", type=Path)
    parser.add_argument("--snapshot", type=Path)
    args = parser.parse_args()
    if args.case is None:
        replay()
    else:
        verify(args.case, args.snapshot)
