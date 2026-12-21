"""Build isolated, traced policy variants for the PostgreSQL 23.22 comparison."""
import csv
from pathlib import Path
import subprocess
import sys
import zipfile


def prepare(folder, source, jdk):
    with source.open(encoding="utf-8-sig", newline="") as src, (folder / "sample.csv").open(
            "w", encoding="utf8", newline="") as dst:
        reader = csv.reader(src)
        writer = csv.writer(dst, lineterminator="\n")
        writer.writerow(next(reader))
        for index in range(1, 250001):
            row = next(reader)
            if len(row) != 12 or int(row[0]) != index:
                raise ValueError(f"Unexpected CSV record {index}")
            writer.writerow(row)

    lib = folder / "plugins/ferron-output/lib"
    jar, = lib.glob("ferron-database-jdbc-*.jar")
    for version, commit in (("23.20", "6dc4dc2"), ("23.21", "988e056")):
        build = folder / version
        build.mkdir()
        names = ["AdaptiveBatchSize"] + (["BatchLatency"] if version == "23.21" else [])
        for name in names:
            path = "java/database/jdbc/src/main/java/ferron/database/jdbc/" + name + ".java"
            code = subprocess.check_output(["git", "show", commit + ":" + path]).decode()
            if name == "AdaptiveBatchSize":
                signature = "void record(long elapsedNs) {"
                if code.count(signature) != 1:
                    raise ValueError("Missing feedback hook")
                code = code.replace(signature, signature + """
        int before = current;
        feedback(elapsedNs);
        System.out.println("POLICY VERSION " + before + " " + current + " " + elapsedNs
                + " " + System.currentTimeMillis());
    }

    private void feedback(long elapsedNs) {""".replace("VERSION", version))
            (build / (name + ".java")).write_text(code, encoding="utf8")
        subprocess.run([jdk / "bin/javac.exe", "-encoding", "UTF-8", "-cp", jar,
                        "-d", build, *build.glob("*.java")], check=True)
        with zipfile.ZipFile(jar) as base, zipfile.ZipFile(folder / (version + ".jar"), "w") as out:
            for item in base.infolist():
                if item.filename.rsplit("/", 1)[-1] not in ("AdaptiveBatchSize.class", "BatchLatency.class"):
                    out.writestr(item, base.read(item))
            for path in build.rglob("*.class"):
                out.write(path, path.relative_to(build).as_posix())


if __name__ == "__main__":
    prepare(*map(Path, sys.argv[1:]))
