# Ferron

Ferron processes CSV files in batches. The Rust engine validates rows, evaluates rules in order, and passes batches to application-provided dispatchers in TypeScript (Node.js 24+ ESM), Java 8+ or Python 3.10+.

## Project structure

| Path | Responsibility |
| --- | --- |
| `crates/csv` | CSV reading, decoding, and structural validation |
| `crates/engine` | Schemas, rules, scheduling, cancellation, and reporting |
| `src` | Node-API bindings and native allocation tracking |
| `typescript` | Public API and TypeScript dispatcher coordination |
| `java` | Java client for the local worker |
| `python` | Python client, packaging and integration tests |
| `tests` | Node integration tests and shared cross-language fixtures |

You can build and test the reader and engine crates with Rust. Building the Node.js package also requires pnpm 10.0.0 and the native build tools for your platform.

```sh
pnpm install --frozen-lockfile
cargo test --locked -p ferron-engine -p ferron-csv
pnpm build
pnpm typecheck
pnpm test
pnpm pack
```

## Usage

The example expects a `customers.csv` file with an `id` header and at least one row containing an integer. The supplied dispatcher receives each batch of records and returns its affected row count.

```ts
import { executeBatch, type BatchEntitySchema } from '@ferron-engine/batch';

const schema: BatchEntitySchema = {
    entityName: 'Customer',
    columns: [{
        propertyName: 'id',
        dataType: 'integer',
        nullable: false,
        isPrimaryKey: true,
        isGenerated: false,
        updatable: false,
    }],
    primaryKeys: ['id'],
};

const report = await executeBatch({
    source: { type: 'csv', path: 'customers.csv' },
    schema,
    rules: [],
    defaultAction: 'INSERT',
    chunkSize: 100,
    concurrency: 1,
    reportMode: 'metrics',
    dispatchers: {
        database: {
            async executeBatchMutation({ records }) {
                console.log(records.map(({ values }) => values));
                return { affectedRows: records.length };
            },
        },
    },
});

console.log(report.metrics);
```

The example dispatcher logs records to the console. Applications can supply a repository, a transaction, or an HTTP client. Rules support equality, membership, field presence, empty values, prefixes, suffixes, and substrings. The first matching rule determines the action. Patterns are case-sensitive.

The `full` mode retains individual outcomes. The `metrics` mode keeps all counters and up to 100 diagnostic entries per collection. `FAIL_FAST` stops scheduling new work when a dispatcher fails. `AbortSignal` cooperatively stops scheduling and lets in-flight operations finish.

## Java 8+

Use the [typed Java API](docs/java-sdk-typed.md) for immutable job settings and typed reports, or keep the Gson API below. See the [Java SDK roadmap for CSV microservices](docs/java-sdk-roadmap.md) for planned Maven packaging, security controls, SOLID design and release tests.

Build the local worker with `cargo build --locked -p ferron-engine --bin ferron-worker`.
Run `mvn -f java/pom.xml clean install` and add `io.ferron:ferron-batch:0.1.0` to your Maven project.
Pass the executable path (on Windows, `target/debug/ferron-worker.exe`) separately from the CSV.
Each call starts one Rust process and exchanges UTF-8 JSON lines over standard streams.
Rust reads the CSV directly. For each batch, Java decodes the worker's JSON into a Ferron.Chunk.
Use chunk.action() to select the operation and read each item's payload for the column values.
Java sends the count or error back before Rust delivers the next batch or final report.
Java needs no Node.js installation.

```java
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ferron.Ferron;
import java.nio.file.Paths;

// Inside a method that throws IOException and InterruptedException
JsonObject options = JsonParser.parseString(
        "{\"schema\":{\"entityName\":\"Customer\",\"primaryKeys\":[\"id\"],\"columns\":[" +
        "{\"propertyName\":\"id\",\"dataType\":\"integer\",\"nullable\":false," +
        "\"isPrimaryKey\":true,\"isGenerated\":false,\"updatable\":false}]}," +
        "\"defaultAction\":\"INSERT\",\"chunkSize\":100,\"reportMode\":\"metrics\"}").getAsJsonObject();
JsonObject report = Ferron.executeBatch(Paths.get(args[0]), Paths.get("customers.csv"), options, chunk -> {
    for (JsonElement item : chunk.items()) System.out.println(item.getAsJsonObject().get("payload"));
    return chunk.items().size();
});
System.out.println(report.get("metrics"));
```

Java accepts the engine configuration as a Gson object. It sets version 1 and defaults to
empty rules, concurrency 1 (the only supported value) and `FAIL_FAST`.
The synchronous dispatcher receives classified items and returns affected rows for database
actions or the number of results for `API`. Keep any API response bodies in your application.
Inspect the report's `status` and `errors` for dispatcher failures. Configuration and source
opening errors throw `IOException`. Java has no cooperative cancellation yet.

### Optional positional JSON

