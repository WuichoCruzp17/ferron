"""Run from repo root with Python 3 and a release ferron-worker."""
import os
import csv, hashlib, io, json, struct, subprocess, sys, tempfile, time
from pathlib import Path

compare_memory = "--compare-memory" in sys.argv
if compare_memory:
    index = sys.argv.index("--compare-memory")
    if len(sys.argv) <= index + 1 or "--compare" in sys.argv:
        raise ValueError("Use --compare-memory AFTER_WORKER BEFORE_WORKER")
    diagnostic = Path(sys.argv.pop(index + 1)).resolve()
    sys.argv[index] = "--compare"
customers = "--customers" in sys.argv
if customers:
    sys.argv.remove("--customers")
vary_json = "--vary-json" in sys.argv
if vary_json:
    sys.argv.remove("--vary-json")
compare = "--compare" in sys.argv
if compare:
    sys.argv.remove("--compare")
memory = "--memory" in sys.argv
if memory:
    sys.argv.remove("--memory")
sweep = "--fields" in sys.argv
if customers and (not compare or vary_json):
    raise ValueError("--customers requires --compare without --vary-json")
if sum((memory, sweep, compare)) > 1:
    raise ValueError("Use one diagnostic mode at a time")
if sweep:
    sys.argv.remove("--fields")
worker = Path(sys.argv[1] if len(sys.argv)>1 else "target/release/ferron-worker.exe").resolve()
rows = int(sys.argv[2]) if len(sys.argv)>2 else 2_000_000
if rows <= 0 or rows % 1000:
    raise ValueError("Use a positive multiple of 1000")
fields = dict(id="integer", customer="string", sku="string", units="integer",
              price="float", tax="float", paid="boolean", country="string",
              status="string", notes="string", details="json", features="vector")
columns = [dict(propertyName=k, dataType=v, nullable=False, isPrimaryKey=k=="id",
                isGenerated=False, updatable=k!="id") for k,v in fields.items()]
rules = [dict(id="exclude"+str(i), action="REJECT",
              condition=dict(field="status", operator="equals", value=status))
         for i,status in enumerate("fraud void hold expired blocked duplicate cancelled returned".split())]

def generate(path, dirty):
    buf=io.StringIO()
    out=csv.writer(buf,lineterminator="\n")
    for i in range(1000):
        k=i%100
        data=[f"C{i:06}",f"ITEM-{i%97}",i%8+1,f"{i+1}.95","0.16",
              "true" if i%3 else "false",("MX","US","ES")[i%3],
              ("cancelled","returned")[k] if k<2 else "paid",
              'Env\u00edo, "urgente"\n' + "zona "*(1+i%32),
              '{"channel":"store","items":[1,2],"gift":false}',
              '[1.2,0.5,1,2,0.9,4,5,6,7,8,9,10,11,12,13,14]']
        if vary_json:
            data[9] = data[9].replace("store", f"s{i:04d}")
        if dirty and 2<=k<=7:
            index,value=[(0,""),(2,"1x"),(3,"NaN"),(5,"yes"),(9,"{"),(10,'[1,"x"]')][k-2]
            data[index]=value
        out.writerow(data)
    # Build a repeatable block with unique order IDs across blocks.
    data=buf.getvalue().encode().split(b'\n')
    tail=[data[i]+b'\n'+data[i+1]+b'\n' for i in range(0,2000,2)]
    with path.open("wb") as f:
        f.write((",".join(fields)+"\n").encode())
        for start in range(0,rows,1000):
            f.write(b''.join(str(start+i+1).encode()+b','+part for i,part in enumerate(tail)))

