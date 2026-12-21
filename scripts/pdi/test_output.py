"""Run after mvn -f java/database/pom.xml verify with PDI_HOME and JAVA_HOME set."""
import os
import sys
import shutil
from pathlib import Path
import subprocess
import tempfile
import zipfile

root = Path(__file__).resolve().parents[2]
pdi = Path(os.environ["PDI_HOME"]).resolve()
jdk = Path(os.environ["JAVA_HOME"]) / "bin"
src = root / "pentaho/ferron-output/src"
out = root / "target/pdi-output"
out.mkdir(parents=True, exist_ok=True)
jars = []
for module in ("core", "jdbc", "adapters/postgresql", "adapters/local-infile", "adapters/mysql", "adapters/mariadb", "adapters/sqlserver", "adapters/oracle"):
    candidates = list((root / "java/database" / module / "target").glob(f"ferron-database-{Path(module).name}-[0-9]*.jar"))
    if len(candidates) != 1:
        raise SystemExit("Build the database modules first and keep one release per module")
    jars.extend(candidates)
if not list((pdi / "lib").glob("kettle-engine-*.jar")):
    raise SystemExit("Set PDI_HOME to the PDI installation")

with tempfile.TemporaryDirectory(dir=out) as tmp:
    work = Path(tmp)
    classes = work / "main"
    tests = work / "test"
    plugins = work / "plugins"
    plugins.mkdir()
    platform = {"win32": "win64", "darwin": "osx64"}.get(sys.platform, "linux/x86_64")
    swt = Path(os.environ.get("SWT_JAR", pdi / "libswt" / platform / "swt.jar"))
    cp = os.pathsep.join(map(str, [swt, *jars, pdi / "lib/*"]))
    for folder in (classes, tests):
        folder.mkdir()
        sources = sorted((src / folder.name / "java").rglob("*.java"))
        subprocess.run([jdk / "javac", "-encoding", "UTF-8", "-source", "8", "-target", "8",
                        "-cp", cp, "-d", folder, *sources], check=True)
        cp = os.pathsep.join((str(folder), cp))
    subprocess.run([jdk / "java", f"-DKETTLE_HOME={work}", f"-DKETTLE_PLUGIN_BASE_FOLDERS={plugins}",
                    "-cp", cp, "ferron.pentaho.output.PdiWriteSessionTest", work], cwd=work,
                   check=True, timeout=90)
    subprocess.run([jdk / "java", "-cp", cp, "ferron.pentaho.output.OutputRateTest"],
                   cwd=work, check=True, timeout=30)
    subprocess.run([jdk / "java", "-cp", cp, "ferron.pentaho.output.TableMetadataCacheTest"],
                   cwd=work, check=True, timeout=30)
    subprocess.run([jdk / "java", "-cp", cp, "ferron.pentaho.output.InputQueueProfileTest"],
                   cwd=work, check=True, timeout=30)
    subprocess.run([jdk / "java", "-cp", cp, "ferron.pentaho.output.JdbcRowsTest"],
                   cwd=work, check=True, timeout=30)
    subprocess.run([jdk / "java", "-cp", cp, "ferron.pentaho.output.LengthValidatorTest"],
                   cwd=work, check=True, timeout=30)
    package = plugins / "ferron-output"
    (package / "lib").mkdir(parents=True)
    for dependency in jars:
        shutil.copy2(dependency, package / "lib")
    with zipfile.ZipFile(package / "ferron-output.jar", "w", zipfile.ZIP_DEFLATED) as jar:
        for file in classes.rglob("*.class"):
            jar.write(file, file.relative_to(classes))
        jar.write(src / "main/resources/output.svg", "output.svg")
    if "--integration" in sys.argv:
        shutil.copytree(pdi / "plugins/ferron-input", plugins / "ferron-input")
        shutil.copy2(root / "pentaho/example/FerronDemo.ktr", work)
        (work / "customers.csv").write_text('id,name,balance,active\n1,A,1,true\n2,"Lin, Ana",2,true\n3,C,3,true\n', encoding="utf8")
        runtime = os.pathsep.join(map(str, [tests, swt, pdi / "lib/*"]))
        subprocess.run([jdk / "java", "-Dtest.ui=" + str("--ui" in sys.argv), f"-DKETTLE_HOME={work}", f"-DKETTLE_PLUGIN_BASE_FOLDERS={plugins}",
                        "-cp", runtime, "ferron.pentaho.output.OutputIntegrationTest", work],
                       cwd=work, check=True, timeout=90)
    shutil.make_archive(str(out / "ferron-output"), "zip", plugins, "ferron-output")
