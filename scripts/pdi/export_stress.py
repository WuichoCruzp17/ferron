"""Collect the controlled PostgreSQL stress runs without reading customer values."""
import argparse
import csv
import math
from pathlib import Path
import re
import statistics

CASES = ("baseline", "heap", "latency", "contention")


def metrics(folder, index, row):
    log = (folder / f"{row['mode']}-{index}.log").read_text(encoding="utf8", errors="replace")
    for key in ("clients", "queries", "observations", "withBlockers", "blockedSessions",
                "maxExecuteBatchNs", "maxReadNs"):
        match = re.search(r"\b" + key + r"=(\d+)", log)
        if not match:
            raise ValueError(f"Missing {key} in trial {index}")
        row[key] = int(match[1])
    contention = row["scenario"] == "contention"
    if (row["clients"] != (3 if contention else 0) or (row["queries"] > 0) != contention
            or row["observations"] < 1 or (contention and not row["withBlockers"])):
        raise ValueError(f"Unexpected stress clients or blocking in trial {index}")
    if int(row["heap_mib"]) != (256 if row["scenario"] == "heap" else 2048):
        raise ValueError(f"Unexpected heap limit in trial {index}")
    row["rows_s"] = round(int(row["rows"]) * 1000 / int(row["elapsed_ms"]))
    with (folder / f"probe-{index}.csv").open() as stream:
        probes = list(csv.DictReader(stream))
    for phase in ("idle", "load"):
        values = sorted(int(p["latency_us"]) for p in probes if p["phase"] == phase)
        if not values:
            raise ValueError(f"Missing {phase} samples for trial {index}")
        row[phase + "_samples"] = len(values)
        row[phase + "_p50_us"] = statistics.median(values)
        row[phase + "_p95_us"] = values[math.ceil(0.95 * len(values)) - 1]


def export(folder):
    with (folder / "results.csv").open() as stream:
        rows = list(csv.DictReader(stream))
    key = "strategy" if rows and "strategy" in rows[0] else "adaptive"
    flags = ("OFF", "MEMORY", "LATENCY", "BALANCED") if key == "strategy" else ("False", "True")
    expected = {(case, flag, str(i)) for case in CASES for flag in flags for i in (1, 2)}
    if len(rows) != len(expected) or len({r["sha256_base64"] for r in rows}) != 1:
        raise ValueError("Incomplete matrix or inconsistent destination hashes")
    for i, row in enumerate(rows, 1):
        expected.remove((row["scenario"], row[key], row["round"]))
        if int(row["commits"]) != math.ceil(int(row["rows"]) / 10000):
            raise ValueError(f"Unexpected transaction count in trial {i}")
        metrics(folder, i, row)
    for i in range(len(rows) + 1, len(rows) + len(flags) + 1):
        log = (folder / f"duplicate-{i}.log").read_text(encoding="utf8", errors="replace")
        if "ROLLBACK duplicate stored=0" not in log:
            raise ValueError(f"Missing rollback verification for trial {i}")
    with (folder / "stress.csv").open("w", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=list(rows[0]), lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    export(parser.parse_args().folder)
