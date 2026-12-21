"""Exercise the packaged output plugin in an isolated PDI runtime."""
import argparse
import csv
import re
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import shutil
import tempfile
import zipfile

parser = argparse.ArgumentParser()
parser.add_argument("--batch-matrix", action="store_true", help="compare PDI queue and BATCH sizes in H2")
parser.add_argument("--batch-profile", action="store_true", help="alternate BATCH profiling on and off")
parser.add_argument("--ui", action="store_true", help="exercise the Spoon SWT dialog")
parser.add_argument("--distribution", action="store_true", help="benchmark isolated output and verify rollback")
parser.add_argument("--input-regression", action="store_true", help="also test with the installed input plugin")
parser.add_argument("--package", type=Path, help="alternate output ZIP for comparison")
parser.add_argument("--ordered-input", action="store_true", help="profile ordered fields without lazy storage")
parser.add_argument("--wide-input", action="store_true", help="use twelve ordered fields")
parser.add_argument("--jdbc-batch-limit", type=int, help="limit rows per executeBatch in profile tests")
parser.add_argument("--rowset-size", type=int, help="PDI queue capacity in the isolated BATCH benchmark")
args = parser.parse_args()
if args.batch_matrix and (args.batch_profile or args.distribution or args.ui):
    parser.error("Run --batch-matrix separately from other benchmark modes and --ui")
if args.rowset_size is not None and (not args.batch_profile or not 1 <= args.rowset_size <= 400003):
    parser.error("--rowset-size requires --batch-profile and a capacity from 1 to 400003")
if args.jdbc_batch_limit is not None and (not args.batch_profile or not 1 <= args.jdbc_batch_limit <= 2147483647):
    parser.error("Use --batch-profile and a positive Java integer for --jdbc-batch-limit")
if args.wide_input and not args.ordered_input:
    parser.error("--wide-input requires --ordered-input")
if args.ordered_input and not args.batch_profile:
    parser.error("--ordered-input requires --batch-profile")
