"""Run the customer input sweep from the repository root on Windows."""
import csv
import json
import os
from pathlib import Path
import re
import shutil
import sys
import subprocess
import tempfile
import xml.etree.ElementTree as ET

pdi = Path(os.environ.get("PDI_HOME", r"C:\data-integration"))
jdk = Path(os.environ["JAVA_HOME"]) / "bin"
source = Path("docs/customers.csv").resolve(strict=True)
config = json.loads(ET.parse("docs/benchmark/01-Ferron.ktr").findtext("step[type='FerronInput']/config_json"))
config["csvOptions"]["chunkSize"] = 50000
work = Path(tempfile.mkdtemp(prefix="input-sweep-", dir="target")).resolve()
print(work, flush=True)
plugins = work / "plugins"
shutil.copytree(pdi / "plugins/ferron-input", plugins / "ferron-input")
cp = os.pathsep.join(map(str, (work, pdi / "lib/*", pdi / "libswt/win64/*")))
subprocess.run([jdk / "javac.exe", "-encoding", "UTF-8", "-cp", cp, "-d", work,
                "scripts/pdi/TransportBench.java"], check=True)
orders = [[0, 650, 700, 900, 1000], [650, 700, 900, 1000, 0],
          [1000, 900, 0, 700, 650], [0, 650, 1000, 900, 700]]
if "--phase20" in sys.argv:
    orders = [[0, 650], [650, 0], [0, 650], [650, 0]]
digest = None
with (work / "results.csv").open("w", newline="") as file:
    writer = csv.writer(file)
    writer.writerow(["round", "position", "reader", "chunk_size", "rows", "elapsed_ms", "rows_s"])
    for rnd, order in enumerate(orders):
        task = "time" if rnd else "verify"
        for pos, size in enumerate(order, 1):
            mode = "ftb1" if size else "csv"
            config["chunkSize"] = size or 650
            path = work / "config.json"
            path.write_text(json.dumps(config), encoding="utf8")
            log = work / f"{rnd}-{size}.log"
            with log.open("wb") as out:
                result = subprocess.run([jdk / "java.exe", "-Xmx2048m", f"-Dbench.transport={mode}",
                    "-DFERRON_PREFETCH=true", "-DFERRON_PROFILE=false", f"-DKETTLE_HOME={work}",
                    f"-DKETTLE_PLUGIN_BASE_FOLDERS={plugins}", "-cp", cp, "TransportBench",
                    work, source, path, "2000000", task], stdout=out, stderr=subprocess.STDOUT, timeout=240)
            text = log.read_text(errors="replace")
            match = re.search(rf"RESULT {mode} {task} (\S+)", text)
            if result.returncode or not match or (size and "transport=FTB1 prefetch=true" not in text):
                raise RuntimeError(str(log) + " " + text[-700:])
            value = match[1]
            print(rnd, size, value, flush=True)
            if not rnd:
                if digest and digest != value:
                    raise RuntimeError("Output mismatch")
                digest = value
            else:
                writer.writerow([rnd, pos, mode, size or "", 2000000, value, round(2e9 / int(value))])
                file.flush()

