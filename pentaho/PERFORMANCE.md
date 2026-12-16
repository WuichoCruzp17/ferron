# Pentaho input performance

The PDI step reads positional-v1 JSON arrays in schema order. The worker sends a
header once. Java verifies the names and types before accepting data. The step
reads values directly by index, maps missing and null values to PDI null, and
keeps the five diagnostic fields. Existing transformations need no changes.
Use the JAR and worker from the same build. Public Java clients still receive
object payloads with either transport.

## Reproduce the measurements

1. Use a separate transformation containing only Ferron CSV Input and Dummy.
   Remove Table output before running. The customer load uses table truncation.
2. Start the PDI JVM with `-DFERRON_PROFILE=true` for diagnostic runs.
   Look for `Ferron profile` in the Basic log. The default is off. Use unprofiled
   runs for performance comparisons because timing every putRow adds overhead.
3. Save the step's JSON options to a file. From the repository root run the
   following command with the same CSV and options paths.

```sh
cargo run --release --locked -p ferron-engine --example pdi_baseline -- customers.csv options.json
```

The Rust example acknowledges each batch in memory. It measures CSV processing,
validation, classification and batch completion without sending rows to Java.
As in the plugin, date display patterns are removed before opening the engine.
PDI date conversion and downstream writes are excluded. Check the row counts
and errors before comparing times. For stable comparisons alternate versions
and report the median of at least five runs per version on the same host.

## Initial measurements

PDI 8.3, JDK 8, 2 GiB maximum Java heap, 2,000,000 customer records, 12 fields,
one formatted date, 2,000 batches of 1,000, API action and no custom rules.
Each result below is a single observation. The twelve typed fields matched
the previous SHA-256 digest in a separate verification run.

| Scope | Seconds | Rows per second |
| --- | ---: | ---: |
| Original object transport to Dummy | 51.823 | 38,593 |
| Positional transport to Dummy | 49.358 | 40,520 |
| Rust engine alone | 34.727 | 57,592 |

Throughput equals delivered rows divided by elapsed seconds. The Rust row
counts represent locally acknowledged records. Do not add the engine time
to the PDI time. The engine already runs while PDI waits for data.

### Separate profiled run

| Log field | Seconds | Included work |
| --- | ---: | --- |
| receiveAndDecodeMs | 43.420 | Waiting for the worker, reading the pipe and parsing JSON |
| prepareRowsMs | 2.585 | Dispatch loop, type and date conversion, metadata and counters |
| putRowMs | 1.261 | Handing rows to PDI, including downstream waits |
| otherMs | 0.143 | Startup, acknowledgements, schema checks and remaining overhead |
| totalMs | 47.411 | Entire tracked worker call |

Counters are truncated to milliseconds independently. The transformation took
47.519 seconds including PDI overhead. The receive interval includes Rust work.
The isolated engine measurement makes CSV processing and validation the next
profiling targets. These measurements cannot isolate the cost of JSON or
predict the benefit of JNI.

## Phase 3 — Rust engine optimization

The engine resolves column and rule positions once when opening a CSV. Rules
compare the original text, so an integer written as `001` can still match a
rule for `001`. Validation errors retain priority. String values move into
the payload. While a batch awaits acknowledgement, the engine retains counts
and report metadata, avoiding a second copy of the payload. Metrics mode also
limits the retained sample, including when acknowledgements arrive out of order.

The following runs used the same customer file and configuration as above.
Each row represents one run. The reference for each reduction is the previous
phase in the same scope. Timings are preliminary and exclude PostgreSQL.

| Scope and change | Seconds | Rows/s | Elapsed time reduction |
| --- | ---: | ---: | ---: |
| Rust, previous phase | 34.727 | 57,592 | Reference |
| Rust, indexed fields and string moves | 28.184 | 70,962 | 18.84% |
| Rust, also retaining only report metadata | 21.785 | 91,806 | 37.27% |
| PDI to Dummy, previous positional version | 49.358 | 40,520 | Reference |
| PDI to Dummy, both engine changes | 33.748 | 59,263 | 31.63% |

Elapsed time reduction = (reference seconds - current seconds) / reference seconds × 100.
The PDI run delivered 2,000,000 rows with zero errors. A separate pass over the
12 typed customer fields reproduced the original SHA-256 digest in row order.
The difference between standalone and PDI timings includes worker serialization,
transport, Java conversion and PDI processing. A transport benchmark is needed
to estimate the potential benefit of binary transfer.

## Phase 4 — PDI transport comparison

The benchmark uses the same positional row layout, Java conversion loop and
Dummy output for all three paths. Each measurement starts a new JDK 8 JVM
with a 2 GiB heap. Timing starts immediately before transformation preparation
and ends after both steps finish. JVM startup and Kettle initialization are
excluded. Each transport runs first, second and last once.