The default Java call keeps object-based JSON Lines. With a matching worker, you can reduce
the bytes sent to Java by choosing positional rows. The dispatcher still receives the same
objects, including source positions and identifiers. Using the variables from the example above:

```java
JsonObject compactReport = Ferron.executeBatch(
    Paths.get(args[0]), Paths.get("customers.csv"), options,
    Ferron.Format.POSITIONAL_V1, chunk -> chunk.items().size());
```

Use this call in place of the original one to avoid processing a file twice.
See the [format specification](docs/protocol.md) and [measurements](docs/positional.md).
The TypeScript API and its Node-API transport are unchanged.

### JSON transport benchmarks

With 1,000 rows per batch, positional JSON reduced the bytes sent by the Rust worker
by **43.64% for short rows** and **30.01% for long rows**. Short and long rows contained
8 and 128 ASCII bytes in the `note` field, respectively.

| Metric | JSON objects (default) | Positional JSON |
| --- | ---: | ---: |
| Data sent for 100,000 short rows | 26.58 MB | 14.98 MB |
| Data sent for 100,000 long rows | 38.65 MB | 27.05 MB |
| JVM CPU time for 10 million short rows | 30.02 s | 25.55 s |
| Estimated peak JVM heap for 10 million short rows | 102.5 MiB | 78.4 MiB |

End-to-end processing time varied. For 10 million short rows, it rose from 69.91 s to
71.60 s. For 10 million long rows, it fell from 86.94 s to 83.69 s. JSON objects remain
the default.

Each scenario ran once on Windows x64 with JDK 21 and a dispatcher that counted rows
without writing to a database. Transfer sizes include schema and batch messages.
CPU and heap figures cover the JVM alone. The heap estimate sums memory pool peaks,
which can occur at different times.

See the [benchmark methodology](docs/positional.md) and the raw results for
[JSON objects](docs/baseline.csv) and [positional JSON](docs/positional.csv).

### MessagePack experiment

The [phase 3 experiment](docs/msgpack.md) compared MessagePack with both JSON modes.
The experimental worker encodes positional rows as binary messages and keeps JSON Lines
for configuration and acknowledgements. The public clients retain their existing defaults.

| Workload with 1,000 rows per batch | JSON objects | Positional JSON | MessagePack |
| --- | ---: | ---: | ---: |
| Data sent for 100,000 short rows | 26.58 MB | 14.98 MB | 10.90 MB |
| Data sent for 100,000 long rows | 38.65 MB | 27.05 MB | 23.07 MB |
| Elapsed time for 10 million short rows | 69.91 s | 71.60 s | 75.24 s |
| Elapsed time for 10 million long rows | 86.94 s | 83.69 s | 75.24 s |

MessagePack reduced transfer size by 27.25% for short rows and 14.72% for long rows
relative to positional JSON. Elapsed time varied across the single-run measurements.
The codec remains an experiment under `scripts/msgpack`.

## Python 3.10+

Build the local worker with `cargo build --release --locked -p ferron-engine --bin ferron-worker`.
Install the client with `python -m pip install ./python`. Set `FERRON_WORKER` to the absolute
path of `target/release/ferron-worker` (`ferron-worker.exe` on Windows) or pass `worker=`.
The client uses the Python standard library and runs independently of Java and Node.js.

```python
from ferron import Column, Ferron, Schema

report = Ferron.execute_batch(
    source="customers.csv",
    schema=Schema("Customer", [Column("id", "integer", primary_key=True)]),
    default_action="INSERT",
    dispatcher=lambda chunk: len(chunk.records),
)
print(report.status, report.metrics)
```

The example counts records. Supply a synchronous dispatcher to write to a destination.
The client processes one batch at a time and defaults to JSON objects. Import `Format`
and pass `format=Format.POSITIONAL_V1` for positional rows. See the
[Python guide](python/README.md) for error handling, lifecycle and wheel installation.

### Client startup and processing

Median elapsed time for 100,000 rows over three cold launches in Windows x64 was 1.714 s
for TypeScript, 1.588 s for Java and 1.851 s for Python. These measurements include startup
and vary across rounds. See the [comparison and raw data](docs/clients.md).

### Experimental native adapters

The [native comparison](docs/native.md) runs the same Rust engine inside the JVM or Python
interpreter. These experimental builds are separate from the public clients.

| Client | Rows | Worker median | Native median | Time reduction |
| --- | ---: | ---: | ---: | ---: |
| Java 21 with JNI | 1,000 | 42.873 ms | 15.854 ms | 63.0% |
| Java 21 with JNI | 1,000,000 | 8.401 s | 7.925 s | 5.7% |
| Python 3.12 with PyO3 | 1,000 | 21.800 ms | 9.694 ms | 55.5% |
| Python 3.12 with PyO3 | 1,000,000 | 8.832 s | 8.100 s | 8.3% |

