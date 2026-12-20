"""Exercise the packaged output plugin in an isolated PDI runtime."""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

parser = argparse.ArgumentParser()
parser.add_argument("--ui", action="store_true", help="exercise the Spoon SWT dialog")
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
jdk = Path(os.environ["JAVA_HOME"]).resolve() / "bin"
pdi = Path(os.environ["PDI_HOME"]).resolve()
platform = {"win32": "win64", "darwin": "osx64"}.get(sys.platform, "linux/x86_64")
swt = Path(os.environ.get("SWT_JAR", pdi / "libswt" / platform / "swt.jar"))
package = root / "target/pdi-output/ferron-output.zip"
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
                    tests / "PanFixture.java"], cwd=work, check=True, timeout=180)
    java = [jdk / "java", "-DKETTLE_HOME=" + folder, "-DKETTLE_PLUGIN_BASE_FOLDERS=" + str(plugins),
            "-cp", cp]

    def run(*params):
        subprocess.run([*java, *params], cwd=work, check=True, timeout=180)

    (work / "FerronDemo.ktr").write_bytes((root / "pentaho/example/FerronDemo.ktr").read_bytes())
    (work / "customers.csv").write_text('id,name,balance,active\n1,A,1,true\n2,"Lin, Ana",2,true\n3,C,3,true\n', encoding="utf8")
    prefix = "ferron.pentaho.output."
    ui = ["-XstartOnFirstThread"] if args.ui and sys.platform == "darwin" else []
    run(*ui, "-Dtest.platform=true", "-Dtest.ui=" + str(args.ui).lower(),
        prefix + "OutputIntegrationTest", folder)
    run(prefix + "PanFixture", "prepare")
    run("org.pentaho.di.pan.Pan", "-initialDir", folder + os.sep, "-file=" + str(work / "pan.ktr"), "-level=Basic")
    run(prefix + "PanFixture", "verify")
