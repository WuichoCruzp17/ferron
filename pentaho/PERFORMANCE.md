# Pentaho input performance

See the [Rust execution map and measurement plan](RUST-FLOW.md) for the profiled 650-row FTB1 runs.

The PDI step defaults to positional JSON. The optional FTB1 mode decodes
binary batches directly into Java rows. Both verify the schema, map missing
and null values to PDI null and keep five diagnostic fields. Existing
transformations need no changes. Use the JAR and worker from the same build.
The public Java client API is unchanged.

See the [Spoon comparison and controlled trials](#spoon-comparison-with-postgresql) for the two-million-row customer load.

See [phase 14](#phase-14--packaged-plugin-and-native-csv-input) for the
packaged modes and native CSV File Input and [phase 15](#phase-15--memory-and-garbage-collection)
for Java allocation and GC measurements. See [phase 16](#phase-16--postgresql-writes)
for end-to-end PostgreSQL loads. Earlier sections describe the
implementations available when each experiment ran.

## Reproduce the measurements

1. Use a separate transformation containing only Ferron CSV Input and Dummy.
   Remove Table output before running. The customer load uses table truncation.
2. Enable **Activar estadísticas de rendimiento** in the step for diagnostic runs.
   Look for `Ferron profile` and `Ferron Rust profile` in the Basic log. The default is off. Use unprofiled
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

## Phase 6 — Batch size and Rust ownership

The CSV reader caps each source block at the smaller of `chunkSize` and
`csvOptions.chunkSize`. Grouping a block by action can only reduce the number
of rows in each group. The engine now moves each group directly into its
dispatch queue. The previous version cloned the complete payload of every
group. The worker protocol and default settings are unchanged.

### Batch-size sweep

PDI 8.3, Java 8u202, 2 GiB maximum Java heap, positional JSON, one step copy,
2,000,000 customers, 12 fields, one date conversion, API action, no custom
rules, and Dummy output. Both size limits were set to the displayed value.
Each run started a fresh JVM. All six runs delivered the expected row count
and had zero rejects. Timing excludes JVM startup, hashing and database writes.

| Rows per batch | Actual batches | Seconds | Rows/s | JVM peak MiB | Rust peak MiB |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 100 | 20,000 | 21.777 | 91,840 | 189.8 | 4.4 |
| 500 | 4,000 | 19.910 | 100,452 | 466.0 | 5.9 |
| 1,000 | 2,000 | 23.025 | 86,862 | 197.1 | 8.5 |
| 5,000 | 400 | 26.749 | 74,769 | 206.3 | 24.1 |
| 10,000 | 200 | 23.879 | 83,756 | 291.9 | 42.3 |
| 50,000 | 40 | 27.737 | 72,106 | 779.9 | 187.2 |

The sweep shows one execution per size. The script polls the Windows peak
working set of each process every 200 ms. This includes runtime and native
memory. The two peaks can occur at different times and are reported separately.
Heap resizing and garbage collection can change the JVM high-water mark
between runs. A short-lived process may exit before a sample is available.

### Follow-up runs

The first three sizes were measured twice more in opposite orders. The
reference is the previous plugin (555d282) using the same file and default
1,000-row batches. The reference runs and the sweep were taken at different
times on the same host. The throughput column uses the median elapsed time.

| Build | Batch size | Run 1 (s) | Run 2 (s) | Run 3 (s) | Median (s) | Rows/s |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Previous | 1,000 | 32.389 | 32.475 | 32.517 | 32.475 | 61,586 |
| Phase 6 | 100 | 21.777 | 23.704 | 21.780 | 21.780 | 91,827 |
| Phase 6 | 500 | 19.910 | 22.011 | 19.942 | 19.942 | 100,291 |
| Phase 6 | 1,000 | 23.025 | 23.321 | 22.402 | 23.025 | 86,862 |

At 1,000 rows, removing the group copy reduced median elapsed time by
29.10%. Changing the phase 6 batch size from 1,000 to 500 reduced it by
another 13.39% relative to the new 1,000-row time. At 500 rows the JVM peaks
were 466.0, 196.9 and 190.1 MiB. Rust peaks were 5.9, 6.1 and 5.7 MiB.
The 500-row verification pass matched the phase 5 SHA-256 digest for the
12 customer fields. The 1,000-row default remains unchanged. For similar
input-only jobs, try 500 before increasing the size.

### Reproduce on Windows

From the repository root, build the plugin with Java 8 and use the same
customer fixture and formatted-date JSON as in phase 4. The script copies
the plugin into a unique folder under `target`, generates temporary JSON
and a Ferron-to-Dummy transformation, and writes logs and `results.csv`
there. The `result` column holds milliseconds for timing runs and Base64
SHA-256 for the separate customer verification pass. Compare digests using
the same JVM time zone. The verification step expects the twelve typed,
non-null customer fields described in phase 4.

```powershell
.\pentaho\build.ps1 -Test
.\scripts\pdi\chunks.ps1 -Csv docs\customers.csv -Config docs\customers-date.json
.\scripts\pdi\chunks.ps1 -Csv docs\customers.csv -Config docs\customers-date.json -Sizes 500,100,1000 -Rounds 2 -VerifySize 500
```

For other datasets, provide the expected row count with `-Rows` and omit
`-VerifySize`. Use a single action and zero rejects for comparable batch
counts. The CSV byte limit, action groups and validation failures can produce
smaller batches. A different batch size also changes chunk IDs, sequence
boundaries and acknowledgement frequency. Measure again with the real
downstream steps before changing a production load.

## Phase 7 — Bounded CSV prefetch

An optional Rust reader thread can parse the next CSV block while the
engine classifies the current block and waits for PDI to accept it. A
zero-capacity channel makes the reader hand over each block before starting
the next one. This bounds read-ahead to one block per reader. Validation,
grouping by action and dispatch still run in the original order, with one
outstanding acknowledgement. Only consumed blocks count toward the report.
The reader can advance the underlying file even when its last block is
discarded on cancellation or failure.

The default is sequential. With prefetch enabled the Java PDI
adapter requests `--positional-v1-prefetch` from the bundled worker.
Ordinary Java, Python and TypeScript calls keep their existing behavior.
The Rust entry point is `BatchEngine::open_with_prefetch`. Callers using
`BatchEngine::open` keep sequential reads.

### Measurements

PDI 8.3, Java 8u202, 2 GiB maximum heap, two million customer rows, 12 typed
fields, one formatted date, 500 rows per batch, positional JSON and Dummy.
Each run started a fresh JVM with the same plugin build. The order was
sequential/prefetch, prefetch/sequential, sequential/prefetch.
Timing covers transformation execution. Startup, hashing and PostgreSQL
writes are excluded.

| Mode | Run 1 (s) | Run 2 (s) | Run 3 (s) | Median (s) | Rows/s | JVM peak range (MiB) | Rust peak range (MiB) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Sequential | 21.544 | 21.161 | 20.211 | 21.161 | 94,513 | 189.4–190.7 | 5.9–6.1 |
| Prefetch | 15.306 | 17.373 | 16.050 | 16.050 | 124,611 | 190.1–190.6 | 6.5 |

Median elapsed time fell by 24.15% and throughput increased by 31.84%.
Throughput is 2,000,000 divided by median elapsed seconds. Both modes
completed 4,000 batches with zero rejects on every run. Separate passes
produced identical SHA-256 digests for the 12 typed fields in row order,
matching phase 6. Memory values use the Windows process peak working set
method from phase 6. Results apply to this machine and file. Larger CSV
blocks may increase the memory cost of prefetching.

### Reproduce on Windows

Build the plugin first. Use the customer CSV and formatted-date schema from
phase 6. The script launches isolated JVMs, checks the reported counts and
compares the two customer digests after the timed runs.

```powershell
.\pentaho\build.ps1 -Test
.\scripts\pdi\chunks.ps1 -Csv docs\customers.csv -Config docs\customers-date.json -Sizes 500 -Rounds 3 -ComparePrefetch -VerifySize 500
```

Use `-Prefetch` alone for a prefetch-only sweep. Omit both switches to
run sequentially. The two switches are mutually exclusive.

## Step-specific settings in Spoon

Use the **Rendimiento** section in Ferron CSV Input to set the batch size,
prefetch and profiling independently for each step. The batch field edits
the existing JSON. The two switches are stored as `prefetch` and `profile`
in step metadata. Explicit settings override global defaults. Older steps
without these attributes retain the previous behavior of `FERRON_PREFETCH`
and `FERRON_PROFILE` until the dialog is accepted and the changes are saved.

The SWT test exercises editing, cancellation, reopening, XML serialization
and a mock repository. Two isolated runs on PDI 8.3 used 500-row batches
and Dummy output. The first enabled both switches without JVM properties.
The second disabled both switches with both global properties enabled.
Each completed 4,000 batches and reproduced the same SHA-256 digest over
2,000,000 customer rows. Only the first run emitted the profile line.

## Phase 8 — Detailed Rust and Java timings

Enable **Activar estadísticas de rendimiento** in Ferron CSV Input and use
Basic logging. The existing checkbox now requests `--profile` from the bundled
positional JSON worker. Install the worker and JAR from the same build.
With profiling off, the worker omits the optional `rustProfile` object and
PDI omits both profile lines. The ordinary Java, TypeScript and Python APIs
require no changes.

### How to read the counters

All durations are elapsed milliseconds, truncated after aggregation. Zero
can mean less than one millisecond. Use the two log lines as separate views
of the same transformation. Java waits while Rust computes, Rust may block
while Java consumes data, and the reader can work on a later block in
parallel. Adding these three views together would count time more than once.

**Ferron profile** measures the Java step. Its main intervals are disjoint.

| Field | What it measures |
| --- | --- |
| `rows`, `prefetch` | Rows handed to PDI and whether the worker reads ahead. |
| `totalMs` | Tracked worker call in the step, excluding PDI startup and final reporting. |
| `receiveAndDecodeMs` | All calls to fetch worker messages, including header and final report. |
| `pipeReadMs` | Time inside Java stream reads, including time waiting for the worker and copying bytes. |
| `decodeMs` | Receive time outside stream reads, including UTF-8 conversion, JSON parsing and allocation. |
| `responseBytes` | Bytes consumed from worker stdout, including header and report. |
| `prepareRowsMs` | Row preparation, date conversion, diagnostic fields and counters. |
| `putRowMs` | Hand-off to PDI, including any downstream waits. |
| `otherMs` | Remaining time, including process startup, schema checks and acknowledgements. |

```text
receiveAndDecodeMs ≈ pipeReadMs + decodeMs
totalMs ≈ receiveAndDecodeMs + prepareRowsMs + putRowMs + otherMs
```

**Ferron Rust profile** measures the worker. The first six intervals below
partition the main loop from after the schema header to before the final report.

| Field | What it measures |
| --- | --- |
| `nextWorkMs` | Getting the next classified batch, including source wait and bookkeeping. |
| `encodeMs` | Positional layout, JSON serialization and buffering, excluding underlying writes. |
| `pipeWriteMs` | Elapsed time in stdout writes and flushes, including backpressure. |
| `ackWaitMs` | Reading acknowledgements from Java, including time waiting for the consumer. |
| `ackProcessMs` | Parsing completions and updating the engine state. |
| `releaseMs` | Dropping each dispatched batch after its acknowledgement. |
| `workerLoopMs` | Main loop elapsed time, including timer overhead. |
| `workBytes` | Serialized work messages including framing, excluding the schema and report. |

The following counters break down `nextWorkMs`. Remaining time includes
scheduling and in-flight tracking.

| Field | What it measures |
| --- | --- |
| `sourceNextMs` | Time the main thread spends getting blocks. With prefetch it measures hand-off and waiting. |
| `rulesMs` | Matching conditions against original text. Empty rules skip the timer. |
| `validateConvertMs` | Required-field checks, type conversion and payload construction in the same column loop. |
| `recordOtherMs` | Remaining classification work such as source positions, identifiers and outcome construction. |
| `groupAndQueueMs` | Processing outside classification, including action grouping, rejected-row sampling and queueing. |

The reader reports `fileBytes`, `fileReadMs` and `csvParseMs`. File reads
include OS cache hits. CSV time includes decoding, parsing and block creation
outside file reads, including reader initialization. With prefetch, these
reader intervals overlap the main loop. They can include speculative reads
that never become dispatched rows after a failure. Neither pipe counter
isolates pure transport latency.

### Customer benchmark

PDI 8.3, JDK 8u202, 2 GiB heap, 2,000,000 customers, 12 typed fields, no
custom rules, prefetch enabled, 4,000 batches of 500, Dummy output. Each
execution used a fresh JVM. The order alternated within each pair. Hash
checks ran separately. This benchmark excludes PostgreSQL.

| Profiling | Run 1 (s) | Run 2 (s) | Run 3 (s) | Median (s) | Rows/s at median |
| --- | ---: | ---: | ---: | ---: | ---: |
| Off | 17.501 | 16.628 | 14.852 | 16.628 | 120,279 |
| On | 17.980 | 16.688 | 16.189 | 16.688 | 119,847 |

The observed difference between medians was 60 ms (0.36%). The paired
differences were 479, 60 and 1,337 ms. Three rounds do not establish a
fixed profiling cost. Both verification passes reproduced the phase 7
digest for the twelve typed fields in row order.

The second profiled run illustrates the overlapping intervals. The worker
read 349,423,206 bytes and wrote 696,188,402 bytes of batch messages
(1.99 times the CSV size). Java read 696,189,390 bytes including the
header and final report.

| Scope | Measurements in milliseconds |
| --- | --- |
| CSV reader | File reads 276, CSV processing 4,864 |
| Rust main loop (16,553) | Next work 5,757, encoding 2,692, writing 2,766, waiting for acknowledgements 2,310, processing them 119, dropping batches 2,903 |
| Inside next work | Source wait 22, rules 0, field validation and conversion 3,869, other record work 1,415, grouping 276 |
| PDI step (16,574) | Receive and decode 14,504, preparing rows 1,122, handing off rows 770, other 176 |
| Inside receive and decode | Java stream reads 10,647, decoding 3,857 |

The reader spent 4.864 s processing CSV, yet the main thread spent only
22 ms getting blocks. Investigate allocation and release of the typed
payloads before tuning the CSV reader. The Java stream read time includes
waiting for the next work message and cannot by itself justify changing
the transport.

### Reproduce the comparison on Windows

```powershell
.\pentaho\build.ps1 -Test -TestDialog
.\scripts\pdi\chunks.ps1 -Csv docs\customers.csv -Config docs\customers-date.json -Sizes 500 -Prefetch -CompareProfile -Rounds 3 -VerifySize 500
```

Use `-Profile` for diagnostics only or `-CompareProfile` for paired runs.
Keep the prefetch mode fixed during a profile comparison. The script writes
`results.csv`, `profiles.csv` and individual logs to its run folder in
`target`. Filter by `task=time` to exclude verification passes. Disable
profiling for routine throughput measurements.

## Phase 9 — Reducing per-row allocations

The positional JSON and MessagePack workers now store validated values in a
vector in schema order. A missing property is distinct from an explicit JSON
null. Each row is serialized directly from those values without building a
second vector for the batch. For the 12-column customer fixture, this removes
24 million payload key copies over two million valid rows. Primary-key values
and diagnostic metadata are still retained separately.

The default Rust `BatchEngine` uses named maps. Public Java, Python and
TypeScript clients keep their existing payload contracts. The JNI prototype
still reads named payloads. The measurements below cover the positional JSON worker used by PDI. The new package needs no KTR or
JSON changes and retains the existing prefetch and profiling switches.

### Controlled comparison

PDI 8.3, JDK 8u202, 2 GiB heap, 2,000,000 customer rows, 12 typed fields,
one formatted date, no custom rules, prefetch on, 4,000 batches of 500.
Each run started a fresh JVM with Dummy output. The execution order was
8/9, 9/8, 8/9. Timings exclude JVM startup, the verification pass and
PostgreSQL. The phase 8 reference was the saved build from that phase.

| Version | Run 1 (s) | Run 2 (s) | Run 3 (s) | Median (s) | Rows/s at median |
| --- | ---: | ---: | ---: | ---: | ---: |
| Phase 8 | 18.754 | 15.726 | 16.431 | 16.431 | 121,721 |
| Phase 9 | 11.737 | 11.484 | 11.217 | 11.484 | 174,155 |

Median time fell by 30.11% and throughput increased by 43.08%. Throughput
is 2,000,000 divided by the median elapsed seconds. The three phase 9 runs
all exceeded 150,000 rows/s. These are results for this fixture and host.

| Version | Rust peak MiB (three runs) | JVM peak MiB (three runs) |
| --- | --- | --- |
| Phase 8 | 6.8, 6.7, 6.7 | 191.4, 190.6, 197.5 |
| Phase 9 | 5.6, 5.5, 5.5 | 206.3, 289.7, 201.3 |

Median peak working set fell from 6.7 to 5.5 MiB for Rust and rose from
191.4 to 206.3 MiB for Java. The largest Java observation in these six runs was 289.7 MiB.
These Windows process peaks include runtime memory. They cannot establish
a reduction in total memory use or the cause of Java heap variation.

### Stage timings from separate profiled runs

| Counter (ms) | Phase 8 | Phase 9 |
| --- | ---: | ---: |
| Rust nextWorkMs | 5,542 | 2,616 |
| Rust validateConvertMs | 3,761 | 1,404 |
| Rust recordOtherMs | 1,322 | 778 |
| Rust encodeMs | 2,535 | 1,415 |
| Rust releaseMs | 2,654 | 1,352 |
| Rust pipeWriteMs | 2,759 | 3,104 |
| Java pipeReadMs | 10,024 | 5,045 |
| Java decodeMs | 3,845 | 3,906 |
| Java prepareRowsMs | 1,067 | 1,125 |
| Java putRowMs | 736 | 769 |

Each column is a single observation. The counters overlap as described in
phase 8. Identifier construction moved into the field loop in phase 9,
so use nextWorkMs to compare overall preparation cost. Both builds emitted
696,188,402 bytes of work messages. The change reduced encoding work while
keeping the wire layout. Java decoding remains a candidate for optimization.

A separate verification pass matched the phase 8 SHA-256 digest over all
12 typed fields in row order. The protocol regression test covers reordered
columns, absent values, nested JSON, explicit nulls, composite primary keys
and rejected rows, with prefetch both on and off.

After moving worker-only code out of the shared JNI module, a final package
check took 10.486 s (JVM peak 290.8 MiB, Rust peak 5.8 MiB). Its verification
pass matched the same digest. This extra run is excluded from the paired
comparison above.

### Reproduce on Windows

Use separate extracted phase 8 and phase 9 plugin directories. Set
`-PluginDir` to the corresponding `ferron-input` directory for each run.
Keep profiling off for the six timing runs. The following examples use
the current build.

```powershell
.\pentaho\build.ps1 -Test -TestDialog
.\scripts\pdi\chunks.ps1 -Csv docs\customers.csv -Config docs\customers-date.json -Sizes 500 -Prefetch -Rounds 3
.\scripts\pdi\chunks.ps1 -Csv docs\customers.csv -Config docs\customers-date.json -Sizes 500 -Prefetch -Profile -VerifySize 500
```

## Phase 10 ? MessagePack with prefetch

The isolated PDI 8.3 benchmark ran Ferron CSV Input into Dummy on Java 8
with 2,000,000 customer records, batches of 500, prefetch enabled and no
database. Each run started a fresh JVM. Timing covers transformation
preparation through completion, excluding JVM startup and Kettle initialization.
Each transport ran first, second and third once across the three rounds.

| Transport | Round 1 (s) | Round 2 (s) | Round 3 (s) | Median (s) | Rows/s |
| --- | ---: | ---: | ---: | ---: | ---: |
| Positional JSON (PDI) | 11.960 | 11.407 | 12.143 | 11.960 | 167,224 |
| MessagePack (full row) | 11.089 | 11.830 | 11.220 | 11.220 | 178,253 |
| MessagePack (PDI fields) | 10.245 | 9.602 | 9.896 | 9.896 | 202,102 |

Rows/s = 2,000,000 / median seconds. Against JSON measured in these same
rounds, selective MessagePack reduced elapsed time by 17.26% and increased
throughput by 20.86%. Only two of its three runs exceeded 200,000 rows/s.
Both PDI readers retain the source line, rule ID and typed payload. They
skip the record index, source position, record identifier and missing-value
indices. Both MessagePack variants transmit identical fields.

Separate verification passes hashed the twelve typed customer fields in
row order. All three matched SHA-256 (Base64)
`AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE=`.
This fixture covers non-null customers. The full MessagePack decoder also
passed the shared Java contract with prefetch on and off. Database throughput
and peak memory were outside this comparison.

### Reproduce on Windows

Use the same CSV, schema and JVM time zone to reproduce the digest.
Set both batch sizes in a temporary copy of the configuration.

```powershell
New-Item -ItemType Directory -Force target | Out-Null
$config = Get-Content docs/customers-date.json -Raw -Encoding UTF8 | ConvertFrom-Json
$config.chunkSize = 500
$config.csvOptions | Add-Member -NotePropertyName chunkSize -NotePropertyValue 500 -Force
[IO.File]::WriteAllText("$pwd/target/customers-500.json", ($config | ConvertTo-Json -Depth 64))
.\scripts\pdi\transport.ps1 -Csv docs/customers.csv -Config target/customers-500.json -Prefetch -Rounds 3
```

With `-Prefetch`, the harness includes the selective reader in place of JNI,
which lacks this prefetch option. Without the switch the original JSON,
MessagePack and JNI comparison remains available. The packaged plugin
continues to use JSON. MessagePack is a benchmark candidate for comparison
with a typed binary transport.

## Phase 11 ? Typed binary transport

PDI 8.3 and Java 8 processed 2,000,000 customer records per run with
prefetch enabled, 500 rows per batch and Dummy as the destination. As in
phase 10, each transport ran once in each position, in a fresh JVM.
Throughput equals 2,000,000 divided by the median time in seconds.

| Transport | Round 1 (s) | Round 2 (s) | Round 3 (s) | Median (s) | Rows/s |
| --- | ---: | ---: | ---: | ---: | ---: |
| Positional JSON | 11.115 | 11.973 | 13.195 | 11.973 | 167,043 |
| MessagePack (PDI fields) | 9.825 | 11.171 | 10.600 | 10.600 | 188,679 |
| Typed binary (FTB1) | 9.427 | 10.705 | 8.934 | 9.427 | 212,157 |

FTB1 increased median throughput by 27.01% over JSON and 12.44% over
selective MessagePack in this run set. Median elapsed time fell by 21.26%
and 11.07%, respectively. Only the fastest FTB1 run reached the target
of 220,000 rows/s (223,864 rows/s). Three runs provide a preliminary
estimate. These measurements exclude database writes.

### What changed

The benchmark worker writes the FTB1 signature followed by length-prefixed
frames capped at 64 MiB. Control frames carry JSON. Work frames contain
JSON chunk metadata, the column and row counts, then each source line,
optional rule ID and cells in schema order. Tags distinguish null, false,
true, signed 64-bit integers, doubles, UTF-8 strings and a JSON fallback
for nested values or large unsigned integers. Numbers and lengths use
big-endian byte order. The Java reader still builds Gson positional rows
for the existing PDI conversion and date handling code.

FTB1 omits four unused row fields before transmission. The other two
readers skip those fields in Java. The measured gain therefore includes
both encoding and field selection. Missing cells and explicit nulls both
map to PDI null. This projection is specific to the PDI benchmark.

### Verification and reproduction

Separate passes over all twelve typed customer fields in order produced
the same SHA-256 for all three transports
(`AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE=`).
The harness also compares the small contract fixture with JSON for normal
and failed dispatch and checks truncated frames, width mismatches, unknown
tags and oversized frames.

Create `target/customers-500.json` with the phase 10 commands above. Run
the following from the repository root. The `-Typed` switch enables
prefetch automatically and builds an isolated benchmark plugin.

```powershell
.\scripts\pdi\transport.ps1 -Csv docs/customers.csv -Config target/customers-500.json -Typed -Rounds 3
```

## Phase 12 ? Parallel validation

This experiment changes only the number of validation threads in the
phase 11 FTB1 prototype. PDI 8.3 and Java 8 processed 2,000,000 customer
records per run with prefetch, 500 rows per block, no business rules and
a Dummy destination. Each mode ran in a fresh JVM, once in each position
across three rounds. The baseline is the single-threaded validator measured
in these rounds. The CSV reader runs separately in all modes.

| Validation threads | Round 1 (s) | Round 2 (s) | Round 3 (s) | Median (s) | Rows/s | Throughput change |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 8.470 | 8.498 | 8.536 | 8.498 | 235,349 | baseline |
| 2 | 9.780 | 9.075 | 7.818 | 9.075 | 220,386 | -6.36% |
| 4 | 8.589 | 8.524 | 9.268 | 8.589 | 232,856 | -1.06% |

Rows/s = 2,000,000 / median seconds. Throughput change = 100 times
(8.498 / median seconds - 1). Two threads produced the fastest individual
run (255,820 rows/s) and the widest range. No median reached 250,000 rows/s.
Keep one validator for this workload. Three rounds cannot establish a
small performance difference reliably. Retest with the intended schema,
rules and batch size before choosing more threads.

### Implementation and checks

The calling thread validates the first contiguous range. Up to three
persistent helpers validate the remaining ranges. Only one CSV block is
split at a time. Each helper has one job slot and one result slot.
The engine merges ranges in source order before applying its existing
action grouping and report sampling. This preserves order within each
action group. Dispatch concurrency and the single-block CSV prefetch
remain independent. Each helper holds a copy of the validation configuration.
Peak memory and database throughput were not measured.

Separate verification runs hashed the twelve typed customer fields in
order. All three modes matched SHA-256 (Base64)
`AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE=`.
Rust tests compare mixed actions, validation errors, explicit rejections,
reordered headers and a short final block across one through four threads.
Java tests compare normal and failed dispatch against the JSON reader.

### Reproduce on Windows

Prepare `target/customers-500.json` as in phase 10. From the repository root run

```powershell
.\scripts\pdi\transport.ps1 -Csv docs/customers.csv -Config target/customers-500.json -ValidationThreads -Rounds 3
```

The switch selects FTB1 with prefetch and rotates one, two and four
validation threads. Detailed Rust profiling currently requires one
validator. The benchmark builds an isolated plugin and leaves Spoon unchanged.

## Phase 13 ? Direct Java rows

Both paths used the same FTB1 worker, one validation thread, prefetch and
500-row blocks. Each fresh Java 8 JVM ran a PDI 8.3 transformation with
2,000,000 customer records and a Dummy destination. The first mode alternated
across four rounds. Hash verification ran separately.

| FTB1 decoder | Round 1 (s) | Round 2 (s) | Round 3 (s) | Round 4 (s) | Median (s) | Rows/s |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Gson positional rows | 14.453 | 8.362 | 8.006 | 7.822 | 8.184 | 244,379 |
| Direct Java arrays | 10.536 | 7.997 | 7.970 | 8.022 | 8.0095 | 249,703 |

The median is the mean of the two middle times after sorting. Throughput
equals 2,000,000 divided by the median seconds. Direct arrays improved
median throughput by 2.18% and saved 174.5 ms. Both first runs were
unusually slow and are included. Direct arrays won three rounds, while
Gson recorded the fastest individual time. The direct median fell just
short of 250,000 rows/s. Four rounds give limited evidence of a stable
gain. This test did not measure allocation rates, garbage collection,
peak memory or database throughput.

### Implementation and verification

The benchmark decoder fills one Object[] per row with Java values and
five metadata fields. It validates the entire frame before dispatch,
retains at most one decoded batch and uses the shared strict date parser.
Gson still handles control messages and complex JSON values. The normal
plugin continues to use the positional JSON transport.

Both paths produced SHA-256 (Base64)
`AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE=`
for the twelve typed customer fields in order. A separate test checks
the metadata fields, valid and invalid leap days, nullable dates, Unicode,
numeric and boolean values, JSON, vectors, cancellation and a corrupt final
row. The packaged plugin also passed the date, integration and dialog tests.

### Reproduce on Windows

Prepare `target/customers-500.json` using the phase 10 instructions.
The following command builds an isolated plugin and enables prefetch.

```powershell
.\scripts\pdi\transport.ps1 -Csv docs/customers.csv -Config target/customers-500.json -DirectRows -Rounds 4
```

## Phase 14 — Packaged plugin and native CSV input

The same Java 8 and PDI 8.3 installation ran three two-step transformations
on Windows x64. Each read the same 2,000,000 customers and ended at Dummy.
The comparison used the packaged plugin with its standard worker, one
validation thread, 500-row batches, prefetch on and profiling off. Each
Ferron run confirmed 4,000 batches without rejections. Native CsvInput
used UTF-8, a header, a 50,000-byte buffer, quoted fields, possible embedded
newlines, eager conversion, an integer index and a yyyy-MM-dd date. It
does not apply Ferron business rules or emit the five diagnostic fields.

Each run started a fresh JVM with a 2 GiB heap limit. The modes rotated
through all three positions, running one at a time. Timing starts before
transformation preparation and ends when the steps finish. It excludes
JVM startup, Kettle initialization and the separate verification runs.

| Input | Round 1 (s) | Round 2 (s) | Round 3 (s) | Median (s) | Rows/s |
| --- | ---: | ---: | ---: | ---: | ---: |
| Ferron JSON | 12.577 | 10.200 | 11.098 | 11.098 | 180,213 |
| Ferron FTB1 | 8.472 | 8.199 | 8.250 | 8.250 | 242,424 |
| Pentaho CSV File Input | 7.932 | 7.749 | 7.674 | 7.749 | 258,098 |

Rows/s = 2,000,000 / median seconds. FTB1 saved 2.848 seconds per run
at the median (25.66% less time, 34.52% higher throughput than JSON).
Its throughput was 6.07% below native CSV File Input. This comparison
covers input and delivery to Dummy. Database writes were excluded.

### Peak working set

| Input | Java peaks by round (MiB) | Java median (MiB) | Worker peaks by round (MiB) | Worker median (MiB) |
| --- | --- | ---: | --- | ---: |
| Ferron JSON | 280.0, 367.1, 198.8 | 280.0 | 5.6, 5.2, 5.4 | 5.4 |
| Ferron FTB1 | 737.7, 288.6, 300.0 | 300.0 | 5.4, 5.4, 5.4 | 5.4 |
| Pentaho CSV File Input | 463.8, 459.6, 462.3 | 462.3 | n/a | n/a |

The harness polls the Windows peak working set of each process every
200 ms. These values include runtime memory and differ from live heap
usage. The Java and worker peaks may occur at different times. The FTB1
peak of 737.7 MiB in round one is included. These three runs do not
establish a memory saving for FTB1.

### Verification and reproduction

All three verification passes produced SHA-256 (Base64)
`AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE=` over the twelve typed
customer fields in row order. The plugin tests separately cover metadata,
invalid dates, strict mode, cancellation, worker errors, legacy XML and
dialog settings saved to a repository.

Use the customer fixture and date schema from the previous phases. The
script sets both chunk sizes in a temporary copy, builds an isolated
two-step flow and exports results under `target/chunks-<id>/results.csv`.

```powershell
.\pentaho\build.ps1 -Test -TestDialog
.\scripts\pdi\chunks.ps1 -Csv docs\customers.csv -Config docs\customers-date.json -Sizes 500 -CompareInputs -Rounds 3 -VerifySize 500
```

## Phase 15 — Memory and garbage collection

The phase 14 and 15 builds used the same Rust executable. Each date column
still caches at most 2,048 successful conversions. The new lookup checks
up to eight adjacent slots before replacing an entry, reducing repeated
strict parsing when dates collide. Each row still receives a distinct Date.
FTB1 releases each array reference as the batch drains. A buffer over 1 MiB
is replaced when a later frame needs less than one quarter of its capacity.
The 64 MiB frame limit is unchanged.

### Before and after at 256 MiB

Each row summarizes two timed runs with 2,000,000 customers, Java 8,
PDI 8.3 and Dummy. Ferron used 500 rows per batch, prefetch and one
validator. The phase 14 plugin was measured again with the same harness
and heap limit. The original phase 14 timings used a different heap limit.
Columns after the two times are arithmetic means across the two runs.

| Input | Run 1 (s) | Run 2 (s) | Allocated (MiB) | Java peak (MiB) | Rust peak (MiB) | Collections | GC (ms) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| JSON, phase 14 | 9.977 | 11.256 | 3,633.65 | 165.50 | 5.45 | 94.5 | 96 |
| JSON, phase 15 | 10.456 | 9.956 | 3,428.50 | 152.30 | 5.45 | 83.5 | 88 |
| FTB1, phase 14 | 8.855 | 8.921 | 3,206.95 | 165.05 | 5.40 | 73.5 | 88.5 |
| FTB1, phase 15 | 8.178 | 7.519 | 2,988.20 | 150.35 | 5.50 | 72 | 83 |
| CSV File Input, phase 15 session | 7.909 | 8.285 | 4,441.45 | 154.35 | n/a | 90 | 85.5 |

FTB1 reduced cumulative producer allocation by 6.82% and mean Java peak
working set by 8.91%. The corresponding JSON reductions were 5.65% and
7.98%. FTB1 averaged 7.8485 s (254,826 rows/s using the mean time).
Native CSV File Input won one of the two rounds. The small sample and
instrumentation limit conclusions about relative speed. Database writes
and the Spoon UI are outside this measurement.

### Heap and batch size sensitivity

Each row below is one additional timed run of the updated plugin or native
input. The heap limit applies to the isolated benchmark JVM only.

| Input | Heap limit (MiB) | Batch rows | Seconds | Allocated (MiB) | Java peak (MiB) | Rust peak (MiB) | Collections | GC (ms) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| JSON | 512 | 500 | 10.772 | 3,428.1 | 186.0 | 5.7 | 56 | 71 |
| FTB1 | 512 | 500 | 7.769 | 2,988.3 | 221.9 | 5.5 | 33 | 50 |
| CSV File Input | 512 | n/a | 8.420 | 4,450.4 | 231.1 | n/a | 44 | 76 |
| FTB1 | 256 | 250 | 8.381 | 3,009.2 | 152.9 | 4.9 | 74 | 78 |
| FTB1 | 256 | 2,000 | 9.910 | 2,977.6 | 154.7 | 10.2 | 70 | 88 |

Use 500 rows as a starting point for this fixture. At 512 MiB FTB1
performed fewer collections but used more resident memory. A transformation
with database steps, multiple inputs or wider records needs its own sizing.

### Reading the counters

- Allocated is the cumulative Java allocation on the input thread between
  the first and last row callbacks, measured by ThreadMXBean. It excludes
  initial batch preparation, other threads and Rust. Reclaimed memory can
  be reused, so the total can exceed the heap limit many times over.
- Java and Rust peaks are Windows process peak working sets polled every
  200 ms. They include runtime memory and can occur at different times.
- Collections and GC time are JVM-wide changes in the sums of the collector
  MXBean counters during the transformation. GC time is approximate and
  cannot be interpreted as an exact application pause duration.
- Verification runs disable the allocation listener. Both Ferron modes and
  native CSV File Input matched the phase 14 SHA-256 over all twelve typed
  fields in order. FTB1 also matched at 2,000 rows per batch.

### Reproduce on Windows

Use a Java 8 JDK with thread allocation counters. Add `-PluginDir` pointing
to an extracted phase 14 ferron-input folder to repeat the baseline.
The script saves results in `target/chunks-<id>/results.csv`.

```powershell
.\pentaho\build.ps1 -Test -TestDialog
$fixture = @{Csv='docs/customers.csv'; Config='docs/customers-date.json'; Memory=$true}
.\scripts\pdi\chunks.ps1 @fixture -Sizes 500 -CompareInputs -HeapMiB 256 -Rounds 2 -VerifySize 500
.\scripts\pdi\chunks.ps1 @fixture -Sizes 500 -CompareInputs -HeapMiB 512
.\scripts\pdi\chunks.ps1 @fixture -Sizes 250,2000 -Binary -Prefetch -HeapMiB 256 -VerifySize 2000
```

## Phase 16 — PostgreSQL writes

Each run processed 2,000,000 customer records with PDI 8.3.0.0-371,
Java 8, a 512 MiB JVM heap limit, pgJDBC 42.2.5 and PostgreSQL 17.11
on Windows. Ferron read 500 rows per batch with FTB1, prefetch and strict
validation. The output wrote the same twelve typed fields to a fresh
logged table with a primary key on source_index. The five diagnostic
fields stayed in PDI. Neither the original customer table nor its
connection settings were used.

The elapsed time runs from Trans.execute through waitUntilFinished,
including input, validation, transfer, writes and completion of the
output step. Database setup, JVM startup and verification queries are
outside the timer. Rows/s equals 2,000,000 divided by elapsed seconds.

### Initial screen

| PDI output | JDBC rewrite | Commit rows | Seconds | Rows/s |
| --- | --- | ---: | ---: | ---: |
| Table Output | Off | 1,000 | 50.651 | 39,486 |
| Table Output | Off | 10,000 | 56.155 | 35,616 |
| Table Output | On | 1,000 | 41.264 | 48,468 |
| Table Output | On | 10,000 | 34.148 | 58,569 |
| PostgreSQL Bulk Loader | n/a | One COPY | 64.285 | 31,111 |
| User Defined Java Class with buffered COPY | n/a | One transaction | 32.000 | 62,500 |

These are individual observations. The first five methods ran on one
isolated cluster and buffered COPY ran on a second fresh cluster.
The 10,000-row batch with rewrite saved 32.58% of elapsed time against
the 1,000-row baseline without rewrite. Increasing the commit interval
alone did not improve this load. Database cache, checkpoints, other
machine activity and run order can affect these results.

### Confirmation runs

A separate cluster ran the two fastest candidates in A, B, B, A order.
Each run used a new table. The following means exclude the initial screen.

| Method | First run (s) | Second run (s) | Mean (s) | Rows/s at mean time |
| --- | ---: | ---: | ---: | ---: |
| A. Table Output with rewrite and 10,000-row commits | 36.504 | 34.056 | 35.280 | 56,689 |
| B. Buffered COPY | 34.592 | 29.886 | 32.239 | 62,037 |

Buffered COPY took 8.62% less time on average in these two pairs.
Choose Table Output for a standard PDI step with incremental commits.
Choose buffered COPY for a single transaction on this customer schema.
The results cover a local server, a fresh table and one index. Remote
connections, existing rows, triggers and extra indexes can change the ranking.

### Correctness and failure behavior

The harness streamed all stored rows back through JDBC ordered by
source_index and checked their count. It serialized the index and date as
64-bit values and the other ten fields with DataOutputStream.writeUTF,
matching the previous input-only checks. All full loads produced the
same SHA-256 (Base64) as the CSV reader
`AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE=`.
The digest depends on the JVM time zone because dates use local midnight.

Buffered COPY sends UTF-8 CSV to PostgreSQL at row boundaries once the
buffer reaches 131,072 Java characters. It checks the COPY row count
before committing. A duplicate primary key and an invalid date on the
last of 4,001 input records each caused a failed transformation with
zero rows stored. These checks apply to the buffered template. Table
Output can leave earlier commits in place when a later batch fails.

### Reproduce on Windows

The [templates and Spanish guide](example/postgres/README.md) include
a small fixture. Build the plugin first. The script uses PostgreSQL 17
binaries, initializes a disposable cluster under target, binds only to
loopback on a temporary port and generates a random password. Each
mode gets a new table and JVM. The script stops the cluster and removes
its data directory after shutdown. The logs remain under target.
Allow several GiB of free space for full runs. Use the same source
file and JVM time zone for the reference digest.

```powershell
.\pentaho\build.ps1 -Test -TestDialog
.\scripts\pdi\postgres.ps1 -Csv pentaho\example\postgres\customers-demo.csv -Rows 3 -Smoke
$fixture = @{Csv='docs/customers.csv'; ExpectedDigest='AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='}
.\scripts\pdi\postgres.ps1 @fixture
.\scripts\pdi\postgres.ps1 @fixture -Finalists
```

## Spoon comparison with PostgreSQL

These are **single observed runs**, reported from Spoon screenshots for
2,000,000 customer rows. Both transformations used a reader, Valid rows and
Table output. See the [three paired rounds](#results-from-three-paired-rounds) below for the controlled comparison.

| Spoon metric | Native CSV file input | Ferron CSV Input | Difference for Ferron |
| --- | ---: | ---: | ---: |
| Execute a transformation (ms) | 76,604 | 53,843 | 22,761 ms less (29.71%) |
| Reader step (rows/s) | 26,163 | 37,238 | +42.33% |
| Valid rows (rows/s) | 26,147 | 37,210 | +11,063 |
| Table output (rows/s) | 26,125 | 37,176 | +11,051 (+42.30%) |
| PostgreSQL connection (ms) | 42 | 39 | 3 ms less |
| Table output rows | 2,000,000 | 2,000,000 | 0 |
| Rejected rows / errors | 0 / 0 | 0 / 0 | 0 / 0 |

```text
Elapsed seconds (lower is better)
Native  ##############################  76.604
Ferron  #####################           53.843

Table output rows/s (higher is better)
Native  #####################           26,125
Ferron  ##############################  37,176
```

Time saved (%) = 100 ? (native ms ? Ferron ms) / native ms.
Throughput gain (%) = 100 ? (Ferron rows/s ? native rows/s) / native rows/s.
Elapsed time comes from **Metrics ? Execute a transformation**. Rates are
Spoon's **Step Metrics ? Speed** for each step. The steps run concurrently
and downstream work can stall the reader. These rates describe the full
pipeline under load. They do not isolate CSV parsing or database performance.

The earlier runs took 72,181 ms for Ferron and 71,027 ms for native CSV
(27,728 and 28,223 Table output rows/s respectively). Keep them separate
from the new trials. The saved FerronColumnas template enables pgJDBC
`reWriteBatchedInserts`. The original native KTR and the earlier local
Ferron copy omit the option. The screenshots do not establish which JDBC
settings were active. The observed gap cannot be attributed to Ferron alone.

### Results from three paired rounds

The native CSV pipeline finished first in all three rounds. Its median
elapsed time was 52.672 s versus 58.129 s for Ferron.
Relative to native CSV, Ferron took 10.36% longer and its median
Table output rate was 9.39% lower. These measurements cover the full
transformation including PostgreSQL. Three runs per reader give limited
evidence about other workloads or the cost of parsing alone.

| Round | First reader | Native (s) | Ferron (s) | Extra time for Ferron (s) | Native output (rows/s) | Ferron output (rows/s) |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 1 | Ferron | 52.447 | 53.338 | 0.891 | 38,169 | 37,529 |
| 2 | Native | 56.940 | 58.698 | 1.758 | 35,223 | 34,171 |
| 3 | Ferron | 52.672 | 58.129 | 5.457 | 38,003 | 34,433 |

The difference between the two medians was 5.457 s. The median of the three
within-round differences was 1.758 s. The latter keeps each pair together.

| Statistic | Native (s) | Ferron (s) | Native output (rows/s) | Ferron output (rows/s) |
| --- | ---: | ---: | ---: | ---: |
| Minimum | 52.447 | 53.338 | 35,223 | 34,171 |
| Median | 52.672 | 58.129 | 38,003 | 34,433 |
| Mean | 54.020 | 56.722 | 37,132 | 35,378 |
| Maximum | 56.940 | 58.698 | 38,169 | 37,529 |

```text
Median elapsed time in seconds (lower is better)
Native  ###################################      52.672
Ferron  #######################################  58.129

Median Table output in rows/s (higher is better)
Native  ######################################   38,003
Ferron  ##################################       34,433
```

Spoon reported 2,000,000 output rows, zero rejects and zero errors in
each run. Independent PostgreSQL counts and unique IDs were unavailable.
Their fields remain blank in the [six measurements](../docs/benchmark/results.csv).
The earlier single-run comparison used different or unconfirmed settings
and is excluded from these statistics.

### FTB1 with and without prefetch

Two additional [binary transport runs](../docs/benchmark/transport-results.csv)
used the same 2,000,000-row PostgreSQL workload. The operator confirmed both
settings. These observations are separate from the three paired rounds above.

| FTB1 prefetch | Elapsed (s) | Reader (rows/s) | Table output (rows/s) | Rejected | Errors |
| --- | ---: | ---: | ---: | ---: | ---: |
| On | 58.646 | 34,174 | 34,130 | 0 | 0 |
| Off | 58.583 | 34,218 | 34,168 | 0 | 0 |

Both runs reported 2,000,000 output rows. With prefetch off, the transformation
finished 63 ms earlier (0.11%) and Table output reported 38 more rows/s.
One run per setting cannot establish a repeatable speed advantage or isolate
the time spent on transport.

### PostgreSQL batch insert with 650-row FTB1 chunks
Ferron finished first in all three [Spoon rounds](../docs/benchmark/transport-results.csv).
Its median elapsed time was 4.99% lower and its median Table output
rate was 5.25% higher than native CSV. Each run reported 2,000,000
output rows, zero rejects and zero errors. Independent database counts
were unavailable.

| Round | Ferron (s) | Native (s) | Time saved (s) | Ferron output rows/s | Native output rows/s |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1 | 48.564 | 54.367 | 5.803 | 41,222 | 36,817 |
| 2 | 51.653 | 72.710 | 21.057 | 38,751 | 27,524 |
| 3 | 53.405 | 53.946 | 0.541 | 37,478 | 37,106 |
| Median | 51.653 | 54.367 | 5.803 | 38,751 | 36,817 |
| Mean | 51.207 | 60.341 | 9.134 | 39,150 | 33,816 |

The difference between median times was 2.714 s. The median of the
three paired savings was 5.803 s. The 72.710 s native run raised its mean
well above its median. All runs were retained. The screenshots do not
identify the cause of the slowdown.

#### Second PostgreSQL round

Native CSV took 18.343 s longer than in round one while connection time
increased by only 1 ms. Ferron finished 21.057 s earlier in this pair.

#### Third Ferron run with PostgreSQL

| Reader | Reader rows/s | Valid rows/s | Table output rows/s | Connection (ms) |
| --- | ---: | ---: | ---: | ---: |
| Ferron | 37,533 | 37,501 | 37,478 | 38 |
| Native CSV | 37,168 | 37,138 | 37,106 | 40 |

The saved KTR enables prefetch and JDBC batching with a commit size of
1,000. The operator confirmed FTB1 and 650-row chunks for the first Ferron
run. These settings were assumed unchanged in rounds two and three.
Runtime prefetch was unconfirmed. This series excludes the earlier
transport checks and JSON trials. The timings cover the whole pipeline
and cannot isolate the effect of the reader.

### Controlled trials in Spoon

1. Use the [benchmark folder](../docs/benchmark/) and the same
   `docs/customers.csv` on the same machine. The portable files read
   `FERRON_PG_HOST`, `FERRON_PG_PORT`, `FERRON_PG_DATABASE`,
   `FERRON_PG_USER` and `FERRON_PG_PASSWORD`. Local copies prepared under
   `target/pentaho/local/benchmark/` use the existing local connection.
   Keep those files private and outside version control.
2. In a test schema with an existing `customers` table, run
   [00-Setup](../docs/benchmark/00-Setup.ktr) **once**. It creates an empty
   `ferron_bench_customers` using `LIKE customers INCLUDING INDEXES`.
   Setup deliberately fails if the name exists. Check ownership and schema
   before reusing an existing benchmark table. It copies columns and indexes,
   without reproducing triggers or foreign keys.
3. **Each reader run truncates ferron_bench_customers before inserting.**
   Reserve that table for these tests. Use the same search path throughout.
   Both use UTF-8 input with headers, the same 12 mapped columns, one copy
   per step, a 1,000-row rowset, batch inserts, commit size 1,000, and
   `reWriteBatchedInserts=true`. Ferron uses positional JSON, prefetch,
   500-row chunks and profiling off. Native CSV uses eager conversion.
4. Warm up [01-Ferron](../docs/benchmark/01-Ferron.ktr) and
   [02-Native](../docs/benchmark/02-Native.ktr) once each. Exclude warm-ups.
   Keep Spoon, logging, JVM, JDBC driver and database load stable. Run one
   transformation at a time. Alternate the starting reader between rounds.
5. Fill in a fresh copy of the [run sheet](../docs/benchmark/results.csv) before starting
   the next run. Record the exact elapsed milliseconds, both step rates,
   rows written, rejects and errors. Verify the destination after each run.

```sql
SELECT count(*) AS rows_loaded, count(DISTINCT customer_id) AS unique_ids
FROM ferron_bench_customers;
```

| Round | First | Second |
| --- | --- | --- |
| 1 | Ferron | Native |
| 2 | Native | Ferron |
| 3 | Ferron | Native |

Expect 2,000,000 rows and unique IDs, zero rejects and zero errors.
Investigate any mismatch and repeat that pair. Compare the median elapsed
time and median Table output rate for each reader using the formulas above.
Report the min and max alongside each median to show variation.

## Spoon input runs without PostgreSQL

The [input-only measurements](../docs/benchmark/input-only-results.csv) cover
the reader and Valid rows with the hop to Table output disabled. Elapsed
time comes from Spoon Metrics. Rates come from Step Metrics.

| Reader | Prefetch | Elapsed (s) | Reader rows/s | Valid rows/s | Rows | Rejected | Errors |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Ferron JSON | On | 11.149 | 180,603 | 180,099 | 2,000,000 | 0 | 0 |
| Ferron FTB1 | On | 8.005 | 251,098 | 250,094 | 2,000,000 | 0 | 0 |
| Ferron FTB1 | Off | 11.784 | 170,271 | 169,794 | 2,000,000 | 0 | 0 |
| Native CSV file input | N/A | 7.872 | 255,428 | 254,582 | 2,000,000 | 0 | 0 |

In the original four runs, native CSV finished first. Ferron FTB1 with prefetch took 133 ms longer
(1.69% relative to native) and read 4,330 fewer rows/s (1.70% below native).
The native input counter showed 2,000,001 including the header. Both
readers delivered 2,000,000 data rows to Valid rows.

```text
Reader throughput (rows/s)
Native CSV          ##############################  255,428
FTB1 prefetch on    #############################   251,098
JSON prefetch on    #####################           180,603
FTB1 prefetch off   ####################            170,271
```

With prefetch enabled, FTB1 finished 3.144 s sooner than JSON (28.20% less
elapsed time). Reader throughput was 39.03% higher. Within FTB1, enabling prefetch reduced elapsed
time by 3.779 s (32.07%) and increased reader throughput by 47.47% relative
to the run with prefetch off. Each configuration ran once, so the results
describe these runs only.

### FTB1 batch size follow-up

With prefetch enabled and Table output disabled, a 650-row batch produced
the fastest observed run. The original Ferron rows use the benchmark
template's 500-row setting as the assumed baseline. Spoon screenshots
do not display batch size.

| Configuration | Elapsed (s) | Reader rows/s | Valid rows/s | Rows | Rejected | Errors |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| FTB1, 650 rows | 6.959 | 288,475 | 287,563 | 2,000,000 | 0 | 0 |
| FTB1, 900 rows | 6.961 | 288,392 | 287,398 | 2,000,000 | 0 | 0 |
| FTB1, 700 rows | 7.005 | 286,615 | 285,633 | 2,000,000 | 0 | 0 |
| FTB1, 600 rows | 7.112 | 282,207 | 281,334 | 2,000,000 | 0 | 0 |
| FTB1, 550 rows | 7.238 | 277,431 | 276,434 | 2,000,000 | 0 | 0 |
| FTB1, 350 rows | 7.382 | 271,739 | 271,039 | 2,000,000 | 0 | 0 |
| FTB1, 950 rows | 7.513 | 267,415 | 266,312 | 2,000,000 | 0 | 0 |
| FTB1, 850 rows | 7.558 | 265,851 | 264,690 | 2,000,000 | 0 | 0 |
| FTB1, 300 rows | 7.611 | 263,713 | 262,916 | 2,000,000 | 0 | 0 |
| Native CSV | 7.872 | 255,428 | 254,582 | 2,000,000 | 0 | 0 |
| FTB1, 500 rows | 8.005 | 251,098 | 250,094 | 2,000,000 | 0 | 0 |
| FTB1, 250 rows | 8.047 | 249,283 | 248,663 | 2,000,000 | 0 | 0 |
| FTB1, 375 rows | 8.098 | 247,831 | 247,066 | 2,000,000 | 0 | 0 |
| FTB1, 750 rows | 8.140 | 246,761 | 245,851 | 2,000,000 | 0 | 0 |
| FTB1, 800 rows | 8.280 | 242,542 | 241,663 | 2,000,000 | 0 | 0 |
| FTB1, 200 rows | 8.371 | 239,722 | 238,977 | 2,000,000 | 0 | 0 |
| FTB1, 100 rows | 9.431 | 212,743 | 212,156 | 2,000,000 | 0 | 0 |
| FTB1, 1,000 rows | 9.734 | 206,249 | 205,550 | 2,000,000 | 0 | 0 |

The 1,000-row run was the slowest of the 17 batch sizes tested.
It took 2.221 s longer than the 950-row run and 2.775 s longer than
the 650-row run. Reader throughput was 22.87% below 950, 28.50% below
650 and 19.25% below native CSV. Repeat the 1,000-row run alongside
650 and 900 to check whether the slowdown persists.

The 950-row run took 552 ms longer than the 900-row run and finished
359 ms sooner than native CSV. Reader throughput was 7.27% below the
900-row result and 4.69% above native CSV.

The 900-row run finished just 2 ms behind the 650-row run, with a
difference of 83 reader rows/s (0.03%). One run per size cannot establish
a reliable winner. Compared with native CSV, 900 rows per batch reduced
elapsed time by 911 ms (11.57%) and increased reader throughput by 12.91%.

The 850-row run finished 722 ms sooner than the 800-row run and 314 ms
sooner than native CSV. Reader throughput was 9.61% above 800 and
4.08% above native CSV, but 7.84% below the 650-row result.

The 800-row run took 140 ms longer than the 750-row run and 1.321 s
longer than the 650-row run. Reader throughput was 1.71% below 750,
15.92% below 650 and 5.04% below native CSV.

The 750-row run took 1.135 s longer than the 700-row run and 1.181 s
longer than the 650-row run. Reader throughput was 13.91% below 700,
14.46% below 650 and 3.39% below native CSV. A repeat run is
needed to assess whether this drop persists.

The 700-row run took 46 ms longer than the 650-row run (0.66%)
and finished 867 ms sooner than native CSV (11.01%). Reader throughput
was 0.64% below the 650-row result and 12.21% above native CSV.
Repeat both batch sizes before treating the small gap as reproducible.

The 650-row run finished 153 ms sooner than the 600-row run (2.15%)
and 913 ms sooner than native CSV (11.60%). Reader throughput was
2.22% higher than at 600 rows and 12.94% higher than native CSV.

The 600-row run finished 126 ms sooner than the 550-row run (1.74%)
and 760 ms sooner than native CSV (9.65%). Reader throughput was
1.72% higher than at 550 rows and 10.48% higher than native CSV.

The 550-row run finished 144 ms sooner than the 350-row run (1.95%)
and 634 ms sooner than native CSV (8.05%). Reader throughput was
2.09% higher than at 350 rows and 8.61% higher than native CSV.

The 375-row run took 716 ms longer than the 350-row run (9.70%)
and 226 ms longer than native CSV. Reader throughput was 8.80% below
the 350-row result and 2.97% below native CSV.

At 250 rows per batch, elapsed time fell by 324 ms relative to 200 rows
and reader throughput rose by 3.99%. The 300-row run was 436 ms faster.

Moving from 100 to 200 rows per batch reduced elapsed time by 1.060 s
(11.24%) and increased reader throughput by 12.68%. The 200-row run
took 0.989 s longer than the 350-row run. FTB1 and prefetch are assumed
unchanged for the 100-, 200-, 250-, 375-, 550-, 600-, 650-, 700-, 750-, 800-, 850-, 900-, 950- and 1,000-row runs based on the test sequence.

The 350-row run took 229 ms less than the 300-row run (3.01%) and
490 ms less than native CSV (6.22%). Reader throughput was 3.04% higher
than at 300 rows and 6.39% higher than native CSV.

At 300 rows compared with 500, elapsed time fell by 394 ms (4.92%)
and reader throughput rose by 5.02%. Compared with native CSV, the 300-row
run finished 261 ms sooner (3.32%) and read 3.24% more rows per second.
Repeat the leading configurations and native CSV in alternating order before choosing a
default batch size. Each configuration has only one observation.

## Repeated input benchmark in a fresh JVM

Three timed rounds per configuration, using Pentaho 8.3 and Java 8 with
a 2 GiB maximum heap. Each run read the same 2,000,000 customer rows into
Valid rows without a database connection. Ferron used FTB1 with prefetch,
profiling off and a fixed 50,000-row CSV read limit. Only the dispatch
batch size changed between Ferron configurations.

| Reader / batch | Round 1 (ms) | Round 2 (ms) | Round 3 (ms) | Median (ms) | Median rows/s | Rate vs native |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Native CSV | 7,764 | 7,668 | 7,728 | 7,728 | 258,799 | +0.00% |
| 650 | 8,326 | 7,654 | 7,300 | 7,654 | 261,301 | +0.97% |
| 700 | 8,227 | 7,924 | 7,632 | 7,924 | 252,398 | -2.47% |
| 900 | 7,829 | 7,586 | 7,814 | 7,814 | 255,951 | -1.10% |
| 1000 | 10,734 | 10,121 | 9,518 | 10,121 | 197,609 | -23.64% |

Ferron at 650 had the lowest median, 74 ms ahead of native CSV, but also
varied by 1,026 ms across runs. Native CSV varied by 96 ms. These runs
do not establish a consistent advantage for 650. The 1,000-row batch
was slowest in all three rounds.

Rates use 2,000,000,000 divided by elapsed milliseconds, from transformation
preparation through completion. JVM startup and Kettle initialization are
excluded. Each trial used a fresh process, so JVM optimizations from previous
runs did not carry over. Keep these rates separate from Spoon step speeds.

Five untimed verification runs produced the same SHA-256 digest over the
12 ordered, typed fields. All timed runs delivered 2,000,000 rows with zero
transformation errors. Ferron reported zero rejects. Three observations
per configuration are exploratory.

Run [input_sweep.py](../scripts/pdi/input_sweep.py) from the repository root
using Python 3 on Windows with JAVA_HOME pointing to the JDK and PDI_HOME
pointing to the Pentaho installation containing Ferron. The script prints
the output directory. See [raw timings and execution order](../docs/benchmark/input-sweep.csv).

## Phase 20 - Pentaho 8.3 after the Rust optimizations

Java 8 ran the installed Windows plugin through the PDI engine with a
2 GiB heap limit. Each transformation read 2,000,000 rows from the same
local customers.csv. Ferron used FTB1, prefetch and batches of 650.
The reference was PDI's native CSV file input. Each scenario used three
timed pairs, alternating the first reader. Elapsed time covers the
transformation, excluding JVM startup and post-run checks.

| Scenario | Ferron median (ms) | Native median (ms) | Ferron time vs native | Ferron rows/s | Native rows/s | Ferron wins |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| [input](../docs/benchmark/phase20-input.csv) | 6,785 | 7,755 | -12.51% | 294,768 | 257,898 | 3/3 |
| [postgres](../docs/benchmark/phase20-postgres.csv) | 53,758 | 56,840 | -5.42% | 37,204 | 35,186 | 2/3 |

Rates use 2,000,000 divided by median elapsed seconds. Negative time
changes mean Ferron took less time. These are local observations with
three pairs per scenario. Database timings include JDBC and PostgreSQL.

The [input sweep](../scripts/pdi/input_sweep.py) used the native and
650-row cases only, with a separate JVM per run. A verification pass
before timing produced matching SHA-256 digests over all twelve typed
fields in row order.

The [PostgreSQL runner](../scripts/pdi/Phase20Bench.java) ran both
transformations in one JVM. Round zero warmed up both readers and is
excluded from medians. Table output used JDBC batches and a commit
size of 1,000. The runner created a uniquely named table from
public.ferron_bench_customers including indexes. It cleared only the
generated table between loads and dropped it after the series.
Every load produced 2,000,000 rows and the same order-independent
sum of PostgreSQL row hashes. This aggregate is a consistency check,
and cannot prove exact equality. PDI reported a missing relative
log4j.xml at startup. Transformation logs and counters remained available.

### Reproduction

Use a local PostgreSQL connection configured through the five
FERRON_PG variables in kettle.properties. The account needs permission
to create and drop its own table in public. Run from the project root
with Java 8, Pentaho 8.3, the installed plugin and docs/customers.csv.

```powershell
py -3 scripts/pdi/input_sweep.py --phase20
$dir = (New-Item -ItemType Directory -Path "target/p20-$([guid]::NewGuid())").FullName
$cp = "$dir;C:\data-integration\lib\*;C:\data-integration\libswt\win64\*"
& "$env:JAVA_HOME\bin\javac.exe" -encoding UTF-8 -cp $cp -d $dir scripts/pdi/Phase20Bench.java
& "$env:JAVA_HOME\bin\java.exe" -Xmx2048m "-DKETTLE_PLUGIN_BASE_FOLDERS=C:\data-integration\plugins" -cp $cp Phase20Bench $dir
```

## Phase 21 - PostgreSQL write paths

[Raw results](../docs/benchmark/phase21-postgres.csv) cover three rounds
of two million customer rows per writer on PostgreSQL 17, PDI 8.3 and
Java 8. Each writer ran once in each position with a fresh JVM (2 GiB
heap limit) and an empty logged table with a primary key on source_index.
The disposable loopback cluster was shared across runs. The same Ferron
worker, FTB1, prefetch, 650-row batches and 1,000-row PDI rowset were
used throughout. The JDBC variants enabled reWriteBatchedInserts.

| Writer | Round 1 (ms) | Round 2 (ms) | Round 3 (ms) | Median (ms) | Rows/s | Time vs JDBC 1,000 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| JDBC 1,000 | 37,938 | 36,964 | 36,020 | 36,964 | 54,107 | +0.00% |
| JDBC 10,000 | 50,702 | 35,522 | 36,871 | 36,871 | 54,243 | -0.25% |
| Buffered COPY | 31,541 | 32,315 | 38,173 | 32,315 | 61,891 | -12.58% |

Buffered COPY had the lowest median and won the first two rounds.
JDBC with a 1,000-row commit won round three.

The timer covers transformation execution including reading, validation
and writing. It excludes JVM startup, destination creation and readback.
Use the within-run JDBC baseline. Phase 20 used a different PostgreSQL
instance, table definition and transformation layout. Three rounds show
local variability and cannot establish a universal ranking.

All nine readbacks matched the phase 20 input SHA-256 digest across the
12 typed fields ordered by source_index. Buffered COPY uses one transaction
and flushes at row boundaries after 131,072 Java characters. Separate
duplicate-key and invalid-date fixtures each failed after processing more
than 2,000 rows and left zero stored rows. JDBC commits can persist partial
loads. Select the transaction behavior that fits the recovery procedure.

### Reproduce and export

Use the Windows prerequisites for the PostgreSQL benchmarks, freshly built plugin and the same
JVM time zone. The script creates an isolated cluster, removes its data
after shutdown, and leaves the logs and generated templates under target.
Replace the example directory below with the printed run directory.

```powershell
.\scripts\pdi\postgres.ps1 -Phase21 -Csv docs/customers.csv -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='
py -3 scripts/pdi/export_phase21.py target/ferron_RUN_ID docs/customers.csv
```

The exporter generates three standalone Spoon transformations with
distinct public.ferron_p21_* destinations and one setup script. It embeds
the absolute local CSV path and keeps PostgreSQL credentials in PDI
variables. See the [Spoon guide](example/postgres/README.md).

## Phase 22.6 - Ferron Database Output

[Raw measurements](../docs/benchmark/phase22-6-postgres.csv) cover three rotations on Windows with Java 8u202, PDI 8.3, pgJDBC 42.2.5 and an isolated PostgreSQL 17.11 cluster. Each transformation loaded 2,000,000 customers into a fresh logged table with a primary key. All runs used Ferron Input with FTB1, prefetch, chunks of 650, a 1,000-row PDI rowset and a fresh JVM limited to 2 GiB. Both JDBC writers enabled reWriteBatchedInserts. AUTO selected BULK for COPY. All writers committed every 10,000 rows.

| Writer | Round 1 (ms) | Round 2 (ms) | Round 3 (ms) | Median (ms) | Rows/s |
| --- | ---: | ---: | ---: | ---: | ---: |
| Ferron BATCH | 39,525 | 35,029 | 32,941 | 35,029 | 57,096 |
| Native Table Output | 35,826 | 39,720 | 34,734 | 35,826 | 55,825 |
| Ferron COPY | 98,302 | 97,229 | 97,922 | 97,922 | 20,424 |

Elapsed time covers transformation execution. Verification runs separately. Throughput equals 2,000,000 divided by median seconds. All nine runs matched the phase 21 SHA-256 across the 12 columns ordered by source_index. The 797 ms difference between JDBC medians is smaller than their run-to-run variation. Prefer BATCH for this workload. The phase 21 buffered writer used a single transaction. This plugin issues 200 COPY commands per run. These measurements do not isolate the reason for the slowdown.

Two separate BULK runs sent 4,001 rows each in one batch. PostgreSQL rejected a duplicate key and an invalid leap date. Both tables retained zero rows. The date test passed the date as text to reach PostgreSQL.

After Maven verification and packaging with scripts/pdi/test_output.py, build Ferron Input under target/pentaho/plugins and run the following from the repository root on Windows with the original customers.csv.

```powershell
./scripts/pdi/postgres.ps1 -Phase26 -Csv docs/customers.csv -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='
```

## Phase 22.6.1 - Continuous PostgreSQL COPY

[Raw times and verification hashes](../docs/benchmark/phase22-6-1-postgres.csv) and [COPY profiles](../docs/benchmark/phase22-6-1-profile.csv) cover three rotations with the phase 22.6 controls. Each run loads 2,000,000 rows with a fresh JVM and table. All writers receive 10,000 rows at a time. AUTO selected BULK for both COPY runs. BATCH used reWriteBatchedInserts. Durations exclude the subsequent database readback.

| Writer | Commits | Round 1 (ms) | Round 2 (ms) | Round 3 (ms) | Median (ms) | Rows/s | Time saved vs BATCH |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Continuous COPY | 1 | 20,581 | 26,067 | 24,741 | 24,741 | 80,837 | 29.0% |
| COPY every 100,000 rows | 20 | 23,346 | 25,537 | 29,064 | 25,537 | 78,318 | 26.7% |
| Ferron BATCH | 200 | 39,963 | 31,722 | 34,840 | 34,840 | 57,405 | 0% |

Throughput is 2,000,000 divided by median seconds. Continuous COPY took 74.7% less time than the historical 97,922 ms median for COPY per batch. The implementation and transaction boundaries both changed. The 796 ms difference between COPY medians is small compared with variation across runs. Choose a commit interval according to recovery needs.

### Median time inside the adapter

| COPY variant | Start (ms) | CSV and UTF-8 (ms) | Send (ms) | End COPY (ms) | Commit (ms) | Driver writes |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Continuous | 1 | 2,524 | 15,515 | 6 | 16 | 1,504 |
| Every 100,000 rows | 8 | 2,654 | 11,364 | 2,327 | 624 | 1,514 |

Each column is a separate median. Send measures time in writeToCopy, including driver and downstream waits. End COPY includes the server response. Commit includes restoring auto-commit. Input, PDI scheduling and field mapping are outside these timers. Each COPY variant sent 394,088,801 bytes per run. All nine database digests matched phase 21. Separate streams with 800-row batches and a bad final record at row 4,001 left zero rows after a duplicate key or an invalid leap date.

Use the phase 22.6 build instructions and run the following command.

```powershell
./scripts/pdi/postgres.ps1 -Phase261 -Csv docs/customers.csv -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='
```

## Phase 22.6.2 - PostgreSQL COPY buffer sweep

[Measurements and server samples](../docs/benchmark/phase22-6-2-postgres.csv) cover 15 isolated loads of 2,000,000 customers on Windows, PDI 8.3, Java 8 and PostgreSQL 17. The phase 22.6.1 continuous COPY setup used FTB1, prefetch, 650 input rows per chunk, 10,000 output rows per batch and one transaction. Each run used a fresh JVM and table. Sizes rotated across three rounds. All loads sent 394,088,801 bytes and matched the phase 21 database digest. Duplicate key and invalid date tests rolled back completely.

| KiB | Round 1 ms | Round 2 ms | Round 3 ms | Median ms | Rows/s | Writes | Median encode ms | Median send ms |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 256 | 25,630 | 30,426 | 29,792 | 29,792 | 67,132 | 1,504 | 2,664 | 20,196 |
| 512 | 28,048 | 24,499 | 27,699 | 27,699 | 72,205 | 752 | 2,585 | 15,754 |
| 1,024 | 26,998 | 25,380 | 23,318 | 25,380 | 78,802 | 376 | 2,733 | 14,169 |
| 2,048 | 24,066 | 24,650 | 25,815 | 24,650 | 81,136 | 188 | 2,607 | 14,277 |
| 4,096 | 25,935 | 30,059 | 23,494 | 25,935 | 77,116 | 94 | 2,553 | 13,971 |

Throughput equals 2,000,000 divided by median seconds. The 2 MiB setting reduced median elapsed time by 17.3% versus 256 KiB in this series. The previous 256 KiB median was 24,741 ms, close to the new 2 MiB median. Treat 2 MiB as a local tuning candidate. The 256 KiB default remains unchanged.

The benchmark sampled pg_stat_progress_copy and pg_stat_activity with a 100 ms delay on the observer connection. Of 3,605 samples during COPY, 1,755 reported no wait, 1,356 involved WAL I/O or WAL lightweight locks, 255 involved data file writes or extension, 237 reported ClientRead and 2 reported SpinDelay. These are observations of backend state, not a breakdown of JDBC send time. NoWait does not establish CPU utilization. Median cluster-wide WAL growth was 490,960,624 bytes. Median sampled peak JVM heap usage was 498,469,200 bytes and median cumulative garbage collection time was 84 ms per run. Profiling is limited to the benchmark process.

After building the plugins as in phase 22.6, run the following from the repository root and use the isolated run directory printed by the first command.

```powershell
./scripts/pdi/postgres.ps1 -Phase262 -Csv docs/customers.csv -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='
python scripts/pdi/export_phase262.py target/<run-directory> target/phase262.csv
```

## Phase 22.6.3 - Binary COPY and double buffering

Each of three rounds loaded the same 2,000,000 customers into isolated PostgreSQL 17 with four output configurations in varying order. All 12 runs used Java 8, PDI 8.3, one COPY transaction, 10,000-row output batches and 2,048 KiB per buffer. Separate duplicate-key and invalid-date tests with binary double buffering each left zero rows after rollback. All 12 successful loads produced the expected database SHA-256 digest. [Per-run metrics](../docs/benchmark/phase22-6-3-postgres.csv) include server wait samples, WAL growth and JVM measurements.

| Format | Buffers | Round 1 ms | Round 2 ms | Round 3 ms | Median ms | Rows/s | Median encode ms | Median send ms | Median wait ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| CSV | 1 | 23,167 | 25,102 | 22,829 | 23,167 | 86,330 | 2,750 | 10,482 | 0 |
| CSV | 2 | 23,143 | 22,480 | 25,812 | 23,143 | 86,419 | 2,613 | 20,031 | 13,020 |
| BINARY | 1 | 19,906 | 18,028 | 23,478 | 19,906 | 100,472 | 4,290 | 7,345 | 0 |
| BINARY | 2 | 18,664 | 17,758 | 21,020 | 18,664 | 107,158 | 4,482 | 10,897 | 6,142 |

Throughput is 2,000,000 divided by median elapsed seconds. Binary COPY with two buffers reduced median time by 19.4% versus single-buffer CSV. Binary sent 413,199,926 bytes in 198 writes, compared with 394,088,801 bytes in 188 writes for CSV. The binary format increased payload size by 4.8% for this text-heavy dataset.

With two buffers, sendMs measures driver writes on the worker thread and waitMs measures how long the producer waited for outstanding writes. Sending overlaps encoding. Adding these counters would double-count time. With one buffer, writes are synchronous and waitMs is zero. Repeat on the target system before choosing a buffer strategy.

To reproduce after building both plugins, run the following commands with the printed run directory.

```powershell
./scripts/pdi/postgres.ps1 -Phase263 -Csv docs/customers.csv -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='
python scripts/pdi/export_phase262.py target/<run-directory> target/phase263.csv
```

## Phase 22.6.4 - Resource use during PostgreSQL COPY

[Per-run results](../docs/benchmark/phase22-6-4-resources.csv) cover three local Windows loads using the phase 22.6.3 binary double-buffer configuration. Each committed 2,000,000 customers in one transaction and matched the expected SHA-256 digest. Duplicate-key and invalid-date checks each left zero rows. The initial process-only series took 15.081, 20.390 and 18.887 seconds. The following series also monitored the Windows logical volume. These separate runs cannot isolate monitoring overhead.

| Run | Load seconds | Idle p95 ms | Concurrent p95 ms | Blocked session observations |
|---|---:|---:|---:|---:|
| 1 | 23.916 | 0.521 | 0.655 | 0 |
| 2 | 37.463 | 0.518 | 0.637 | 0 |
| 3 | 21.298 | 0.583 | 0.624 | 0 |

The observer warmed up 20 indexed lookups on a separate 10,000-row temporary table, timed 60 idle lookups and repeated them during the transformation with a 100 ms delay. The median of per-run p95 values rose by 116 microseconds (22.3%). Median lookup time went from 412.5 to 380 microseconds. Sampling pg_blocking_pids can miss short waits. This test did not simulate a production workload, a reader on the destination or TRUNCATE. The slowest run had 79 DataFileExtend wait samples versus 6 and 4. This association alone cannot establish the cause.

| Process group | Mean CPU % | Peak CPU % | Mean working set MiB | Peak working set MiB | Read MB | Written MB |
|---|---:|---:|---:|---:|---:|---:|
| PDI JVM including observer | 40.59 | 362.72 | 633.54 | 759.54 | 462.52 | 0.23 |
| Rust worker | 39.71 | 144.68 | 5.63 | 5.86 | 346.47 | 457.23 |
| Isolated PostgreSQL cluster | 47.01 | 139.51 | 267.12 | 345.73 | 75.81 | 1,816.52 |

Each cell is the median of three run statistics. CPU equals process CPU seconds divided by observed wall seconds times 100. One logical processor at capacity is 100%. Peaks cover individual sampling intervals. The monitor samples roughly every 100 ms during the transformation, excluding digest verification. Deltas use consecutive samples of the same PID and creation time. Short-lived tasks and partial intervals at process startup or exit may be missed. PostgreSQL includes the server and its direct children. Shared resident pages may be counted multiple times. JVM figures cover the benchmark process without the Spoon GUI.

Process I/O includes pipes and other devices. Independently, Windows logical volume counters recorded median reads of 336.01 MB and writes of 1,275.82 MB across all applications on the cluster volume. Caching and deferred writes affect these totals. Median cluster WAL generation was 490.52 MB. These measurements overlap and must not be added. Run-level fields repeat for each role in the CSV.

Run on Windows with Python 3.12, the phase 22.6.3 prerequisites and Windows logical disk counters enabled. Replace the directory placeholder with the printed run folder.

```powershell
./scripts/pdi/postgres.ps1 -Phase264 -Csv docs/customers.csv -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='
py -3.12 -B scripts/pdi/export_phase264.py target/<run-directory> target/resources.csv
py -3.12 -B scripts/pdi/test_phase264.py
```

## Phase 22.12 - MySQL and MariaDB local loads

The [permission matrix](../docs/benchmark/phase22-12-local.csv) exercises PDI 8.3 on Windows with Java 8 and isolated InnoDB tables. AUTO selected BULK when both sides permitted LOCAL and BATCH when either side disabled it. Each case verified mapped fields, inserted data and duplicate-key rollback. Both enabled cases also rejected an oversized string and rolled back both rows. The package does not include either JDBC driver.

The [timing test](ferron-output/src/test/java/ferron/pentaho/output/LocalInfileTest.java) used the selected Ferron writers directly on the same local connection. Each mode received a 1,000-row warm-up, then three alternating rounds of 10,000 rows in ten transactions. Each row contained an integer, escaped text and a decimal. Timing includes projection, encoding, driver calls and commits. It excludes source reading, PDI initialization, strategy selection, verification and cleanup. Every stored row was checked after each run. [Raw timings in microseconds](../docs/benchmark/phase22-12-times.csv).

| Engine | Mode | Round 1 ms | Round 2 ms | Round 3 ms | Median ms | Rows/s |
|---|---|---:|---:|---:|---:|---:|
| MySQL 8.2.0 | BATCH | 1795.521 | 1687.542 | 1740.069 | 1740.069 | 5,747 |
| MySQL 8.2.0 | BULK | 225.106 | 220.923 | 217.268 | 220.923 | 45,265 |
| MariaDB 11.4.5 | BATCH | 105.679 | 66.058 | 60.603 | 66.058 | 151,382 |
| MariaDB 11.4.5 | BULK | 77.792 | 63.138 | 63.039 | 63.138 | 158,383 |

Throughput is 10,000 divided by median elapsed seconds. MySQL Connector/J 8.4.0 used its default batch settings without explicit statement rewriting. BULK reduced median time by 87.3% in that configuration. MariaDB Connector/J 3.3.3 showed a 4.4% reduction and BATCH was faster in the last round. Repeat with representative data, network conditions and driver settings before choosing a fixed mode. These measurements compare Ferron strategies within each engine.

## Phase 22.13 - SQL Server Bulk Copy

A single Windows-authenticated PDI 8.3 Generic JDBC session used SQL Server 17.0.1000.7, Microsoft JDBC 12.10.2 for Java 8 and a session-local temporary table in tempdb. Ferron selected BULK in AUTO. The comparison used the packaged writers with the same nine mapped fields and connection. Each writer warmed up with 1,000 rows. Three measured rounds alternated order and committed ten batches of 1,000 rows per writer. Every field and row count was verified after each run. [Raw timings in microseconds](../docs/benchmark/phase22-13-sqlserver.csv).

| Ferron mode | Round 1 ms | Round 2 ms | Round 3 ms | Median ms | Rows/s |
|---|---:|---:|---:|---:|---:|
| BATCH | 313.743 | 244.316 | 222.639 | 244.316 | 40,931 |
| BULK | 209.285 | 136.964 | 120.900 | 136.964 | 73,012 |

Throughput equals 10,000 divided by median seconds. BULK reduced median elapsed time by 43.9%. The timer covers projection, conversion, driver calls and commits. It excludes input parsing, Spoon startup, strategy selection, verification and cleanup. These local tempdb results do not predict throughput for persistent tables, remote connections or complete transformations. Duplicate keys and CHECK violations reverted the active batch in both modes.
