"""Compare cold client invocations. Run from the repository root with the wheel installed."""
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
from time import perf_counter


def run_python(options, worker, source):
    from ferron import Ferron

    config = json.loads(Path(options).read_text(encoding="utf-8"))
    report = Ferron.execute_batch(
        worker=worker, source=source, schema=config["schema"], rules=config["rules"],
        chunk_size=config["chunkSize"], default_action=config["defaultAction"],
        report_mode=config["reportMode"], error_policy=config["errorPolicy"],
        dispatcher=lambda chunk: len(chunk.items),
    )
    print(json.dumps({"status": report.status, "metrics": report.metrics}))


def compare(worker, classpath):
    commands = [
        ("Python", [sys.executable, __file__, "--python"]),
        ("Java", ["java", "-Xms128m", "-Xmx512m", "-cp", classpath, "Compare"]),
        ("TypeScript", ["node", "scripts/clients/compare.mjs"]),
    ]
    rows = 100_000
    with TemporaryDirectory() as directory:
        source = Path(directory) / "customers.csv"
        options = Path(directory) / "config.json"
        config = json.loads(Path("tests/contract/config.json").read_text(encoding="utf-8"))
        config["chunkSize"] = 1000
        options.write_text(json.dumps(config), encoding="utf-8")
        with source.open("w", encoding="utf-8", newline="") as data:
            data.write("id,name,note\n")
            for i in range(1, rows + 1):
                data.write(f"{i},Customer,xxxxxxxx\n")

        print("round,client,rows,seconds,rowsPerSecond")
        for trial in range(3):
            for name, command in commands[trial:] + commands[:trial]:
                start = perf_counter()
                raw = subprocess.check_output([*command, options, worker, source])
                elapsed = perf_counter() - start
                report = json.loads(raw)
                if report["status"] != "COMPLETED" or report["metrics"]["insertedCount"] != rows:
                    raise RuntimeError(report)
                print(f"{trial + 1},{name},{rows},{elapsed:.4f},{rows / elapsed:.0f}", flush=True)


if __name__ == "__main__":
    if sys.argv[1:2] == ["--python"]:
        run_python(*sys.argv[2:])
    else:
        compare(*sys.argv[1:])
