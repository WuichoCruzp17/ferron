"""Run in the same interpreter for both transports."""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from time import perf_counter

from ferron import Ferron
from native_batch import execute


def count(chunk):
    return len(chunk.items)


def worker(path, config, dispatcher):
    return Ferron.execute_batch(
        source=path, schema=config["schema"], default_action=config["defaultAction"],
        rules=config["rules"], chunk_size=config["chunkSize"], error_policy=config["errorPolicy"],
        report_mode=config["reportMode"], dispatcher=dispatcher,
    )


def main():
    config = json.loads(Path("tests/contract/config.json").read_text(encoding="utf-8"))
    config["chunkSize"] = 1000
    clients = [("worker", worker), ("PyO3", execute)]
    print("language,rows,round,transport,seconds")
    with TemporaryDirectory() as directory:
        path = Path(directory) / "input.csv"
        for rows in (1000, 1000000):
            with path.open("w", encoding="utf-8", newline="") as data:
                data.write("id,name,note\n")
                for i in range(1, rows + 1):
                    data.write(f"{i},Customer,xxxxxxxx\n")
            for trial in range(4):
                for name, client in (clients if trial % 2 == 0 else reversed(clients)):
                    start = perf_counter()
                    report = client(path, config, count)
                    elapsed = perf_counter() - start
                    if report.status != "COMPLETED" or report.metrics["insertedCount"] != rows:
                        raise AssertionError(report)
                    if trial:
                        print(f"Python,{rows},{trial},{name},{elapsed:.6f}", flush=True)


if __name__ == "__main__":
    main()
