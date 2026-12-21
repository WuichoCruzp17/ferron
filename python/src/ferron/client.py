import json
import os
import subprocess
from typing import Any, BinaryIO, Callable, Sequence

from .models import Chunk, Format, Report, Schema


class FerronError(Exception):
    """Base class for worker and protocol failures."""


class WorkerError(FerronError):
    """The worker failed to start or returned an error."""


class ProtocolError(FerronError):
    """The session ended unexpectedly or sent invalid data."""


def _receive(stream: BinaryIO) -> dict[str, Any]:
    line = stream.readline()
    if not line.endswith(b"\n"):
        raise ProtocolError("Incomplete worker response")
    try:
        message = json.loads(line.decode("utf-8"))
    except (ValueError, RecursionError) as exc:
        raise ProtocolError("Invalid JSON from worker") from exc
    if not isinstance(message, dict) or len(message) != 1:
        raise ProtocolError("Expected a single worker message")
    if "error" in message:
        raise WorkerError(str(message["error"]))
    return message


def _unpack(row: list, names: list[str], action: str) -> dict[str, Any]:
    index, line, position, identifier, rule_id, values, missing = row
    if not isinstance(values, list) or len(values) != len(names) or not isinstance(missing, list):
        raise ProtocolError("Invalid positional row")
    payload = dict(zip(names, values))
    previous = -1
    for i in missing:
        if type(i) is not int or not previous < i < len(names) or values[i] is not None:
            raise ProtocolError("Invalid missing field index")
        del payload[names[i]]
        previous = i
    return {
        "recordIndex": index, "sourceLine": line, "sourcePosition": position,
        "recordIdentifier": identifier, "action": action, "ruleId": rule_id,
        "payload": payload,
    }


def _chunk(work: dict, names: list[str] | None) -> Chunk:
    try:
        action = work["action"]
        if action not in ("INSERT", "UPDATE", "UPSERT", "API"):
            raise ProtocolError("Unexpected action")
        if names is None:
            items = work["items"]
        else:
            items = [_unpack(row, names, action) for row in work["rows"]]
        if not isinstance(items, list) or not items or any(
            item["action"] != action or not isinstance(item["payload"], dict) for item in items
        ):
            raise ProtocolError("Invalid batch items")
        if not isinstance(work["chunkId"], str) or type(work["sequence"]) is not int:
            raise ProtocolError("Invalid batch identifier")
        return Chunk(work["chunkId"], work["sequence"], action, items)
    except (KeyError, TypeError, ValueError) as exc:
        raise ProtocolError("Malformed work message") from exc


def _report(data: dict) -> Report:
    try:
        report = Report(
            status=data["status"], duration_ms=data["durationMs"], metrics=data["metrics"],
            items=data["items"], errors=data["errors"], chunks=data["chunks"],
        )
    except (TypeError, KeyError) as exc:
        raise ProtocolError("Incomplete worker report") from exc
    if (report.status not in ("COMPLETED", "PARTIAL_SUCCESS", "FAILED", "CANCELLED")
            or type(report.duration_ms) is not int or not isinstance(report.metrics, dict)
            or not all(isinstance(v, list) for v in (report.items, report.errors, report.chunks))):
        raise ProtocolError("Malformed worker report")
    return report


def _complete(chunk: Chunk, dispatcher: Callable[[Chunk], int]) -> dict:
    reply = {"chunkId": chunk.chunk_id, "started": True}
    try:
        count = dispatcher(chunk)
        if type(count) is not int or not 0 <= count < 2**64:
            raise ValueError("Dispatcher must return a nonnegative 64-bit integer")
    except Exception as exc:
        return {**reply, "succeeded": False, "error": {
            "code": "PYTHON_DISPATCH_ERROR", "message": str(exc) or type(exc).__name__,
        }}
    key = "resultCount" if chunk.action == "API" else "affectedRows"
    return {**reply, "succeeded": True, key: count}


def _encode(message: dict) -> bytes:
    return (json.dumps(message, separators=(",", ":"), allow_nan=False) + "\n").encode("utf-8")


class Ferron:
    @staticmethod
    def execute_batch(
        *, source: str | os.PathLike, schema: Schema | dict[str, Any],
        dispatcher: Callable[[Chunk], int], default_action: str,
        worker: str | os.PathLike | None = None, chunk_size: int = 1000,
        rules: Sequence[dict[str, Any]] = (), error_policy: str = "FAIL_FAST",
        report_mode: str = "metrics", csv_options: dict[str, Any] | None = None,
        format: Format = Format.OBJECTS,
    ) -> Report:
        """Process a CSV sequentially. Check the report for dispatcher failures."""
        if not callable(dispatcher):
            raise TypeError("dispatcher must be callable")
        schema_data = schema.to_dict() if isinstance(schema, Schema) else schema
        request = _encode({
            "version": 1, "schema": schema_data, "rules": list(rules),
            "defaultAction": default_action, "chunkSize": chunk_size,
            "concurrency": 1, "errorPolicy": error_policy, "reportMode": report_mode,
            "csvOptions": {} if csv_options is None else csv_options,
        })
        command = [worker or os.environ.get("FERRON_WORKER", "ferron-worker"), source]
        positional = Format(format) is Format.POSITIONAL_V1
        if positional:
            command.append("--positional-v1")
        try:
            process = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        except OSError as exc:
            raise WorkerError(f"Cannot start Ferron worker: {exc}") from exc

        with process:
            assert process.stdin is not None and process.stdout is not None
            names = None
            try:
                while True:
                    process.stdin.write(request)
                    process.stdin.flush()
                    message = _receive(process.stdout)
                    if positional and names is None:
                        fields = [[c["propertyName"], c["dataType"]] for c in schema_data["columns"]]
                        if message.get("positionalV1") != fields:
                            raise ProtocolError("Missing or incompatible positional-v1 header")
                        names = [field[0] for field in fields]
                        message = _receive(process.stdout)
                    if "report" in message:
                        if process.wait() != 0:
                            raise WorkerError("Worker exited unsuccessfully")
                        return _report(message["report"])
                    if "work" not in message:
                        raise ProtocolError("Expected work or report")
                    chunk = _chunk(message["work"], names)
                    request = _encode(_complete(chunk, dispatcher))
            except OSError as exc:
                raise ProtocolError("Worker communication failed") from exc
            finally:
                if process.poll() is None:
                    process.kill()
