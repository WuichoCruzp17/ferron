# Rust execution map and measurement plan

## Scope and baseline

Three profiled console runs of the Pentaho 8.3 input benchmark on Java 8
with a fresh JVM per run, 2 GiB heap limit, FTB1, prefetch, a 50,000-row
CSV read limit and 650-row dispatch batches. Each run read 349,423,206 bytes,
delivered 2,000,000 valid rows in 3,077 successful batches and rejected zero.
The sink was Valid rows. Database writes, the TypeScript API and other
transports are outside this profile. [Raw counters](../docs/benchmark/rust-profile-650.csv)
contain no customer data. All times are elapsed milliseconds, not CPU samples.
Compare changes against an unprofiled control because timers add overhead.

## Execution order

```mermaid
flowchart TD
  A[Read configuration and open engine] --> B[Send schema]
  A --> C[Prefetch thread reads and parses CSV]
  C -->|Block handoff| D
  B --> D[Get next work]
  D --> E[Classify rows and queue batches as needed]
  E --> F[Encode FTB1 and flush to stdout]
  F --> G[Java decodes and delivers rows to Pentaho]
  G --> H[Read and process acknowledgement]
  H --> I[Drop dispatched work]
  I --> D
  D -->|Complete| J[Build report, send and shut down]
```

