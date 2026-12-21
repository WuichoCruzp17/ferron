"""Use disposable databases. --sqlserver also tests a local session-only table in tempdb."""
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import zipfile
from output_matrix import ROOT, TARGET, PDI, JDK, server

with tempfile.TemporaryDirectory(dir=TARGET) as tmp:
    work = Path(tmp)
    with zipfile.ZipFile(TARGET / "pdi-output/ferron-output.zip") as package:
        package.extractall(work)
    cp = os.pathsep.join(map(str, [work, work/"ferron-output/*", work/"ferron-output/lib/*",
                                    TARGET/"mysql-connector-j-8.4.0.jar", TARGET/"mariadb-java-client-3.3.3.jar",
                                    TARGET/"mssql-jdbc-12.10.2.jre8.jar", PDI/"lib/*"]))
    source = ROOT/"pentaho/ferron-output/src/test/java/ferron/pentaho/output/UnicodeLengthTest.java"
    subprocess.run([JDK/"javac", "-encoding", "UTF-8", "-cp", cp, "-d", work, source], check=True)
    engines = ["h2", "hsqldb", "derby", "postgres", "mysql", "mariadb"]
    if "--sqlserver" in sys.argv:
        engines.append("sqlserver")
    failed = []
    for engine in engines:
        folder = work/engine
        folder.mkdir()
        env = dict(os.environ, MATRIX_MARKER="m"+secrets.token_hex(8))
        with server(engine, folder, env):
            result = subprocess.run([JDK/"java", "-Djava.library.path="+str(TARGET), "-cp", cp,
                                     "ferron.pentaho.output.UnicodeLengthTest", engine],
                                    cwd=folder, env=env, timeout=60)
            if result.returncode:
                failed.append(engine)
    if failed:
        raise SystemExit("Failed: "+", ".join(failed))
