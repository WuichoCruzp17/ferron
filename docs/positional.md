# Phase 2. Objects and positional rows

**Decision.** Store the default objects. The option `--positional-v1` reduces the volume sent by the local process. Java client rebuilds objects before calling the dispatcher, which also requires work. There is no uniform improvement of total time.

## Bytes on the output channel

With 100,000 records were counted bytes UTF-8 of the header and batches, including their line leaps. The configuration and confirmations go through the input channel. The final report was excluded because it uses the same format and its duration varies.

| Note bytes | Batch | Objects (bytes) | Rows (bytes) | Reduction |
| ---: | ---: | ---: | ---: | ---: |
| 8 | 100 | 26 651 029 | 15 050 101 | 43,53 % |
| 8 | 1 000 | 26 582 627 | 14 982 599 | 43,64 % |
| 128 | 100 | 38 720 758 | 27 119 830 | 29,96 % |
| 128 | 1 000 | 38 652 356 | 27 052 328 | 30,01 % |

In small batches the initial header can get to compensate for the savings. The result depends on the size of the values and the number and length of the property names.

## Time and resources

The twelve scenarios of the [Phase 1](baseline.md) in Windows x64 with the same computer, configuration and JDK 21. Comparable [objects](baseline.csv) and [rows](positional.csv). The following figures cover ten million rows.

| Note bytes | Batch | Total seconds, objects → rows | CPU JVM (s), objects → rows | Heap JVM (MiB), objects → rows |
| ---: | ---: | ---: | ---: | ---: |
| 8 | 100 | 73,124 → 79,215 | 30,750 → 27,094 | 77,9 → 77,8 |
| 8 | 1 000 | 69,914 → 71,601 | 30,016 → 25,547 | 102,5 → 78,4 |
| 128 | 100 | 90,813 → 88,176 | 36,031 → 29,859 | 77,9 → 77,9 |
| 128 | 1 000 | 86,942 → 83,690 | 34,813 → 30,125 | 100,5 → 102,3 |

The total times include Rust and Java CPU and the sum of peaks of regions of the heap only corresponds to the JVM. A stage pass was run in different sessions, with other checks on the team. Time variations are indicative. To decide on another transport, repeat the series by alternating the order in a equipment without charge and compare the medium ones.

## Reproduction

Follow the steps of [compilation and testing](baseline.md) until you run `ContractTest`. In the same PowerShell session run:

```powershell
node scripts/measure-jsonl-bytes.mjs $worker
java -Xms128m -Xmx512m -cp $cp JsonlBenchmark $worker OBJECTS
java -Xms128m -Xmx512m -cp $cp JsonlBenchmark $worker POSITIONAL_V1
```

The [Byte meter](../scripts/measure-jsonl-bytes.mjs) uses Node as independent test client of the npm package [Java program](../scripts/JsonlBenchmark.java) includes the reconstruction of the object delivered to the dispatcher. [ContractTest](../java/ContractTest.java) compare the full rows and report except `durationMs`, with two batches, one rule, one column absent, one nil JSON and an arrangement. It also runs shared cases of validation, missior and missing file in both formats and reporting modes.