The [session](../crates/engine/src/bin/worker/session.rs#L77) waits for
one reply per batch before dropping work and asking for more. Prefetch
overlaps CSV reading with that loop. The [source](../crates/engine/src/engine/source.rs#L39)
uses a zero-capacity channel. One block can supply multiple dispatch batches.
Java can start reading during Rust writes. Startup, configuration, schema
exchange, final report and shutdown lack independent timers.

## Worker main loop

| Interval | Counter | Run 1 | Run 2 | Run 3 | Median |
|---|---|---:|---:|---:|---:|
| Get classified work | `nextWorkMs` | 2,666 | 2,736 | 2,784 | 2,736 |
| Build and buffer FTB1 frame | `encodeMs` | 656 | 690 | 677 | 677 |
| Write and flush, including backpressure | `pipeWriteMs` | 272 | 282 | 269 | 272 |
| Read Java reply, including wait | `ackWaitMs` | 2,703 | 3,041 | 2,972 | 2,972 |
| Decode reply and update state | `ackProcessMs` | 82 | 96 | 87 | 87 |
| Drop work after reply | `releaseMs` | 1,335 | 1,488 | 1,417 | 1,417 |
| Unattributed loop time and rounding | `loopResidualMs` | 4 | 4 | 3 | 4 |
| Total loop | `workerLoopMs` | 7,718 | 8,337 | 8,209 | 8,209 |

The [binary sender](../crates/engine/src/bin/ferron-worker.rs#L75)
encodes the frame before flushing it. The largest main-loop interval is
waiting for the reply. It includes scheduling and I/O. It cannot be
attributed entirely to Java CPU. The release timer surrounds drop(work)
only and does not identify which allocations dominate. Use individual
run columns to reconcile totals. Medians are computed independently.

## Inside nextWorkMs

| Interval | Counter | Run 1 | Run 2 | Run 3 | Median |
|---|---|---:|---:|---:|---:|
| Fetch a block or wait for handoff | `sourceNextMs` | 18 | 24 | 24 | 24 |
| Evaluate rules | `rulesMs` | 0 | 0 | 0 | 0 |
| Check fields, convert, build payload and clone key values | `validateConvertMs` | 1,419 | 1,470 | 1,480 | 1,470 |
| Other classification work | `recordOtherMs` | 803 | 808 | 825 | 808 |
| Processing outside classification | `groupAndQueueMs` | 289 | 291 | 309 | 291 |
| Scheduling, tracking and remaining time | `nextResidualMs` | 137 | 143 | 146 | 143 |
| Parent interval | `nextWorkMs` | 2,666 | 2,736 | 2,784 | 2,736 |

The [field loop](../crates/engine/src/engine.rs#L721) combines several
operations. The [profile](../crates/engine/src/engine/profile.rs#L50)
derives recordOther and groupAndQueue by subtraction. No business rules
were active. Zero is not an estimate for workloads with rules.

## Concurrent reader and Java context

| Interval | Counter | Run 1 | Run 2 | Run 3 | Median |
|---|---|---:|---:|---:|---:|
| File reads including cache hits | `fileReadMs` | 194 | 237 | 231 | 231 |
| CSV decoding, parsing and block construction | `csvParseMs` | 4,877 | 5,041 | 5,024 | 5,024 |
| Java stream read and wait | `pipeReadMs` | 5,076 | 5,357 | 5,291 | 5,291 |
| Java decode | `decodeMs` | 1,295 | 1,544 | 1,546 | 1,544 |
| Java row preparation | `prepareRowsMs` | 502 | 537 | 504 | 504 |
| Pentaho row delivery | `putRowMs` | 745 | 791 | 774 | 774 |
| Java step profile | `totalMs` | 7,765 | 8,372 | 8,247 | 8,247 |
| Transformation benchmark | `elapsedMs` | 7,901 | 8,486 | 8,356 | 8,356 |

These intervals overlap the worker loop. Do not sum them across threads.
The main thread spent only 24 ms at the median obtaining source blocks.
A faster CSV parser may save CPU, but the measured handoff delay is small.
Java sends its reply after [dispatch](../java/src/main/java/ferron/Acknowledgement.java).
The Java read timer includes waiting on Rust, so adding it to Rust's
reply wait would double count overlapping activity.

## Proposed experiments

1. **Close the timing gaps.** Add opt-in timers around startup, schema,
   finalization and shutdown. Sample batches by sequence on both sides
   for encode, flush, decode, delivery and reply. Compare durations within
   each process, avoiding subtraction of unrelated clocks. Report p50 and
   p95, plus a run without instrumentation to quantify overhead.
2. **Measure allocation cost.** Sample allocation count, bytes and peak
   memory for identifiers, payloads and batch vectors. Separate field
   conversion from payload construction. Compare reuse of one container
   at a time. Check rejection, partial-batch and cancellation paths.
3. **Test acknowledgement overlap.** Compare a fast validation sink with
   normal Pentaho delivery. If waiting remains dominant, prototype bounded
   preparation of the next batch while preserving one outstanding delivery.
   Check ordering, errors, cancellation and memory before any protocol change.
4. **Reassess CSV and encoding.** Measure CPU and handoff stalls with prefetch
   on and off. Prioritize parser changes only if the reader limits throughput
   or consumes excessive resources. Repeat with active rules and invalid data.

For each candidate alternate baseline and variant for at least five paired
runs at 650, then cross-check 900 and 1,000. Keep the CSV, JVM, plugin,
block size and sink fixed. Report median elapsed time, paired differences,
spread and peak memory. Require identical ordered output digests, counts,
rejections and failure semantics. Retain a change only if the improvement
repeats beyond run variability. Test PostgreSQL separately afterwards.

## Synthetic order stress

Run `py -3.12 scripts/pdi/orders_stress.py` from the repository root after
building the release worker. [Script](../scripts/pdi/orders_stress.py) and
[12 raw profiles](../docs/benchmark/orders-stress.csv). Worker SHA-256
`42010f777af66e2b3de1a8bfe9490d4194e321a336ae556dd8f349b2d78d50b4`.

Each run starts a new Rust worker with profiling, FTB1, prefetch, 650-row
dispatch batches and a 50,000-row read limit. A Python consumer checks
frame headers, counts rows and acknowledges each batch without decoding
cells or storing rows. No Java, PDI or database. Wall time includes process
startup, pipe transfers and acknowledgement. Fixture generation is excluded.
Do not directly compare this baseline with the Pentaho runs above.

Two million synthetic orders per run use unique IDs and a repeating
1,000-row pattern with 12 fields, quoted multiline UTF-8, amounts, booleans,
a nested JSON object and a 16-number vector. Eight status equality rules
reject cancelled and returned orders (2%). Invalid inputs affect 6% in six
disjoint groups of 1% each: missing customer, malformed units, non-finite
price, invalid boolean, broken JSON and nonnumeric vector element.
Rule matches and malformed rows are disjoint. Each case ran three times
in rotating order. All counts matched and no chunks failed. These checks
do not validate every output value or identify individual rejected rows.

| Case | Valid by schema | Rejected | Delivered | Min ms | Median ms | Max ms | Input rows/s |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| control | 2,000,000 | 0 | 2,000,000 | 8,490 | 9,024 | 9,302 | 221,631 |
| rules | 2,000,000 | 40,000 | 1,960,000 | 8,217 | 9,071 | 9,415 | 220,483 |
| invalid | 1,880,000 | 120,000 | 1,880,000 | 8,377 | 8,928 | 9,115 | 224,014 |
| mixed | 1,880,000 | 160,000 | 1,840,000 | 8,238 | 8,607 | 9,430 | 232,369 |

Median elapsed milliseconds per counter. The CSV reader runs concurrently.
Source handoff and the four following classification counters are inside
nextWork. Rule checks use the original text. Timers measure elapsed time,
including scheduling. Independent medians need not add up.

| Case | CSV parse | Handoff | Rules | Fields | Other classification | Group | nextWork | Encode | Pipe write | ACK wait | Release | Worker loop |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| control | 6360 | 14 | 0 | 3941 | 1033 | 284 | 5384 | 1675 | 239 | 159 | 1492 | 9010 |
| rules | 6683 | 18 | 223 | 3788 | 1119 | 321 | 5491 | 1686 | 239 | 164 | 1496 | 9051 |
| invalid | 6560 | 21 | 0 | 3902 | 1003 | 393 | 5323 | 1634 | 260 | 185 | 1500 | 8914 |
| mixed | 6384 | 16 | 205 | 3668 | 1060 | 388 | 5342 | 1531 | 225 | 159 | 1321 | 8592 |

Schema-valid rows can still be rejected by business rules. Fewer delivered
rows reduce encoding and transfer work, so total time alone cannot measure
rule overhead. Field conversion and payload construction are the largest
measured main-thread substage here. Next, isolate scalar conversion, JSON
and vector parsing, key cloning and payload allocation with matched input
and output counts. Repeat with a real PDI consumer to evaluate backpressure.

## Phase 17 - Conversion timing by type

Run `py -3.12 scripts/pdi/orders_stress.py --fields` from the project root
after `cargo build --release -p ferron-engine --bin ferron-worker`.
The script uses the synthetic orders above, one worker per run and the
same light Python acknowledgement sink. It sets FERRON_PROFILE_FIELDS=1
only in detailed child processes. For manual use, set that variable on
the worker and pass `--profile`. Either switch alone leaves the new
counters disabled. Use single-thread validation as in this benchmark.

[Raw measurements](../docs/benchmark/phase17.csv) cover 12 detailed runs
plus six control runs on the mixed fixture. The script checks expected
conversion counts, rejected rows, dispatch counts and completed batches.
Each mode processes 2 million rows per run. No Java or database writes.

### What the timers measure

The optional `rustProfile.conversionByType` object reports `ok`, `okNs`,
`errors` and `errorNs` per observed type. Durations are cumulative elapsed
nanoseconds around convert_value. This includes conversion failures but
excludes missing-field checks, error object creation, identifier cloning
and payload insertion. These timings are inside validateConvertMs.
Dates pass through Rust as strings. PDI date masks execute in Java.
The orders fixture does not include a date field.

### Mixed orders

| Type | Successes | Failed attempts | Success ms | Failure ms | Mean ns per success |
| --- | ---: | ---: | ---: | ---: | ---: |
| vector | 1,980,000 | 20,000 | 1,746.36 | 7.46 | 882 |
| json | 1,980,000 | 20,000 | 1,175.16 | 7.30 | 594 |
| string | 9,980,000 | 0 | 573.50 | 0.00 | 57 |
| float | 3,980,000 | 20,000 | 234.18 | 2.62 | 59 |
| integer | 3,980,000 | 20,000 | 198.16 | 2.51 | 50 |
| boolean | 1,980,000 | 20,000 | 84.68 | 1.92 | 43 |

Counts are per run. Time columns are medians across three runs. The last
column divides median success time by successful calls. Of 24 million
fields, 20,000 missing required strings skipped conversion, 100,000
conversions failed and 23,880,000 succeeded. Another 40,000 valid orders
were rejected by business rules. Each mixed run delivered 1,840,000 orders.

JSON and vector conversion together accounted for 72.8% of the sum
of median conversion times. This share is specific to the fixture and
instrumentation. Clock overhead can dominate short scalar operations.
The next investigation should separate JSON parsing, vector validation
and allocations, with matching input and delivered counts.

### Observer cost

| Mixed mode | Round 1 ms | Round 2 ms | Round 3 ms | Median ms | Change vs off |
| --- | ---: | ---: | ---: | ---: | ---: |
| off | 8484 | 9099 | 7798 | 8484 | +0.00% |
| basic | 9288 | 9227 | 8162 | 9227 | +8.76% |
| fields | 11352 | 10894 | 10110 | 10894 | +28.41% |

Modes rotate within rounds. Use the off mode for throughput comparisons.
The difference estimates instrumentation cost on this build, not the
impact of code changes against an older binary.

## Phase 18 - Allocation traffic and peak live bytes

[Raw profiles](../docs/benchmark/phase18.csv) cover 12 allocation runs
and three ordinary release controls. Each used 2 million synthetic orders,
a fresh FTB1 worker with prefetch, 650-row batches, the same lightweight
Python sink and basic timing enabled. No Java, database or per-field timers.
All 15 runs passed the row and batch count checks. The consumer reads
frame metadata and acknowledges rows without validating each cell.

### Reproduction

Run from the repository root on Windows with the Rust toolchain and Python 3.

```powershell
cargo build --release -p ferron-engine --bin ferron-worker
cargo build --release -p ferron-engine --bin ferron-worker --features alloc-profile --target-dir target/phase18
py -3.12 scripts/pdi/orders_stress.py target/phase18/release/ferron-worker.exe 2000000 --memory
```

Use the diagnostic executable only for measurement. The feature installs
a counting wrapper around System in the worker binary. It always counts
when compiled in and exports rustProfile.allocations with --profile.
Ordinary builds omit it. The snapshot covers Rust global allocator activity
from process startup to the end of the worker loop before report creation.
Thread-local scopes attribute operations to the executing stage. A CSV
string may be allocated during parsing and freed during batch release.
Other includes startup, scheduling and unlabelled operations. Counts are
process-wide and the CSV reader runs concurrently.

### Results

Medians of three runs per row. Requested traffic sums new layout sizes
and positive realloc growth. Reallocations are counted separately, with
no assumption about whether the buffer moved. Peak tracks outstanding
requested bytes, excluding allocator overhead, stacks and OS caches.
It is neither process RSS nor a leak measurement.

| Case | Allocations | Reallocations | Requested GiB | Peak MiB | Drop frees | Drop ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| control | 59,892,534 | 4,027,735 | 6.782 | 2.46 | 38,006,154 | 1,765 |
| rules | 58,125,327 | 4,027,742 | 6.538 | 2.50 | 37,246,154 | 1,733 |
| invalid | 58,183,740 | 4,107,740 | 6.527 | 2.46 | 35,726,154 | 1,616 |
| mixed | 58,263,593 | 4,107,742 | 6.523 | 2.43 | 34,966,154 | 1,620 |

### Control fixture by stage

Each row has 12 fields, one integer primary key named id, one nested
JSON object and a 16-number vector. Bytes per order include positive
reallocation growth. Release refers to dropping the entire acknowledged
batch. These counters do not attribute destructor time to individual fields.

| Stage | Allocations | Reallocations | Requested bytes/order | Freed MiB |
| --- | ---: | ---: | ---: | ---: |
| json | 12,000,000 | 0 | 781.00 | 0.00 |
| keyInsert | 2,000,000 | 0 | 632.00 | 0.00 |
| csv | 26,003,077 | 4 | 599.67 | 0.01 |
| vector | 2,000,000 | 4,000,000 | 512.00 | 0.00 |
| other | 9,867,918 | 27,721 | 473.18 | 1161.69 |
| payload | 2,000,000 | 0 | 384.00 | 0.00 |
| encode | 4,021,539 | 10 | 257.35 | 490.61 |
| keyClone | 2,000,000 | 0 | 2.00 | 0.00 |
| boolean | 0 | 0 | 0.00 | 0.00 |
| date | 0 | 0 | 0.00 | 0.00 |
| float | 0 | 0 | 0.00 | 0.00 |
| integer | 0 | 0 | 0.00 | 0.00 |
| release | 0 | 0 | 0.00 | 5292.47 |
| store | 0 | 0 | 0.00 | 0.00 |
| string | 0 | 0 | 0.00 | 0.00 |

String conversion moves existing CSV storage. Zero allocations in that
scope do not mean strings are free. Date fields were absent. Key cloning
covers both name and value. Insertion measures creation of the first
BTreeMap node. These costs depend on platform, schema and data.

### Measurement overhead and next experiment

Mixed workload median elapsed time was 10,362 ms with allocation
tracking and 8,811 ms with the ordinary release worker, a
17.60% change. Both runs used --profile.
Atomic counting also affects the measured drop duration. Use ordinary
builds for speed comparisons.

## Phase 19.1 - Single primary key reuse

Ordered worker rows reuse the converted key cell. Positional JSON serializes
the identifier directly. The engine creates an owned map for retained
report items, so full reports can still allocate one map per row.
Composite keys and the public named engine keep their original storage.

### Mixed orders, FTB1 with prefetch

[Five alternating pairs](../docs/benchmark/phase19-1-paired.csv) used
the same generated CSV, 2,000,000 orders, 650 rows per batch, metrics
reports and ordinary release builds without profiling. Each run delivered
1,840,000 rows and rejected 160,000. SHA-256 over the ordered FTB1 data
frames matched in all ten runs. This excludes control frames and reports.
Separate worker tests compare full report items and rejection details
against the named implementation for UPDATE and UPSERT.

| Metric | Phase 18 | Phase 19.1 | Reduction |
| --- | ---: | ---: | ---: |
| Median elapsed time including Python consumer and hashing | 14,162 ms | 13,326 ms | 5.90% |
| Median peak tracked heap | 2,549,033 B | 2,167,365 B | 14.97% |
| Key clone and insertion allocations during classification | 4,000,000 | 0 | 100% |

Heap results use three diagnostic runs per case from [phase 18](../docs/benchmark/phase18.csv)
and [phase 19.1](../docs/benchmark/phase19-1-memory.csv). In the first
mixed run, cumulative requested bytes including growth fell from
7,003,939,161 to 5,736,002,561. This counts repeated allocations over
the whole run. Peak heap measures simultaneous live bytes. Diagnostic
timings include concurrent build activity and are excluded from the
speed comparison. These results cover the worker and local consumer
only. Pentaho and PostgreSQL throughput require separate measurements.

### Reproduction on Windows

Save the previous ordinary release worker as target/phase19/before.exe
before rebuilding. Run from the repository root.

```powershell
cargo build --release -p ferron-engine --bin ferron-worker
py -3 scripts/pdi/orders_stress.py --compare target/phase19/before.exe
cargo build --release -p ferron-engine --bin ferron-worker --features alloc-profile --target-dir target/phase19-diag
py -3 scripts/pdi/orders_stress.py --memory target/phase19-diag/release/ferron-worker.exe
```

## Phase 19.2 - Preallocate numeric vectors

The shared Rust converter estimates the number of elements from commas
in the first 256 bytes of each vector. It reserves space once for typical
flat arrays. Longer arrays can grow as needed. Serde still parses each
value and the engine checks for finite numbers. Generic JSON fields
keep their existing parser.

### Mixed orders with FTB1 and prefetch

The [five alternating pairs](../docs/benchmark/phase19-2-paired.csv)
used the phase 19.1 procedure above with the phase 19.1 release saved
as target/phase19-2/before.exe. Both workers processed the same two
million rows in batches of up to 650. All runs delivered 1,840,000
rows and rejected 160,000. The ordered FTB1 data frames had the same
SHA-256 digest in all ten runs.

Median elapsed time fell from 8,559 ms to 8,104 ms (5.32%).
The new worker finished first in all five pairs. Use the paired
baseline within this series because machine load varies between
sessions. This measures the worker and Python consumer including
hashing, without Spoon or a database.

### Allocation diagnostics

The table compares medians from three instrumented runs per case
in [phase 19.1](../docs/benchmark/phase19-1-memory.csv) and
[phase 19.2](../docs/benchmark/phase19-2-memory.csv).
Resizes count reallocations during vector conversion. Peak bytes
cover the tracked worker heap across all stages.

| Case | Resizes before | Resizes after | Peak bytes before | Peak bytes after |
| --- | ---: | ---: | ---: | ---: |
| control | 4,000,000 | 0 | 2,172,279 | 2,172,052 |
| rules | 4,000,000 | 0 | 2,222,178 | 2,221,828 |
| invalid | 3,960,000 | 0 | 2,190,727 | 2,190,727 |
| mixed | 3,960,000 | 0 | 2,167,365 | 2,167,365 |

The fixture uses 16 numbers per valid vector. Preallocation shifts
storage from growth to the initial allocation. The final array still
needs space for all 16 values. Other vector widths and input formats
can produce different results.

## Phase 19.3 - Direct JSON encoding in FTB1

The worker writes JSON objects, vectors and batch metadata into the
bounded FTB1 frame. It reserves four bytes before each value and fills
in the big-endian byte length after serialization. This removes temporary
byte buffers. JSON parsing, validation and the public API are unchanged.

### Mixed orders with prefetch

[Five alternating pairs](../docs/benchmark/phase19-3-paired.csv) used
the phase 19.1 procedure with the phase 19.2 release saved as
target/phase19-3/before.exe. Every run processed 2,000,000 orders
with a batch size of 650, delivered 1,840,000 rows and rejected
160,000. The SHA-256 digest of the ordered data frames matched across
all ten runs. Tests also cover escaped text, Unicode, large values and
the 64 MiB frame limit.

| Median metric | Phase 19.2 | Phase 19.3 |
| --- | ---: | ---: |
| Elapsed time including consumer and hashing (ms) | 8,358 | 8,356 |
| Encoding allocations | 3,701,539 | 18,462 |
| Encoding allocation bytes excluding growth | 473,482,031 | 2,048,175 |
| Encoding growth bytes | 261,888 | 261,888 |
| Peak tracked heap (bytes) | 2,167,365 | 2,167,365 |
| JSON parsing allocations | 11,940,000 | 11,940,000 |

The new worker finished first in 1 of five pairs.
The median elapsed time changed by -0.02%.
These local runs exclude Spoon and PostgreSQL.

Allocation metrics use three separate diagnostic runs per version
([19.2](../docs/benchmark/phase19-2-memory.csv), [19.3](../docs/benchmark/phase19-3-memory.csv)).
Cumulative allocation bytes count short-lived buffers throughout the
run. Peak heap measures simultaneously live storage. The allocation
counter itself adds overhead, so timing uses ordinary release builds.

## Phase 19.4 - Reuse repeated JSON values

Each validation thread in the positional and FTB1 worker keeps the most
recent successfully parsed eligible document for this import. An exact
text match shares the immutable parsed tree. A mismatch still goes
through serde_json and allocates a reference-counted cell. Invalid
documents produce the usual field error and leave the entry unchanged.

Only non-key JSON objects and arrays starting with `{` or `[` and using
an input string capacity of at most 4 KiB qualify. This bounds retained
input per entry. Parsed trees may occupy more space. The named Rust API
keeps owned values. There is no configuration change.

### Mixed orders with prefetch

Each series used five alternating pairs of ordinary release workers,
two million rows per run and 650 rows per batch. The varying fixture
changes the channel on each valid document in a repeating 1,000-row
block while keeping its byte length constant. Each run delivered
1,840,000 rows and rejected 160,000. All ten runs within each series
had matching SHA-256 digests of ordered FTB1 data frames.

| Fixture | 19.3 median ms | 19.4 median ms | Time change | 19.4 wins |
| --- | ---: | ---: | ---: | ---: |
| [repeated](../docs/benchmark/phase19-4-repeated.csv) | 9,041 | 8,269 | -8.54% | 5/5 |
| [varying](../docs/benchmark/phase19-4-varying.csv) | 11,210 | 8,717 | -22.24% | 5/5 |

The local times include hashing and the Python consumer. These runs
exclude Spoon and PostgreSQL. Reuse depends on input order and can
add overhead for constantly changing documents. The varying case has
no expected hits. Its large timing spread prevents attributing the
observed difference to cache reuse.

### Repeated JSON allocation diagnostics

Medians across three separate mixed diagnostic runs per version
([19.3](../docs/benchmark/phase19-3-memory.csv), [19.4](../docs/benchmark/phase19-4-memory.csv)).

| Metric | Phase 19.3 | Phase 19.4 |
| --- | ---: | ---: |
| JSON parsing allocations | 11,940,000 | 60,007 |
| Cumulative JSON allocation bytes excluding growth | 1,548,380,000 | 2,000,829 |
| Peak tracked heap (bytes) | 2,167,365 | 1,696,306 |

Use the phase 19.1 build procedure with the phase 19.3 binary saved as
`target/phase19-4/before.exe`. Run both comparisons separately.

```powershell
py -3 scripts/pdi/orders_stress.py --compare target/phase19-4/before.exe
py -3 scripts/pdi/orders_stress.py --compare --vary-json target/phase19-4/before.exe
```

## Phase 19.5 - CSV validation and field normalization

The shared CSV reader checks the unescaped record length directly in
the parser buffer. It validates field sizes and characters on the raw
slices, then copies the retained text once. When trimming is enabled,
whitespace-only fields need no string allocation. Nonempty fields still
own their storage. Printable ASCII skips Unicode character classification.
The reader counts embedded line breaks only when syntax positions are
unavailable. The public record layout is unchanged.

### Local FTB1 measurements

Five alternating pairs per dataset used prefetch, batches of 650 and
2,000,000 input rows per run. Elapsed time includes the Python consumer
and SHA-256 hashing. Spoon and PostgreSQL were outside the measurement.
Both fixtures used default trimming (off), so these timings measure
the combined reader changes without testing savings from trimming.

| Dataset | 19.4 median ms | 19.5 median ms | Time change | 19.5 wins | Delivered per run | Rejected per run |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| [customers](../docs/benchmark/phase19-5-customers.csv) | 5,347 | 4,660 | -12.85% | 5/5 | 2,000,000 | 0 |
| [orders](../docs/benchmark/phase19-5-orders.csv) | 8,530 | 7,347 | -13.87% | 5/5 | 1,840,000 | 160,000 |

Ordered FTB1 data frames matched byte-for-byte by digest within each
dataset. The orders series was rerun after the test build finished to
avoid measuring concurrent compilation. The customer series requires
local files `docs/customers.csv` and `docs/customers.json`. The benchmark
uses only the schema from that JSON file and applies no business rules.
Save the phase 19.4 release worker before rebuilding as in phase 19.1.

```powershell
py -3 scripts/pdi/orders_stress.py --compare --customers target/phase19-5/before.exe
py -3 scripts/pdi/orders_stress.py --compare target/phase19-5/before.exe
```

## Phase 19.6 - Reuse CSV row storage

The engine transfers discarded row vectors and remaining string buffers
back to the CSV reader after classification. Strings moved into pending
work are owned by that work. The reader replaces every field and truncates
surplus slots before returning a row. The validation helpers discard their
own rows. Only the main validation lane returns storage.

Each returned batch holds up to 1,024 rows and 1 MiB of combined field
vector and string capacity, excluding the outer container. Inline reading
uses the buffers on the next read. Prefetch uses a nonblocking return
channel with room for one batch. The reader can hold another batch while
the channel is full. Cancellation never waits for a buffer return.

### Results with two million rows per run

Five alternating pairs of ordinary release builds used FTB1, prefetch
and batches of 650. Times include the Python consumer and hashing.
The orders comparison was repeated after concurrent builds finished.
Neither Spoon nor PostgreSQL was involved.

| Dataset | 19.5 median ms | 19.6 median ms | Time change | 19.6 wins | Delivered | Rejected |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| [customers](../docs/benchmark/phase19-6-customers.csv) | 4,661 | 4,052 | -13.07% | 5/5 | 2,000,000 | 0 |
| [orders](../docs/benchmark/phase19-6-orders.csv) | 6,751 | 6,415 | -4.98% | 5/5 | 1,840,000 | 160,000 |


Three separate pairs with allocation tracking measured the CSV read
stage and peak live bytes across the worker. Values are medians.
CSV bytes include growth and exclude allocations in other stages,
including the outer return vector created during classification.
Reuse lowers cumulative allocation traffic while increasing peak
live memory because the reader retains spare capacity.

| Dataset | Metric | 19.5 | 19.6 | Change |
| --- | --- | ---: | ---: | ---: |
| [customers](../docs/benchmark/phase19-6-customers-memory.csv) | csv_allocs | 26,003,077 | 22,005,677 | -15.37% |
| [customers](../docs/benchmark/phase19-6-customers-memory.csv) | csv_bytes | 1,058,092,929 | 479,963,516 | -54.64% |
| [customers](../docs/benchmark/phase19-6-customers-memory.csv) | peakBytes | 1,310,957 | 1,542,494 | +17.66% |
| [orders](../docs/benchmark/phase19-6-orders-memory.csv) | csv_allocs | 25,983,077 | 9,993,478 | -61.54% |
| [orders](../docs/benchmark/phase19-6-orders-memory.csv) | csv_bytes | 1,197,505,344 | 424,415,021 | -64.56% |
| [orders](../docs/benchmark/phase19-6-orders-memory.csv) | peakBytes | 1,698,078 | 2,010,731 | +18.41% |

The SHA-256 digest of ordered FTB1 data frames matched across all 16
runs for each dataset. Use the phase 19.5 commands with the previous
release saved as `target/phase19-6/before.exe`. For memory tests, build
both revisions with `--features alloc-profile` and supply the new worker
first. The customer test requires the local CSV and schema from phase 19.5.

```powershell
py -3 scripts/pdi/orders_stress.py --compare-memory after.exe before.exe
py -3 scripts/pdi/orders_stress.py --compare-memory after.exe before.exe --customers
```
