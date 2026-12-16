import io
import json
from pathlib import Path
import tempfile
import unittest

from ferron import Column, Ferron, Format, ProtocolError, Schema, WorkerError
from ferron.client import _chunk, _receive, _report

ROOT = Path(__file__).resolve().parents[2]
FIXTURES = ROOT / "tests" / "contract"
CONFIG = json.loads((FIXTURES / "config.json").read_text(encoding="utf-8"))
EXPECTED = json.loads((FIXTURES / "expected.json").read_text(encoding="utf-8"))


class ContractTest(unittest.TestCase):
    def test_shared_cases(self):
        for fmt in Format:
            for mode in ("metrics", "full"):
                for case in EXPECTED["cases"]:
                    with self.subTest(format=fmt, mode=mode, case=case["name"]):
                        self.verify_case(fmt, mode, case)

    def verify_case(self, fmt, mode, case):
        deliveries = []

        def dispatch(chunk):
            deliveries.append((chunk.action, chunk.records))
            if case["name"] == "dispatcher":
                raise RuntimeError("database unavailable")
            return len(chunk.items)

        missing = case.get("error") == "source"
        kwargs = dict(
            source=FIXTURES / ("missing.csv" if missing else "input.csv"),
            schema=CONFIG["schema"], chunk_size=CONFIG["chunkSize"],
            rules=CONFIG["rules"], default_action=CONFIG["defaultAction"],
            error_policy=CONFIG["errorPolicy"], dispatcher=dispatch, format=fmt,
            report_mode=mode,
        )
        if missing:
            with self.assertRaisesRegex(WorkerError, "Batch source error"):
                Ferron.execute_batch(**kwargs)
            self.assertEqual(deliveries, [])
            return
        report = Ferron.execute_batch(**kwargs)
        self.assertEqual(deliveries, [(EXPECTED["action"], EXPECTED["payloads"])])
        self.assertEqual(report.status, case["status"])
        for key, value in case["metrics"].items():
            self.assertEqual(report.metrics[key], value)
        self.assertEqual(sum(i["status"] == case["itemStatus"] for i in report.items),
                         case["itemCount"])

    def test_equivalent_formats_and_api(self):
        schema = Schema("Customer", [
            Column("name", "string"), Column("note", "string", nullable=True),
            Column("extra", "json", nullable=True), Column("id", "integer", primary_key=True),
        ])
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / "customers test.csv"
            source.write_text('id;name;extra\n1;A;null\n2;B;"[1,2]"\n', encoding="utf-8")
            outputs = []
            for fmt in Format:
                chunks = []
                report = Ferron.execute_batch(
                    source=source, schema=schema, default_action="INSERT", chunk_size=1,
                    rules=[{"id": "match", "action": "API", "condition": {
                        "operator": "equals", "field": "name", "value": "A"}}],
                    csv_options={"delimiter": ";"}, report_mode="full", format=fmt,
                    dispatcher=lambda chunk: chunks.append(chunk) or len(chunk.items),
                )
                self.assertEqual(report.status, "COMPLETED")
                self.assertEqual(report.metrics["apiDispatchedCount"], 1)
                self.assertEqual(chunks[0].items[0]["ruleId"], "match")
                self.assertEqual(chunks[0].records, [{"name": "A", "extra": None, "id": 1}])
                self.assertEqual(chunks[1].records[0]["extra"], [1, 2])
                outputs.append((chunks, report.metrics, report.items, report.errors, report.chunks))
            self.assertEqual(*outputs)

    def test_bad_count_and_continue(self):
        report = Ferron.execute_batch(
            source=FIXTURES / "input.csv", schema=CONFIG["schema"], default_action="INSERT",
            chunk_size=1, dispatcher=lambda c: False if c.sequence == 1 else 1,
            error_policy="CONTINUE_ON_ERROR",
        )
        self.assertEqual(report.errors[0]["code"], "PYTHON_DISPATCH_ERROR")
        self.assertEqual(report.metrics["insertedCount"], 1)

    def test_interruption(self):
        def stop(chunk):
            raise KeyboardInterrupt()

        with self.assertRaises(KeyboardInterrupt):
            Ferron.execute_batch(source=FIXTURES / "input.csv", schema=CONFIG["schema"],
                                 default_action="INSERT", dispatcher=stop)

    def test_missing_worker(self):
        with self.assertRaises(WorkerError):
            Ferron.execute_batch(
                worker=FIXTURES / "no-worker", source=FIXTURES / "input.csv",
                schema=CONFIG["schema"], default_action="INSERT", dispatcher=lambda _: 1,
            )

    def test_invalid_frames(self):
        with self.assertRaises(ProtocolError):
            _report({"status": "COMPLETED"})
        for frame in (b"", b"{}\n", b"{", b"invalid\n", b"null\n"):
            with self.assertRaises(ProtocolError):
                _receive(io.BytesIO(frame))
        work = {"action": "INSERT", "chunkId": "a", "sequence": 1,
                "rows": [[1, 2, {}, None, None, [1], [0]]]}
        with self.assertRaises(ProtocolError):
            _chunk(work, ["id"])

    def test_documented_example(self):
        readme = (ROOT / "python/README.md").read_text(encoding="utf-8")
        csv = readme.split("```csv\n")[1].split("```")[0]
        code = readme.split("```python\n")[1].split("```")[0]
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / "customers.csv"
            source.write_text(csv, encoding="utf-8")
            scope = {}
            exec(code.replace('"customers.csv"', repr(str(source))), scope)
            self.assertEqual(scope["report"].metrics["insertedCount"], 2)
