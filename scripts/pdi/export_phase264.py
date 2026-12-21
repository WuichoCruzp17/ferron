"""Export the three isolated Windows resource profiles."""
import csv
import math
from pathlib import Path
import re
from statistics import mean, median
import sys


def read(path):
    with path.open(newline="") as f:
        return list(csv.DictReader(f))


def summarize(samples, start, end):
    previous = {}
    usage = []
    for ms, group in sorted(samples.items()):
        if not start <= ms <= end:
            continue
        rss = sum(v[1] for v in group.values())
        if previous:
            diff = [sum(v[k]-previous[pid][k] for pid, v in group.items() if pid in previous)
                    for k in (0, 2, 3)]
            usage.append((ms-last, rss, *diff))
        previous, last = group, ms
    if len(usage) < 10:
        raise ValueError("Insufficient samples")
    interval, rss, ticks, reads, writes = zip(*usage)
    return dict(samples=len(usage), observed_ms=sum(interval),
                cpu_avg_pct=round(sum(ticks)/sum(interval)/100, 2),
                cpu_peak_pct=round(max(t/d for t,d in zip(ticks,interval))/100, 2),
                rss_avg_mib=round(mean(rss)/2**20, 2), rss_peak_mib=round(max(rss)/2**20, 2),
                read_bytes=sum(reads), write_bytes=sum(writes))


def profile(folder, run, row):
    probes = read(folder / f"probe-{run}.csv")
    start, end = [int(r["ms"]) for r in probes if r["phase"] in ("start","end")]
    if abs(end-start-int(row["elapsed_ms"])) > 100:
        raise ValueError("Clock mismatch")
    for phase in ("idle", "load"):
        values = sorted(int(r["latency_us"]) for r in probes if r["phase"] == phase
                        and (phase == "idle" or start <= int(r["ms"]) <= end))
        if len(values) < 50:
            raise ValueError("Too few probes")
        row[phase+"_n"] = len(values)
        row[phase+"_median_us"] = median(values)
        row[phase+"_p95_us"] = values[math.ceil(.95*len(values))-1]
    log = (folder / f"stream_10000-{run}.log").read_text(errors="replace")
    if "format=BINARY doubleBuffer=true" not in log or "COPY committed=2000000 commands=1 bufferKiB=2048" not in log:
        raise ValueError("Unexpected COPY profile")
    for k in ("walBytes", "gcMs", "blockedSessions"):
        row[k] = int(re.search(k+r"=(\d+)",log)[1])
    groups = {key:{} for key in ("java", "rust", "postgres", "volume")}
    for r in read(folder / f"process-{run}.csv"):
        group = groups[r["role"]].setdefault(int(r["ms"]), {})
        group[r["pid"],r["created"]] = tuple(int(r[k]) for k in ("cpu_ticks","rss","reads","writes"))
    for role, samples in groups.items():
        stats = summarize(samples, start, end)
        if role == "volume":
            for k in list(stats):
                if k.startswith(("cpu", "rss")):
                    stats[k] = ""
        yield dict(**row, role=role, **stats)


def main(folder, output):
    runs = read(folder / "results.csv")
    if len(runs)!=3 or len({r["sha256_base64"] for r in runs})!=1:
        raise ValueError("Expected three matching digests")
    rows = [item for i,r in enumerate(runs,1) for item in profile(folder,i,r)]
    with output.open("w", newline="") as f:
        writer = csv.DictWriter(f,fieldnames=list(rows[0]),lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)
    for role in ("java","rust","postgres","volume"):
        print(role, {k:median(float(r[k]) for r in rows if r["role"]==role)
                     for k in rows[0] if k not in ("variant","role","sha256_base64")
                     and (role=="java" or k in ("cpu_avg_pct","cpu_peak_pct","rss_avg_mib","rss_peak_mib","read_bytes","write_bytes"))
                     and (role!="volume" or k.endswith("bytes"))})


if __name__=="__main__":
    main(Path(sys.argv[1]),Path(sys.argv[2]))