Medians cover three timed runs per route on Windows x64 with 1,000 rows per batch and a
counting dispatcher. Both routes still use JSON for batch contents. The worker remains the
default for Java and Python. See [raw timings](docs/native.csv) for individual runs.
See [how to read the results](docs/native.md#reading-the-results) and
[when to use each approach](docs/native.md#choosing-between-worker-and-native).

## Pentaho Data Integration

**Experimental plugins · 0.1.0-experimental** — [Download Ferron CSV Input and Ferron Database Output](docs/pentaho-plugins.md#downloads) for Windows, Linux and macOS. See the [test data, native comparisons, recommended settings and database coverage](docs/pentaho-plugins.md).

**Ferron Database Output** is a separate Pentaho plugin. Since phase 24.3, enabling field length validation discards a row at the first overlong selected string. Review settings saved in 24.2 before upgrading. Since phase 24.4, configure [Pentaho error handling](docs/database-output-roadmap.md#244-native-pentaho-error-handling) to route the original row and first length error. Without an error hop the row is counted and discarded. Each step copy with active rules logs a [length validation summary](docs/database-output-roadmap.md#246-length-rejection-summary) on normal completion. See the [length validation benchmark](docs/database-output-roadmap.md#248-length-validation-performance), [Unicode length units and tested engines](docs/database-output-roadmap.md#247-unicode-lengths-by-database) and the [roadmap and validation flow](docs/database-output-roadmap.md#expected-flow).

Close Spoon and stop any jobs using Ferron Output. From the repository root, run the [installer](install-ferron-output.sh) in Git Bash on Windows or Bash on Linux/macOS with `unzip` installed.

```bash
bash install-ferron-output.sh
```

Windows defaults to `C:/data-integration`. Git Bash also accepts Windows drive paths when `cygpath` is unavailable. For any other location, set `PDI_HOME`, for example `PDI_HOME="/opt/data-integration" bash install-ferron-output.sh`. The script uses `target/pdi-output/ferron-output.zip` or a ZIP path passed as its first argument. It checks the package, moves the current output plugin to a unique directory under `PDI_HOME/backups`, and installs the replacement. It attempts to restore the previous version if the replacement fails. Keep the printed backup path. To revert manually with Spoon closed, move the new folder outside `plugins` and move the backup back to `plugins/ferron-output`. Ferron CSV Input is left untouched.

**Ferron CSV Input** is an input step for Spoon and Pan. It reads and validates a local CSV
through the worker and emits typed PDI rows with batch ID, sequence, action, source line and
rule ID. Downstream steps control routing, persistence and transactions.

See [how the plugin works](pentaho/README.md#how-ferron-csv-input-works), the [plugin guide](pentaho/README.md) and the [example transformation](pentaho/example/FerronDemo.ktr).
Use the optional [date format setting](pentaho/README.md#dates-for-table-output) to emit typed
Pentaho dates. Existing date columns without a format continue to emit strings.

Use [Cargar columnas](pentaho/README.md#load-columns-from-the-csv) to
sample up to 200 CSV records, preview the first 20 and edit the inferred
schema in Spoon. Existing JSON configurations remain editable.

The [transfer mode selector](pentaho/README.md#transfer-mode) defaults to
**Compatible (JSON)** for new and existing steps. **Alto rendimiento (FTB1)**
decodes binary batches into Java rows. Both modes use the same schema, rules
and output fields. Deploy the JAR and worker from the same plugin ZIP.
See the [packaged plugin comparison](pentaho/PERFORMANCE.md#phase-14--packaged-plugin-and-native-csv-input).

The [PostgreSQL examples](pentaho/example/postgres/README.md) include JDBC
batch inserts and two COPY paths for the same 12 customer fields. The examples
use a separate staging table and leave existing rows in place. See the
[write benchmarks](pentaho/PERFORMANCE.md#phase-16--postgresql-writes).

Tested on PDI 8.3.0.0-371 with Java 8 on Windows x64.

## Roadmap

Ferron aims to support new languages and tools through independent adapters.
The [worker protocol](docs/protocol.md), [shared test cases](tests/contract/expected.json) and
[JSON Lines baseline](docs/baseline.md) describe the current implementation.
The Python client implements the worker protocol independently. The JNI and PyO3 prototypes remain experimental.

**TypeScript applications will keep the existing `@ferron-engine/batch` API and direct Node-API
integration.** No migration, Java runtime or worker executable will be required for Node.js.
The Pentaho plugin ships separately from the language clients.

See the [roadmap and compatibility checks](docs/roadmap.md) for proposed phases and acceptance criteria.

## Distribution and migration

Install a locally built tarball with `npm install /path/to/ferron-engine-batch-0.1.0.tgz`. Build and pack on the target platform to include its native binary. The npm package is `@ferron-engine/batch`. The [release guide](docs/release.md) explains how to prepare a cross-platform tarball and publish it.

Ferron grew out of the Batch module and CSV reader in TyORM. TyORM applications can keep using entity metadata, transactions, and `Repository.saveMany` through a supplied dispatcher. The TyORM repository contains the PostgreSQL import example that uses Ferron.
