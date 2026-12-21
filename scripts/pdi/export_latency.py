"""Validate paired latency trials and export aggregate measurements without customer data."""
import csv
from pathlib import Path
import re
from statistics import median
import sys

from export_stress import metrics

CASES = ("baseline", "heap", "ramp", "shock", "contention", "recovery")
VERSIONS = ("23.20", "23.21")


def trace(folder, trial, row):
    log = (folder / f"ferron_10000-{trial}.log").read_text(encoding="utf8", errors="replace")
    events = re.findall(r"^POLICY (\S+) (\d+) (\d+) (\d+) (\d+)", log, re.M)
    if not events or any(e[0] != row["version"] for e in events):
        raise ValueError(f"Policy mismatch at {trial}")
    total = 0
    reduced = restored = None
    changes = []
    timestamps = {}
    for _, before, after, _, ms in events:
        before, after = int(before), int(after)
        # A partial send at a commit boundary has no feedback event.
        if total % 10000 + before > 10000:
            total += 10000 - total % 10000
        total += before
        timestamps[total] = int(ms)
        if before != after:
            changes.append(f"{total}>{after}")
        if after < before and reduced is None:
            reduced = total
        if reduced and after == 10000 and after > before and restored is None:
            restored = total
    if total != int(row["rows"]):
        raise ValueError(f"Unexpected traced row count at {trial}")
    row["changes_row_to_size"] = " ".join(changes)
    row["first_reduction_row"] = reduced
    row["first_restoration_row"] = restored
    row["reaction_ms"] = None
    row["recovery_ms"] = None
    if row["scenario"] in ("shock", "recovery", "ramp") and reduced and reduced > 60000:
        row["reaction_ms"] = timestamps[reduced] - timestamps[60000]
    if row["scenario"] == "recovery" and reduced and reduced <= 120000 and restored and restored > 120000:
        row["recovery_ms"] = timestamps[restored] - timestamps[120000]


def export(folder, rollback):
    with (folder / "results.csv").open() as stream:
        rows = list(csv.DictReader(stream))
    expected = {(case, version, str(i)) for case in CASES for version in VERSIONS for i in range(1, 4)}
    if len(rows) != 37 or len({r["sha256_base64"] for r in rows[:-1]}) != 1:
        raise ValueError("Incomplete matrix or inconsistent samples")
    for trial, row in enumerate(rows, 5):
        count = 2000000 if trial == 41 else 250000
        if int(row["rows"]) != count or int(row["commits"]) != count // 10000:
            raise ValueError(f"Incorrect transaction count at {trial}")
        if trial < 41:
            expected.remove((row["scenario"], row["version"], row["round"]))
        metrics(folder, trial, row)
        trace(folder, trial, row)
    scores = {}
    for version in VERSIONS:
        scores[version] = sum(median(int(r["elapsed_ms"]) for r in rows[:-1]
                                     if r["scenario"] == case and r["version"] == version) for case in CASES)
    if rows[-1]["version"] != min(scores, key=scores.get) or rows[-1]["scenario"] != "baseline":
        raise ValueError("Unexpected full-size validation")
    for trial, mode in enumerate(("duplicate", "duplicate", "cancel", "cancel"), 1):
        path = rollback / f"{mode}-{trial}.log"
        log = path.read_text(errors="replace") + Path(str(path) + ".err").read_text(errors="replace")
        state = "23505" if mode == "duplicate" else "57014"
        if (f"POLICY {VERSIONS[(trial-1)%2]} " not in log or f"ROLLBACK {mode} stored=0" not in log
                or not re.search(f"SQLState={state}.*committed=0 rolledBack=4001", log)):
            raise ValueError(f"Invalid rollback {trial}")
    with (folder / "latency.csv").open("w", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=list(rows[0]), lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)
    print(scores)


if __name__ == "__main__":
    export(Path(sys.argv[1]), Path(sys.argv[-1]))
