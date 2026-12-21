"""Check the packaged adapter offline. --live uses a dedicated local test schema."""
import argparse
import getpass
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

parser = argparse.ArgumentParser()
parser.add_argument("driver", type=Path)
parser.add_argument("--live", action="store_true")
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
env = os.environ.copy()
if args.live and not env.get("FERRON_ORACLE_PASSWORD"):
    env["FERRON_ORACLE_PASSWORD"] = getpass.getpass("Oracle test password: ")
jdk = Path(env["JAVA_HOME"]) / "bin"
source = root / "pentaho/ferron-output/src/test/java/ferron/pentaho/output/OracleSessionTest.java"
with tempfile.TemporaryDirectory() as tmp:
    with zipfile.ZipFile(root / "target/pdi-output/ferron-output.zip") as package:
        package.extractall(tmp)
    jars = list(Path(tmp).rglob("*.jar"))
    if any(j.name.lower().startswith("ojdbc") for j in jars):
        raise RuntimeError("Unexpected bundled driver")
    cp = os.pathsep.join(map(str, [tmp, args.driver.resolve(), *jars, Path(env["PDI_HOME"]) / "lib/*"]))
    subprocess.run([jdk / "javac", "-cp", cp, "-d", tmp, source], check=True)
    subprocess.run([jdk / "java", "-cp", cp, "ferron.pentaho.output.OracleSessionTest",
                    *(["--live"] if args.live else [])], check=True, env=env)
