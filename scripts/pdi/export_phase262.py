"""Verify -Phase262 or -Phase263 results and export COPY profiles and server wait counts."""
import csv
from pathlib import Path
import re
from statistics import median
import sys

folder = Path(sys.argv[1])
output = Path(sys.argv[2])
with (folder / "results.csv").open() as handle:
    results = list(csv.DictReader(handle))
formats = bool(results and "variant" in results[0])
variants = ("csv_single", "csv_double", "binary_single", "binary_double") if formats else (
    "256", "512", "1024", "2048", "4096")
key_column = "variant" if formats else "buffer_kib"
if len(results) != 3 * len(variants) or len({r["sha256_base64"] for r in results}) != 1:
    raise ValueError("Expected three rounds with identical database digests")
records = []
events = set()
for i, row in enumerate(results, 1):
    lines = (folder / f"stream_10000-{i}.log").read_text(encoding="utf8", errors="replace").splitlines()
    copy = next(line for line in lines if "COPY committed=" in line)
    server = next(line for line in lines if line.startswith("SERVER "))
    stats, samples = server.split(" samples=")
    metrics = dict(re.findall(r"(\w+)=(\d+)", copy + " " + stats))
    if formats:
        fmt, buffering = row["variant"].split("_")
        flags = f"format={fmt.upper()} doubleBuffer={str(buffering == 'double').lower()}"
        if flags not in copy or row["rows"] != "2000000" or "rollback=not_required" not in copy:
            raise ValueError(f"Unexpected stream profile in run {i}")
        row["buffer_kib"] = "2048"
    if (metrics.pop("bufferKiB") != row["buffer_kib"] or metrics["commands"] != "1"
            or metrics["committed"] != row["rows"]):
        raise ValueError(f"Incorrect COPY configuration in run {i}")
    counts = dict(re.findall(r"(\w+)=(\d+)", samples))
    if not counts:
        raise ValueError(f"No server samples in run {i}")
    events.update(counts)
    records.append({**row, **metrics, **counts})

for fmt in ("csv", "binary") if formats else ("csv",):
    if len({r["bytes"] for r in records if r.get("variant", "csv").startswith(fmt)}) != 1:
        raise ValueError(f"Inconsistent {fmt} payload length")
for size in variants:
    group = [r for r in records if r[key_column] == size]
    if sorted(r["round"] for r in group) != ["1","2","3"]:
        raise ValueError("Expected one measurement per variant per round")
    timings = [int(r["elapsed_ms"]) for r in group]
    print(size, timings, round(int(group[0]["rows"]) * 1000 / median(timings)),
          {k: median(int(r[k]) for r in group) for k in ("writes","encodeMs","sendMs","endMs","gcMs")})
totals = {key: sum(int(r.get(key,0)) for r in records) for key in sorted(events)}
print(totals, "total", sum(totals.values()))
for key in ("walBytes","peakHeapBytes","gcMs"):
    print(key, median(int(r[key]) for r in records))
with output.open("w", newline="", encoding="utf8") as f:
    writer = csv.DictWriter(f, fieldnames=[*results[0], *metrics, *sorted(events)], restval=0, lineterminator="\n")
    writer.writeheader()
    writer.writerows(records)
