"""Phase 22.11. Run after test_output.py. Uses only embedded or disposable loopback servers."""
import argparse
import csv
import re
from contextlib import contextmanager
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
import time
import zipfile

ROOT = Path(__file__).resolve().parents[2]
TARGET = ROOT / "target"
PDI = Path(os.environ["PDI_HOME"])
JDK = Path(os.environ["JAVA_HOME"]) / "bin"


@contextmanager
def server(engine, folder, env):
    if engine not in ("postgres", "mysql", "mariadb"):
        yield
        return
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = str(listener.getsockname()[1])
    marker = env["MATRIX_MARKER"]
    password = secrets.token_hex(24)
    env.update(MATRIX_PORT=port, MATRIX_PASSWORD=password)
    data = folder / "data"
    key = folder / "init.txt"
    if engine == "postgres":
        pg = Path(os.getenv("PG_BIN", "C:/Program Files/PostgreSQL/17/bin"))
        key.write_text(password)
        try:
            subprocess.run([pg/"initdb", "-D", data, "-U", marker, "-A", "scram-sha-256",
                            "--pwfile="+str(key), "--locale=C", "-E", "UTF8"], check=True, stdout=subprocess.DEVNULL)
        finally:
            key.unlink()
        ctl = [pg/"pg_ctl", "-D", data]
        subprocess.run([*ctl, "-l", folder/"pg.log", "-o", f"-h 127.0.0.1 -p {port} -c cluster_name={marker}",
                        "-w", "start"], check=True)
        try:
            yield
        finally:
            subprocess.run([*ctl, "-m", "fast", "-w", "stop"], check=True)
    else:
        mysql = Path(os.getenv("MYSQL_BIN", "C:/Program Files/MySQL/MySQL Server 8.2/bin"))
        maria = engine == "mariadb"
        if maria:
            mysql = TARGET/"mariadb-11.4.5-winx64/bin"
        args = [mysql/"mysqld", "--no-defaults", "--datadir="+str(data)]
        if maria:
            subprocess.run([mysql/"mariadb-install-db", "--datadir="+str(data), "--password="+secrets.token_hex(25)],
                           check=True, cwd=folder, stdout=subprocess.DEVNULL)
        else:
            subprocess.run([*args, "--initialize-insecure"], check=True, cwd=folder)
            args.extend(["--no-monitor", "--mysqlx=OFF"])
        if "MATRIX_LOCAL" in env:
            args.append("--local-infile=" + ("0" if env["MATRIX_LOCAL"] == "server-off" else "1"))
        root_sql = "" if maria else f"ALTER USER 'root'@'localhost' IDENTIFIED BY '{password}';\n"
        key.write_text(root_sql +
                       f"CREATE DATABASE {marker};\nCREATE USER '{marker}'@'127.0.0.1' IDENTIFIED BY '{password}';\n"
                       f"GRANT ALL ON {marker}.* TO '{marker}'@'127.0.0.1';\n"
                       f"GRANT SHUTDOWN ON *.* TO '{marker}'@'127.0.0.1';\n")
        process = subprocess.Popen([*args, "--bind-address=127.0.0.1", "--port="+port,
                                    "--init-file="+str(key), "--skip-name-resolve"], cwd=folder)
        try:
            for _ in range(150):
                if process.poll() is not None:
                    raise RuntimeError("MySQL startup failed")
                try:
                    with socket.create_connection(("127.0.0.1", int(port)), timeout=1):
                        break
                except OSError:
                    time.sleep(.2)
            else:
                raise TimeoutError("MySQL startup")
            yield
        finally:
            if process.poll() is None:
                try:
                    subprocess.run([mysql/"mysqladmin", "--no-defaults", "-h127.0.0.1", "-P"+port, "-u"+marker,
                                    "shutdown"], env=dict(os.environ, MYSQL_PWD=password), timeout=15)
                    process.wait(timeout=10)
                finally:
                    if process.poll() is None:
                        process.kill()
                        process.wait()


