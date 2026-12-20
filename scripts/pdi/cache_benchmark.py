"""Run the packaged Ferron Output session benchmark against temporary in-memory H2."""
import csv
import hashlib
import os
from pathlib import Path
import shutil
from statistics import median
import subprocess
import tempfile
import zipfile

root = Path(__file__).resolve().parents[2]
jdk = Path(os.environ["JAVA_HOME"]).resolve() / "bin"
pdi = Path(os.environ["PDI_HOME"]).resolve()
out = root / "target/pdi-output"
package = out / "ferron-output.zip"
source = root / "pentaho/ferron-output/src/test/java/ferron/pentaho/output/CacheBenchmark.java"
print("SHA256", hashlib.sha256(package.read_bytes()).hexdigest(), flush=True)
with tempfile.TemporaryDirectory(prefix="ferron-cache-") as folder:
    work = Path(folder)
    with zipfile.ZipFile(package) as archive:
        archive.extractall(work)
    plugin = work / "ferron-output"
    empty = work / "plugins"
    empty.mkdir()
    cp = os.pathsep.join(map(str, [work, plugin / "ferron-output.jar", plugin / "lib/*", pdi / "lib/*"]))
    subprocess.run([jdk / "javac", "-encoding", "UTF-8", "-cp", cp, "-d", work, source],
                   cwd=work, check=True, timeout=90)
    subprocess.run([jdk / "java", "-Xms256m", "-Xmx512m", "-DKETTLE_HOME=" + folder,
                    "-DKETTLE_PLUGIN_BASE_FOLDERS=" + str(empty), "-cp", cp,
                    "ferron.pentaho.output.CacheBenchmark"], cwd=work, check=True, timeout=300)
    data = list(csv.DictReader((work / "cache.csv").read_text().splitlines()))
    print("mode rows policy queries setup_ms write_ms close_ms total_ms")
    for mode in ("JDBC", "BATCH"):
        for size in ("10", "100003"):
            for policy in ("OFF", "CACHE", "VALIDATE"):
                group = [r for r in data if (r["mode"], r["rows"], r["policy"]) == (mode, size, policy)]
                if len(group) != (30 if size == "10" else 9):
                    raise RuntimeError("Missing measurements")
                print(mode, size, policy, group[0]["queries"],
                      *(round(median(int(r[key + "_ns"]) for r in group) / 1e6, 4)
                        for key in ("setup", "write", "close", "total")))
    shutil.copyfile(work / "cache.csv", out / "cache.csv")
