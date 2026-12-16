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
