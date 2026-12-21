"""Generate matched CSV samples in the disposable PostgreSQL benchmark directory."""
import csv
import sys
from contextlib import ExitStack
from pathlib import Path

folder = Path(sys.argv[1])
with ExitStack() as stack:
    source = stack.enter_context(Path(sys.argv[2]).open(encoding="utf-8-sig", newline=""))
    reader = csv.reader(source)
    header = next(reader)
    writers = {}
    for percent in (0, 1, 10):
        dest = stack.enter_context((folder / f"sample-{percent}.csv").open("x", encoding="utf8", newline=""))
        writers[percent] = csv.writer(dest, lineterminator="\n")
        writers[percent].writerow(header)
    for i in range(1, 250001):
        row = next(reader)
        if len(row) != 12 or int(row[0]) != i or any(len(row[k]) > 64 for k in (2, 3, 4)):
            raise ValueError(f"Invalid source row {i}")
        for percent, writer in writers.items():
            sample = row.copy()
            if percent and i % (100 // percent) == 0:
                sample[2 + (i // (100 // percent)) % 3] = "X" * 65
            writer.writerow(sample)
