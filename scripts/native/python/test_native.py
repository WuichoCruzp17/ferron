import gc
import json
from pathlib import Path
import tempfile
import unittest
import weakref

import ferron_pyo3
from ferron import Ferron, WorkerError
from native_batch import execute

ROOT = Path("tests/contract")
CSV = ROOT / "input.csv"
CONFIG = json.loads((ROOT / "config.json").read_text(encoding="utf-8"))
EXPECTED = json.loads((ROOT / "expected.json").read_text(encoding="utf-8"))


class NativeTest(unittest.TestCase):
    def tearDown(self):
        self.assertEqual(ferron_pyo3.active_sessions(), 0)

    def test_shared_cases(self):
        for mode in ("full", "metrics"):
            for case in EXPECTED["cases"]:
                config = dict(CONFIG, reportMode=mode)
                received = []

                def dispatch(chunk):
                    received.append((chunk.action, chunk.records))
                    if case["name"] == "dispatcher":
                        raise RuntimeError("database unavailable")
                    return len(chunk.items)

                if case["name"] == "missing":
                    with self.assertRaisesRegex(WorkerError, "Batch source error"):
                        execute(ROOT / "missing.csv", config, dispatch)
                    self.assertFalse(received)
                    continue
                report = execute(CSV, config, dispatch)
                self.assertEqual(received, [(EXPECTED["action"], EXPECTED["payloads"])])
                self.assertEqual(report.status, case["status"])
                for key, value in case["metrics"].items():
                    self.assertEqual(report.metrics[key], value)
                self.assertEqual(sum(i["status"] == case["itemStatus"] for i in report.items),
                                 case["itemCount"])

    def test_equivalence(self):
        native, portable = [], []
        config = dict(CONFIG, chunkSize=1, defaultAction="API", reportMode="full")
        a = execute(CSV, config, lambda chunk: native.append(chunk) or len(chunk.items))
        b = Ferron.execute_batch(
            source=CSV, schema=config["schema"], default_action="API", chunk_size=1,
            report_mode="full", dispatcher=lambda chunk: portable.append(chunk) or len(chunk.items),
        )
        self.assertEqual(native, portable)
        self.assertEqual((a.metrics, a.items, a.errors, a.chunks), (b.metrics, b.items, b.errors, b.chunks))

    def test_interrupt(self):
        def stop(chunk):
            raise KeyboardInterrupt()
        with self.assertRaises(KeyboardInterrupt):
            execute(CSV, CONFIG, stop)

    def test_repeated_sessions(self):
        references = []
        def dispatch(chunk):
            references.append(weakref.ref(chunk))
            if len(references) % 2 == 0:
                raise RuntimeError("dispatcher error")
            return len(chunk.items)

        for index in range(2000):
            report = execute(CSV, CONFIG, dispatch)
            self.assertEqual(report.metrics["unknownCount" if index % 2 else "insertedCount"], 2)
            self.assertEqual(ferron_pyo3.active_sessions(), 0)
        gc.collect()
        self.assertFalse(any(ref() is not None for ref in references))

    def test_long_session(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "input.csv"
            with path.open("w", encoding="utf-8") as csv:
                csv.write("id,name,note\n")
                for i in range(100000):
                    csv.write(f"{i},Customer,xxxxxxxx\n")
            report = execute(path, dict(CONFIG, chunkSize=1), lambda chunk: len(chunk.items))
            self.assertEqual(report.metrics["chunksSucceeded"], 100000)


if __name__ == "__main__":
    unittest.main()
