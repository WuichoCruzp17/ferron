# Ferron for Python

Run the Ferron CSV engine from Python 3.10+ with a synchronous dispatcher.
The client uses the Python standard library. The native worker is a separate executable.
Install the local wheel with `python -m pip install path/to/ferron_engine_batch-0.1.0-py3-none-any.whl`.

Build the worker from the Ferron repository with
`cargo build --release --locked -p ferron-engine --bin ferron-worker`.
Set `FERRON_WORKER` to the absolute path of `target/release/ferron-worker`
(`ferron-worker.exe` on Windows), pass `worker=` explicitly, or put it on PATH.

## Example

Create a UTF-8 file named `customers.csv` with the following contents.

```csv
id,name
1,José
2,Lin
```

```python
from ferron import Column, Ferron, Schema

schema = Schema("Customer", [
    Column("id", "integer", primary_key=True),
    Column("name", "string"),
])

def save_customers(chunk):
    records = chunk.records
    print(chunk.action, records)
    return len(records)

report = Ferron.execute_batch(
    source="customers.csv",
    schema=schema,
    default_action="INSERT",
    chunk_size=1000,
    dispatcher=save_customers,
)
print(report.status, report.metrics)
```

Replace the print statement with a database or service call. Return the affected row count
for database actions or the result count for API actions. `chunk.items` includes the full
metadata, including identifiers, rule IDs and source positions. `chunk.records` contains only
payloads. The application owns transactions and any external side effects.

## Options and lifecycle

Each call starts one worker and passes the CSV path as an argument. Rust reads the CSV,
validates rows and sends one batch at a time. Python acknowledges each batch before
receiving the next. The client closes the pipes and waits for the worker on return.
If the call is interrupted the client stops the worker. Check the destination before retrying
an interrupted operation because external changes may already have been committed.

- Use `from ferron import Format` and pass `format=Format.POSITIONAL_V1` to opt into
  positional JSON. The default is `Format.OBJECTS`. Both deliver the same dispatcher objects.
- Pass a `Schema` or a version 1 schema dictionary. Nested schema, rule and CSV option
  dictionaries use the worker's camelCase keys. Rules default to an empty list.
  For example, use `csv_options={"delimiter": ";"}` for semicolon-delimited input.
- `report_mode="metrics"` keeps counters and bounded diagnostics. Choose `"full"` for
  individual outcomes. Inspect `report.status`, `report.metrics`, `report.errors`,
  `report.items`, `report.chunks` and `report.duration_ms`.
- A dispatcher exception or invalid count is reported as `PYTHON_DISPATCH_ERROR`.
  The default `error_policy="FAIL_FAST"` stops new work. Use `"CONTINUE_ON_ERROR"` to
  continue. Affected rows may be marked `UNKNOWN`. Inspect the returned report.
- Catch `WorkerError` for startup and worker-reported failures, including missing CSVs,
  and `ProtocolError` for disrupted or incompatible messages. Both extend `FerronError`.

## Build and test from the repository root

With the worker built and `FERRON_WORKER` set, run:

```sh
python -m pip install build
python -m build python
python -m pip install python/dist/ferron_engine_batch-0.1.0-py3-none-any.whl
python -m unittest discover -s python/tests -v
```

The distribution name is local and has not been published to PyPI.