def run(engines, local=False):
    with tempfile.TemporaryDirectory(dir=TARGET) as tmp:
        root = Path(tmp)
        plugins = root/"plugins"
        with zipfile.ZipFile(TARGET/"pdi-output/ferron-output.zip") as z:
            z.extractall(plugins)
        plugin = plugins/"ferron-output"
        cp = os.pathsep.join(map(str, [root, plugin/"*", plugin/"lib/*", PDI/"lib/*", PDI/"libswt/win64/*",
                                       TARGET/"mariadb-java-client-3.3.3.jar", TARGET/"mysql-connector-j-8.4.0.jar"]))
        src = ROOT/"pentaho/ferron-output/src/test/java/ferron/pentaho/output/OutputMatrixTest.java"
        subprocess.run([JDK/"javac", "-encoding", "UTF-8", "-cp", cp, "-d", root, src, src.with_name("LocalInfileTest.java")], check=True)
        failed = []
        report = []
        timings = []
        cases = ("enabled", "server-off", "driver-off") if local else ("",)
        for engine, policy in ((e, policy) for policy in cases for e in dict.fromkeys(engines)):
            case = engine+"-"+policy if policy else engine
            folder = root/case
            folder.mkdir()
            env = dict(os.environ, MATRIX_MARKER="m"+secrets.token_hex(8))
            env.pop("MATRIX_LOCAL", None)
            if policy:
                env["MATRIX_LOCAL"] = policy
            with server(engine, folder, env):
                runtime = cp
                if engine == "sqlite-modern":
                    jar = TARGET/"sqlite-jdbc-3.42.0.0.jar"
                    if not jar.is_file():
                        raise FileNotFoundError(jar)
                    runtime = str(jar) + os.pathsep + cp
                result = subprocess.run([JDK/"java", "-DKETTLE_HOME="+str(folder),
                    "-DKETTLE_PLUGIN_BASE_FOLDERS="+str(plugins), "-cp", runtime,
                    "ferron.pentaho.output.OutputMatrixTest", engine], env=env, cwd=folder,
                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=90)
                log = result.stdout.decode(errors="replace").replace(env.get("MATRIX_PASSWORD","<unused>"), "***")
                (TARGET/f"matrix-{case}.log").write_text(log, encoding="utf8")
                print(case, *[s for s in log.splitlines() if s.startswith(("VERSION ", "DISCOVERY ", "WARNING ", "LOCAL_RESULT ",
                      "TableOutput ", "FerronOutput ")) or "requested=" in s], sep="\n", flush=True)
                version = re.search(r"^VERSION (.+?) / (.+)$", log, re.M)
                mode = re.search(r"requested=AUTO selected=(\w+)", log)
                def status(token):
                    return "pass" if token+" passed" in log else "unverified"
                legacy = (engine == "sqlite" and "org.sqlite.Unused.setBigDecimal" in log
                          and "TableOutput decimal failed" in log and "FerronOutput rollback passed" in log
                          and "Review SQLite decimal results" in log)
                report.append([case, version[1].strip() if version else "", version[2].strip() if version else "",
                               status("DISCOVERY"), "unsupported" if legacy else status("TableOutput INSERT"),
                               "not run" if legacy else status("TableOutput rollback"),
                               status("FerronOutput INSERT"), status("FerronOutput rollback"),
                               mode[1] if mode else "unknown"])
                if policy == "enabled":
                    runs = re.findall(r"LOCAL_RESULT (\d+) (BATCH|BULK) (\d+) (\d+)",log)
                    if len(runs)!=6 or "WARNING rollback passed" not in log:
                        failed.append(case+" timing or warnings")
                    timings.extend((engine,*row) for row in runs)
                if local and (not mode or mode[1] != ("BULK" if policy == "enabled" else "BATCH")):
                    failed.append(case+" strategy")
                if legacy:
                    print("Known limitation: SQLite 3.7.2 native Table Output setBigDecimal unavailable")
                elif result.returncode or not mode or "unverified" in report[-1]:
                    failed.append(engine)
                    print(log[-850:])
        with (TARGET/"output-matrix.csv").open("w", newline="", encoding="utf8") as handle:
            writer = csv.writer(handle, lineterminator="\n")
            writer.writerow(["case","server","driver","discovery","native_insert","native_rollback",
                             "ferron_insert","ferron_rollback","auto"])
            writer.writerows(report)
        if local:
            with (TARGET/"local-times.csv").open("w", newline="", encoding="utf8") as handle:
                writer = csv.writer(handle, lineterminator="\n")
                writer.writerow(["engine","round","mode","rows","elapsed_us"])
                writer.writerows(timings)
        if failed:
            raise SystemExit("Failed: "+", ".join(failed))


if __name__ == "__main__":
    args = argparse.ArgumentParser()
    args.add_argument("engines", nargs="+", choices=("mariadb","sqlite-modern","sqlite-text","h2","hsqldb","derby","sqlite","postgres","mysql"))
    args.add_argument("--local", action="store_true")
    opts = args.parse_args()
    if opts.local and set(opts.engines) - {"mysql", "mariadb"}:
        args.error("--local requires mysql or mariadb")
    run(opts.engines, opts.local)
