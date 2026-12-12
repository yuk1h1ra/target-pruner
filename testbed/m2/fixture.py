"""Local traffic and SQLite probes for the M2 Burp Community test."""
import argparse
import hashlib
from pathlib import Path
import random
import sqlite3
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LARGE = random.Random(42).randbytes(3 * 1024 * 1024)
REQUEST_BODY = b"M2 request\x00\xff\r\n"


class Site(BaseHTTPRequestHandler):
    def reply(self, body):
        self.send_response(200)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        self.reply(LARGE if self.path == "/inside/large" else b"M2 fixture\x00\xff")

    def do_POST(self):
        assert self.rfile.read(int(self.headers["Content-Length"])) == REQUEST_BODY
        self.reply(b"M2 received")


def rows(database):
    with sqlite3.connect(f"file:{database}?mode=ro", uri=True) as db:
        assert db.execute("PRAGMA integrity_check").fetchone() == ("ok",)
        return db.execute("SELECT id, captureNo, manualRank, inScope, host, port, secure, url, "
                          "request, response, responseOmitted FROM exchange ORDER BY captureNo").fetchall()


def summarize(rows):
    for identifier, number, rank, scope, host, port, secure, url, req, res, omitted in rows:
        def digest(value):
            return "-" if value is None else f"{len(value)} bytes SHA-256 {hashlib.sha256(value).hexdigest()}"
        print(f"#{number} {identifier} rank={rank} scope={scope} {host}:{port} secure={secure} {url}")
        print(f"  req {digest(req)}; res {digest(res)}; responseOmitted={omitted}")


def verify(database):
    captures = rows(database)
    assert len(captures) == 3
    for row, expected_path in zip(captures, ("/inside/large", "/inside/post", "/outside")):
        _, number, rank, scope, host, port, secure, url, req, res, omitted = row
        assert (host, port, secure) == ("m2.test", 8090, 0)
        assert rank == number * 1000
        assert url == f"http://m2.test:8090{expected_path}"
        assert req.split(b"\r\n", 1)[0].split()[1] == expected_path.encode()
        assert scope == int(expected_path.startswith("/inside/"))
        assert omitted == 1 - scope
        if expected_path == "/inside/large":
            assert res.partition(b"\r\n\r\n")[2] == LARGE
        elif expected_path == "/inside/post":
            assert req.partition(b"\r\n\r\n")[2] == REQUEST_BODY
            assert res.partition(b"\r\n\r\n")[2] == b"M2 received"
        else:
            assert res is None
    summarize(captures)


def snapshot(source, target):
    with sqlite3.connect(f"file:{source}?mode=ro", uri=True) as original, sqlite3.connect(target) as copy:
        original.backup(copy)
    verify(target)


def compare(before, after, added=None):
    previous = rows(before)
    current = rows(after)
    assert previous == current[:len(previous)]
    added = added or []
    assert len(current) == len(previous) + len(added)
    for index, (new, route) in enumerate(zip(current[len(previous):], added), 1):
        assert new[1] == previous[-1][1] + index
        assert new[7] == f"http://m2.test:8090{route}"
        assert new[9].partition(b"\r\n\r\n")[2] == b"M2 fixture\x00\xff"
    print(f"{len(previous)} rows identical by UUID, captureNo, manualRank, metadata and raw bytes")
    summarize(current)


def lock(database, release):
    db = sqlite3.connect(database)
    db.execute("BEGIN IMMEDIATE")
    print("BEGIN IMMEDIATE: write lock acquired", flush=True)
    deadline = time.monotonic() + 180
    while not Path(release).exists() and time.monotonic() < deadline:
        time.sleep(0.2)
    db.rollback()
    print("ROLLBACK: write lock released", flush=True)


def main():
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("serve")
    commands.add_parser("body").add_argument("destination")
    commands.add_parser("verify").add_argument("database")
    copy = commands.add_parser("snapshot")
    copy.add_argument("source")
    copy.add_argument("destination")
    cmp = commands.add_parser("compare")
    cmp.add_argument("before")
    cmp.add_argument("after")
    cmp.add_argument("--added", action="append")
    write_lock = commands.add_parser("lock")
    write_lock.add_argument("database")
    write_lock.add_argument("release")
    args = parser.parse_args()
    if args.command == "serve":
        ThreadingHTTPServer(("127.0.0.1", 8090), Site).serve_forever()
    elif args.command == "body":
        Path(args.destination).write_bytes(REQUEST_BODY)
    elif args.command == "verify":
        verify(args.database)
    elif args.command == "snapshot":
        snapshot(args.source, args.destination)
    elif args.command == "compare":
        compare(args.before, args.after, args.added)
    else:
        lock(args.database, args.release)


if __name__ == "__main__":
    main()
