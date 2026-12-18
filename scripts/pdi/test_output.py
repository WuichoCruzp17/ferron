"""Run after mvn -f java/database/pom.xml verify with PDI_HOME and JAVA_HOME set."""
import os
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
for module in ("core", "jdbc"):
    candidates = list((root / "java/database" / module / "target").glob(f"ferron-database-{module}-[0-9]*.jar"))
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
    cp = os.pathsep.join(map(str, [*jars, pdi / "lib/*"]))
    for folder in (classes, tests):
        folder.mkdir()
        sources = sorted((src / folder.name / "java").rglob("*.java"))
        subprocess.run([jdk / "javac", "-encoding", "UTF-8", "-source", "8", "-target", "8",
                        "-cp", cp, "-d", folder, *sources], check=True)
        cp = os.pathsep.join((str(folder), cp))
    subprocess.run([jdk / "java", f"-DKETTLE_HOME={work}", f"-DKETTLE_PLUGIN_BASE_FOLDERS={plugins}",
                    "-cp", cp, "ferron.pentaho.output.PdiWriteSessionTest", work], cwd=work,
                   check=True, timeout=90)
    with zipfile.ZipFile(out / "ferron-pdi-bridge.jar", "w", zipfile.ZIP_DEFLATED) as jar:
        for file in classes.rglob("*.class"):
            jar.write(file, file.relative_to(classes))
