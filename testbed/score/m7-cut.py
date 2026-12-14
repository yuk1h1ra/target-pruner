"""Copy a case and drop the exchanges captured after a capture number.

The M7 cases also hold rows from tests run after the scored recording and CSV export (restart, save failure,
snapshot). Cutting them off reproduces the case as it was when the export was compared with the answer table.

usage: python3 m7-cut.py <source case> <destination case> <last captureNo to keep>
"""
import sqlite3
import sys

source, destination, last = sys.argv[1], sys.argv[2], int(sys.argv[3])
with sqlite3.connect("file:" + source + "?mode=ro", uri=True) as src, sqlite3.connect(destination) as dst:
    src.backup(dst)
    removed = dst.execute("DELETE FROM exchange WHERE captureNo > ?", (last,)).rowcount
    print(f"kept captureNo <= {last}; removed {removed} rows")