root = Path(__file__).resolve().parents[2]
jdk = Path(os.environ["JAVA_HOME"]).resolve() / "bin"
pdi = Path(os.environ["PDI_HOME"]).resolve()
platform = {"win32": "win64", "darwin": "osx64"}.get(sys.platform, "linux/x86_64")
swt = Path(os.environ.get("SWT_JAR", pdi / "libswt" / platform / "swt.jar"))
package = args.package.resolve() if args.package else root / "target/pdi-output/ferron-output.zip"
print(sys.platform, hashlib.sha256(package.read_bytes()).hexdigest(), flush=True)
subprocess.run([jdk / "java", "-version"], check=True)
tests = root / "pentaho/ferron-output/src/test/java/ferron/pentaho/output"
with tempfile.TemporaryDirectory(prefix="ferron-platform-") as folder:
    work = Path(folder)
    plugins = work / "plugins"
    with zipfile.ZipFile(package) as archive:
        archive.extractall(plugins)
    cp = os.pathsep.join(map(str, [work, swt, pdi / "lib/*"]))
    subprocess.run([jdk / "javac", "-encoding", "UTF-8", "-cp", cp, "-d", work,
                    tests / "OutputIntegrationTest.java", tests / "OutputTypeParityTest.java",
                    tests / "OutputDistributionTest.java", tests / "PanFixture.java"], cwd=work, check=True, timeout=180)
    java = [jdk / "java", "-DKETTLE_HOME=" + folder, "-DKETTLE_PLUGIN_BASE_FOLDERS=" + str(plugins),
            "-cp", cp]

    def run(*params):
        subprocess.run([*java, *params], cwd=work, check=True, timeout=180)

    (work / "FerronDemo.ktr").write_bytes((root / "pentaho/example/FerronDemo.ktr").read_bytes())
    sample = 'id,name,balance,active\n1,A,1,true\n2,"Lin, Ana",2,true\n3,C,3,true\n'
    (work / "customers.csv").write_text(sample, encoding="utf8")
    prefix = "ferron.pentaho.output."
    ui = ["-XstartOnFirstThread"] if args.ui and sys.platform == "darwin" else []
    if args.distribution and args.ui:
        parser.error("Run the distribution benchmark separately from --ui")
    run(*ui, "-Dtest.platform=true", "-Dtest.ui=" + str(args.ui).lower(),
        prefix + "OutputIntegrationTest", folder)
    run(prefix + "PanFixture", "prepare")
    run("org.pentaho.di.pan.Pan", "-initialDir", folder + os.sep, "-file=" + str(work / "pan.ktr"), "-level=Basic")
    run(prefix + "PanFixture", "verify")
    if args.batch_matrix:
        subprocess.run([*java, "-Xms256m", "-Xmx512m", "-Dtest.batchMatrix=true",
                        prefix + "OutputDistributionTest"], cwd=work, check=True, timeout=600)
        with (work / "distribution.csv").open() as stream:
            rows = list(csv.DictReader(stream))
        expected = {(q, b, i) for q in (1000, 5000, 10000, 20000)
                    for b in (200, 800, 2000) for i in range(1, 8)}
        hashes = set()
        for row in rows:
            queue, batch, trial = (int(row[k]) for k in ("rowset_size", "batch_size", "trial"))
            expected.remove((queue, batch, trial))
            counts = tuple(int(row[k]) for k in ("input_rows", "verified_rows", "uncommitted_rows", "errors"))
            if trial == 7:
                if counts != (batch + 3, batch, 3, 1):
                    raise RuntimeError("Unexpected rollback counts")
            elif counts == (400003, 400003, 0, 0):
                hashes.add(row["sha256"])
            else:
                raise RuntimeError("Unexpected matrix result")
        if expected or len(hashes) != 1:
            raise RuntimeError("Missing trials or inconsistent destination data")
        shutil.copyfile(work / "distribution.csv", root / "target/pdi-output/batch-matrix.csv")
    if args.batch_profile:
        result = subprocess.run([*java, "-Xms256m", "-Xmx512m", "-Dtest.batchProfile=true",
                                 "-Dtest.rowsetSize=" + str(args.rowset_size or 0),
                                 "-Dtest.jdbcBatchLimit=" + str(args.jdbc_batch_limit or ""),
                                 "-Dtest.wideInput=" + str(args.wide_input).lower(),
                                 "-Dtest.orderedInput=" + str(args.ordered_input).lower(), prefix + "OutputDistributionTest"], cwd=work, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, timeout=180)
        log = result.stdout.decode(errors="replace")
        print(log)
        result.check_returncode()
        profiles = [dict(re.findall(r"([A-Za-z]+)=([0-9]+)", line))
                    for line in log.splitlines() if "Ferron BATCH profile rows=400003 " in line]
        limit = min(800, args.jdbc_batch_limit or 800)
        expected_batches = 500 * ((800 + limit - 1) // limit) + (3 + limit - 1) // limit
        if len(profiles) != 6 or any(p["batches"] != str(expected_batches) or p["commits"] != "501" for p in profiles):
            raise RuntimeError("Unexpected BATCH profile counts")
        with (work / "distribution.csv").open() as stream:
            rows = list(csv.DictReader(stream))
        if len(rows) != 13 or len({r["sha256"] for r in rows[:-1]}) != 1 or rows[-1]["verified_rows"] != "800":
            raise RuntimeError("Profile verification failed")
        if args.rowset_size:
            for profile in profiles:
                samples = int(profile["queueSamples"])
                peak = int(profile["peakDepth"])
                if not (samples == (400003 + 256) // 257 and int(profile["emptySamples"]) <= samples
                        and peak <= args.rowset_size and int(profile["depthSum"]) <= samples * peak
                        and int(profile["slowReadNs"]) <= int(profile["getRowNs"])):
                    raise RuntimeError("Invalid input queue metrics")
            for row in rows:
                row["rowset_size"] = args.rowset_size
        dest = root / "target/pdi-output/batch-profile.csv"
        with dest.open("w", newline="") as stream:
            writer = csv.DictWriter(stream, fieldnames=[*rows[0], "profiling", *profiles[0]], lineterminator="\n")
            writer.writeheader()
            for row in rows:
                enabled = int(row["trial"]) % 4 in (0, 1)
                if enabled and row["errors"] == "0":
                    row.update(profiles.pop(0))
                writer.writerow(dict(row, profiling=int(enabled)))
    if args.distribution:
        run("-Xms256m", "-Xmx512m", prefix + "OutputDistributionTest")
        shutil.copyfile(work / "distribution.csv", root / "target/pdi-output/distribution.csv")
    if args.input_regression:
        shutil.copytree(pdi / "plugins/ferron-input", plugins / "ferron-input")
        (work / "customers.csv").write_text(sample, encoding="utf8")
        run(prefix + "OutputIntegrationTest", folder)
