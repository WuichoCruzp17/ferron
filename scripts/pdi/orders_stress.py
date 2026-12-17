"""Run from repo root with Python 3 and a release ferron-worker."""
import csv, hashlib, io, json, struct, subprocess, sys, tempfile, time
from pathlib import Path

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

def run(path, active, expected):
    config=dict(version=1, concurrency=1, defaultAction="API", reportMode="metrics",
                errorPolicy="FAIL_FAST",chunkSize=650,csvOptions=dict(hasHeaders=True,chunkSize=50000),
                schema=dict(entityName="Orders",primaryKeys=["id"],columns=columns),
                rules=rules if active else [])
    start=time.perf_counter()
    with subprocess.Popen([worker,path,"--typed-v1-prefetch","--profile"],stdin=-1,stdout=-1) as p:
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
                if b[0]!=1 or width!=len(fields) or not 0<n<=650:raise ValueError("Bad frame")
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
    return dict(elapsedMs=round((time.perf_counter()-start)*1000),rows=rows,valid=m['validCount'],delivered=count,
                rejected=expected,chunks=chunks,**report["rustProfile"])

root=Path(tempfile.mkdtemp(prefix="orders-",dir="target"))
print(root,hashlib.sha256(worker.read_bytes()).hexdigest(),flush=True)
with tempfile.TemporaryDirectory(dir=root) as tmp:
    paths=[Path(tmp)/name for name in ("clean.csv","dirty.csv")]
    for i,path in enumerate(paths):generate(path,i)
    cases={"control":(paths[0],False,0),"rules":(paths[0],True,rows//50),
           "invalid":(paths[1],False,rows*6//100),"mixed":(paths[1],True,rows*8//100)}
    with (root/"runs.csv").open("w",newline="") as f:
        writer=None
        for rnd in range(3):
            names=list(cases)
            for name in names[rnd:]+names[:rnd]:
                record=dict(round=rnd+1,case=name,**run(*cases[name]))
                if not writer:
                    writer=csv.DictWriter(f,fieldnames=list(record))
                    writer.writeheader()
                writer.writerow(record)
                f.flush()
                print(rnd+1,name,record["elapsedMs"],record["rejected"],flush=True)

