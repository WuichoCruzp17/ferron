"""Run only on an authorized localhost SQL Server with Windows integrated authentication."""
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

root = Path(__file__).resolve().parents[2]
target = root/"target"
pdi = Path(os.environ["PDI_HOME"])
jdk = Path(os.environ["JAVA_HOME"])/"bin"
driver = target/"mssql-jdbc-12.10.2.jre8.jar"
auth = target/"mssql-jdbc_auth-12.10.2.x64.dll"
if not driver.is_file() or not auth.is_file():
    raise SystemExit("Expected Microsoft JDBC 12.10.2 for Java 8 and its x64 authentication DLL in target")
with tempfile.TemporaryDirectory(dir=target) as tmp:
    work = Path(tmp)
    plugins = work/"plugins"
    with zipfile.ZipFile(target/"pdi-output/ferron-output.zip") as package:
        package.extractall(plugins)
    plugin = plugins/"ferron-output"
    cp = os.pathsep.join(map(str,[work,driver,plugin/"*",plugin/"lib/*",pdi/"lib/*",pdi/"libswt/win64/*"]))
    source = root/"pentaho/ferron-output/src/test/java/ferron/pentaho/output/SqlServerSessionTest.java"
    subprocess.run([jdk/"javac","-encoding","UTF-8","-cp",cp,"-d",work,source],check=True)
    result = subprocess.run([jdk/"java","-Dfile.encoding=UTF-8","-Djava.library.path="+str(target),"-DKETTLE_HOME="+tmp,
        "-DKETTLE_PLUGIN_BASE_FOLDERS="+str(plugins),"-cp",cp,"ferron.pentaho.output.SqlServerSessionTest"],
        cwd=work,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=120)
    log = result.stdout.decode(errors="replace")
    print(log.encode("ascii","backslashreplace").decode())
    result.check_returncode()
    rows = [line[7:] for line in log.splitlines() if line.startswith("RESULT ")]
    if len(rows)!=6:
        raise AssertionError("Missing timings")
    (target/"sqlserver-times.csv").write_text("round,mode,rows,elapsed_us\n"+"\n".join(rows)+"\n")