def run(path, active, expected, mode, digest=None):
    config=dict(version=1, concurrency=1, defaultAction="API", reportMode="metrics",
                errorPolicy="FAIL_FAST",chunkSize=650,csvOptions=dict(hasHeaders=True,chunkSize=50000),
                schema=dict(entityName="Orders",primaryKeys=["id"],columns=columns),
                rules=rules if active else [])
    if customers:
        config["schema"] = json.loads(Path("docs/customers.json").read_text(encoding="utf-8-sig"))["schema"]
        config["rules"] = []
    start=time.perf_counter()
    binary = Path("target/release/ferron-worker.exe").resolve() if mode == "baseline" else worker
    args = [binary, path, "--typed-v1-prefetch"]
    if mode != "off":
        args.append("--profile")
    env = dict(os.environ, FERRON_PROFILE_FIELDS="1" if mode == "fields" else "0")
    with subprocess.Popen(args, env=env, stdin=-1, stdout=-1) as p:
        def send(message):
            p.stdin.write(json.dumps(message).encode()+b"\n")
            p.stdin.flush()
        def read(n):
            b=p.stdout.read(n)
            if len(b)!=n: raise EOFError("Incomplete worker response")
            return b
        try:
            send(config)
            if read(4)!=b"FTB1": raise ValueError("Unexpected transport")
            count=chunks=0
            while True:
                b=read(int.from_bytes(read(4),"big"))
                if b[0]==0:
                    msg=json.loads(b[1:])
                    if "error" in msg:raise RuntimeError(msg["error"])
                    if "report" in msg:break
                    continue
                end=5+int.from_bytes(b[1:5],"big")
                meta=json.loads(b[5:end])
                width,n=struct.unpack_from(">II",b,end)
                if b[0]!=1 or width!=len(config["schema"]["columns"]) or not 0<n<=650:raise ValueError("Bad frame")
                if digest is not None:
                    digest.update(b)
                count+=n
                chunks+=1
                send(dict(chunkId=meta["chunkId"],started=True,succeeded=True,resultCount=n))
            if p.wait(timeout=30):raise RuntimeError("Worker failed")
        finally:
            if p.poll() is None:p.kill()
    report=msg["report"]
    m=report["metrics"]
    if (m["totalRead"],m["rejectedCount"],m["validCount"],count,m["apiDispatchedCount"],m["chunksSucceeded"],m["chunksFailed"])!=(rows,expected,rows-(rows*6//100 if path.stem=='dirty' else 0),rows-expected,rows-expected,chunks,0):
        raise ValueError(m)
    elapsed = round((time.perf_counter()-start)*1000)
    stats = report.get("rustProfile", {})
    allocations = stats.pop("allocations", None)
    if memory and (allocations is not None) != (mode == "memory"):
        raise ValueError("Use an alloc-profile worker and a separate normal release baseline")
    if allocations is not None:
        stages = allocations["stages"]
        live = sum(v["bytes"] + v["growth"] - v["freed"] - v["shrink"] for v in stages.values())
        if live != allocations["liveBytes"] or not 0 <= live <= allocations["peakBytes"]:
            raise ValueError("Inconsistent heap counters")
        stats["peakBytes"] = allocations["peakBytes"]
        stats["liveBytes"] = live
        stats.update({f"{k}_{metric}": v for k,counts in stages.items() for metric,v in counts.items()})
    detail = stats.pop("conversionByType", None)
    if (detail is not None) != (mode == "fields") or bool(stats) != (mode != "off"):
        raise ValueError("Unexpected profiling mode")
    if detail is not None:
        bad = rows//100 if path.stem == "dirty" else 0
        for kind in set(fields.values()):
            x = detail[kind]
            errors = 0 if kind == "string" else bad
            total = rows * list(fields.values()).count(kind) - (bad if kind == "string" else 0)
            if x["ok"] + x["errors"] != total or x["errors"] != errors:
                raise ValueError((kind, x))
            for key, value in x.items():
                stats[kind + "_" + key] = value
    return dict(elapsedMs=elapsed,rows=rows,valid=m['validCount'],delivered=count,
                rejected=expected,chunks=chunks,**stats)

root=Path(tempfile.mkdtemp(prefix="orders-",dir="target"))
print(root,hashlib.sha256(worker.read_bytes()).hexdigest(),flush=True)
with tempfile.TemporaryDirectory(dir=root) as tmp:
    if compare:
        if customers:
            path = Path("docs/customers.csv").resolve()
        else:
            path = Path(tmp)/"dirty.csv"
            generate(path, True)
        versions = [("before", worker), ("after", Path("target/release/ferron-worker.exe").resolve())]
        if compare_memory:
            memory = True
            versions[1] = ("after", diagnostic)
        reference = None
        with (root/"paired.csv").open("w", newline="") as out:
            writer = csv.writer(out)
            extra = ["csv_allocs", "csv_bytes", "csv_growth", "peakBytes"] if compare_memory else []
            writer.writerow(["round","version","elapsedMs","delivered","rejected","sha256",*extra])
            for rnd in range(3 if compare_memory else 5):
                for label, worker in (versions[::-1] if rnd % 2 else versions):
                    digest = hashlib.sha256()
                    result = run(path, True, 0 if customers else rows*8//100, "memory" if compare_memory else "off", digest)
                    current = digest.hexdigest()
                    if reference is not None and current != reference:
                        raise ValueError("FTB1 data frames differ")
                    reference = current
                    writer.writerow([rnd+1,label,result["elapsedMs"],result["delivered"],result["rejected"],current,*(result[key] for key in extra)])
                    out.flush()
                    print(rnd+1,label,result["elapsedMs"],flush=True)
        sys.exit(0)
    paths=[Path(tmp)/name for name in ("clean.csv","dirty.csv")]
    for i,path in enumerate(paths):generate(path,i)
    cases={"control":(paths[0],False,0),"rules":(paths[0],True,rows//50),
           "invalid":(paths[1],False,rows*6//100),"mixed":(paths[1],True,rows*8//100)}
    results = []
    for rnd in range(3):
        names = list(cases)
        for name in names[rnd:] + names[:rnd]:
            modes = ["basic"]
            if memory:
                modes = ["memory", "baseline"] if name == "mixed" else ["memory"]
                if rnd % 2:
                    modes.reverse()
            elif sweep:
                modes = ["fields", "basic", "off"] if name == "mixed" else ["fields"]
                modes = modes[rnd:] + modes[:rnd]
            for mode in modes:
                record = dict(round=rnd+1, case=name, **run(*cases[name], mode))
                if sweep or memory:
                    record["mode"] = mode
                results.append(record)
                print(rnd+1, name, mode, record["elapsedMs"], record["rejected"], flush=True)
    with (root/"runs.csv").open("w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=list(results[0]))
        writer.writeheader()
        writer.writerows(results)