| Transport | Round 1 (s) | Round 2 (s) | Round 3 (s) | Median (s) | Rows/s at median |
| --- | ---: | ---: | ---: | ---: | ---: |
| JSON | 32.723 | 33.521 | 33.160 | 33.160 | 60,314 |
| MessagePack | 30.127 | 32.261 | 29.472 | 30.127 | 66,386 |
| JNI | 34.868 | 34.387 | 33.877 | 34.387 | 58,162 |

Throughput = 2,000,000 / median elapsed seconds. Each run uses 1,000 rows
per batch. Separate verification passes hash all 12 typed customer values in
row order. The three SHA-256 digests matched the phase 3 reference. This
check excludes the five diagnostic fields and the cost of database writes.

- JSON uses the production positional worker over standard streams.
- MessagePack uses binary positional frames from a separate worker and JSON
  acknowledgements. The prototype requires msgpack-core and caps each frame
  at 64 MiB.
- JNI runs Rust inside the JVM. It copies positional JSON into a direct buffer
  and decodes it with Gson. This measures the existing JNI design, which
  still pays JSON serialization and parsing costs. It has no worker process
  to terminate when a read blocks.

MessagePack finished first in all three rounds. Its median elapsed time was
9.15% lower than JSON. JNI took 3.70% longer than JSON. For this workload,
MessagePack is the candidate for further testing. Keep the production default
until large batches, cancellation and the additional dependency have been
tested in the target installation. Three observations per path give an
initial comparison for this file and host.

### Run the benchmark on Windows

Use the customer CSV and its formatted-date options JSON. The verification
pass expects a non-null integer in column 1, a date in column 11, and strings
in the remaining ten columns. Set JAVA_HOME to JDK 8. The script defaults to
PDI 8.3 in `C:\data-integration` and the local Maven cache for Gson 2.13.2
and msgpack-core 0.9.9. Override the paths with `-PdiHome`, `-Gson` and
`-Msgpack` as needed.

```powershell
.\scripts\pdi\transport.ps1 -Csv docs\customers.csv -Config docs\customers-date.json -Rows 2000000 -Rounds 3
```

The script builds a benchmark-only plugin in `target/pdi-transport`, redirects
the input call in a temporary source copy and uses the repository demo KTR
as a template. It verifies that the only steps are Ferron and Dummy and
rejects database connections. Logs and the generated transformation remain
in the run directory. Keep this experimental build separate from Spoon.
The normal plugin continues to use positional JSON.

## Phase 5 — Streaming JSON and date conversion

The production PDI step now reads positional JSON directly from the worker
pipe. It skips the record index, source position object, record identifier and
missing-index list while decoding each row. PDI still receives the source line,
rule ID, typed payload and chunk metadata. The step decodes a batch before
dispatching it and keeps the same acknowledgement protocol. This change is
local to Pentaho. The public Java, TypeScript and Python clients are unchanged.

Each formatted date column caches up to 2,048 successful conversions in the
step's time zone. Each entry holds the original text and epoch milliseconds.
A different string at the same index triggers strict parsing before replacing
the entry. Invalid dates are never cached. Every non-null output gets its own
mutable Java Date. High-cardinality timestamps can have few cache hits.

### End-to-end comparison without profiling

PDI 8.3, JDK 8u202, 2 GiB maximum heap, 2,000,000 customer records, 1,000 rows
per batch, positional JSON and Dummy output. Each run started a fresh JVM.
The measured interval covers transformation execution. The two versions ran
in the order A/B, B/A, A/B using the same Rust worker.

| Version | Run 1 (s) | Run 2 (s) | Run 3 (s) | Median (s) | Rows/s at median |
| --- | ---: | ---: | ---: | ---: | ---: |
| A. Previous plugin (2066eff) | 36.325 | 34.928 | 34.979 | 34.979 | 57,177 |
| B. Streaming JSON and date cache | 29.077 | 31.669 | 29.485 | 29.485 | 67,831 |

Median elapsed time fell by 15.71% and throughput increased by 18.63%.
All six runs delivered 2,000,000 rows. A separate SHA-256 check over the
12 typed fields in row order matched the phase 3 and phase 4 results.
These results exclude PostgreSQL and do not predict database load times.

### Separate diagnostic runs

These single runs enabled `-DFERRON_PROFILE=true` and JDK 8
`-XX:+PrintGC -Xloggc:gc.log`. GC counts and pause totals cover the entire
JVM process, including startup. They do not measure allocated bytes or peak
memory. The timings vary with machine load and JVM heap resizing.

| Variant | Receive and decode (s) | Prepare rows (s) | putRow (s) | Total transformation (s) | GC events | GC pauses (ms) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Previous plugin | 29.622 | 2.617 | 1.158 | 33.684 | 235 | 299 |
| Date cache only | 30.884 | 1.778 | 1.559 | 34.482 | 269 | 312 |
| Date cache and streaming | 27.244 | 1.118 | 1.892 | 30.510 | 67 | 91 |

The cache-only run spent less time preparing rows but took longer overall.
Receive and decode includes waiting for Rust. These observations cannot
isolate parser CPU time. The full comparison above uses both changes.
The phase 4 JSON measurements describe the previous decoder.
