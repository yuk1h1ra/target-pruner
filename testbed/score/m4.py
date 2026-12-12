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
        assert sorted(row["captureNo"] for row in rows) == list(range(1, 8))
        by_number = {row["captureNo"]: row for row in rows}
        first, second, third = (by_number[i] for i in (1, 2, 3))
        assert first["transitionOverride"] == second["transitionOverride"] == "TOP > Orders > Detail"
        assert second["manualRank"] < first["manualRank"] and second["reviewCleared"]
        assert third["transitionOverride"] == "TOP > Cart"
        assert by_number[4]["transitionOverride"] is None and not by_number[4]["reviewCleared"]
        assert first["dupKey"] == second["dupKey"]
        chosen = db.execute("""
            SELECT value FROM settings JOIN dup_group ON key='duplicate.representative.' || groupNo
            WHERE dupKey=?
        """, (second["dupKey"],)).fetchone()[0]
        assert chosen == second["id"]
        assert by_number[6]["responseOmitted"] and by_number[6]["response"] is None
        large = by_number[5]["response"]
        assert large.split(b"\r\n\r\n", 1)[1] == bytes(range(256)) * 12288
        display = json.loads(db.execute("SELECT value FROM settings WHERE key='ui.display'").fetchone()[0])
        assert display["sort"] == [{"index": 0, "order": "ASCENDING"}]
        tree_display = json.loads(db.execute("SELECT value FROM settings WHERE key='ui.tree'").fetchone()[0])
        assert tree_display["hideDuplicates"] and ["TOP", "Cart"] in tree_display["collapsed"]
        data = []
        for row in rows:
            fields = dict(row)
            for key in ("request", "response"):
                raw = fields[key]
                fields[key] = None if raw is None else [len(raw), hashlib.sha256(raw).hexdigest()]
            data.append(fields)
            print(f'#{row["captureNo"]} rank={row["manualRank"]} selected={row["selected"]} '
                  f'route={row["transitionOverride"]!r} reviewCleared={row["reviewCleared"]} '
                  f'request={fields["request"]} response={fields["response"]}')
        print("Preferred representative: #2")
        print("Display sort:", display["sort"])
        print("Tree display:", tree_display)
        result = {"rows": data, "display": display, "treeDisplay": tree_display, "preferred": chosen}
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
