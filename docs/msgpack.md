# MessagePack transport experiment

**Decision.** Keep MessagePack in the benchmark project. Both public JSON modes remain available. The binary experiment reduced transfer size, but elapsed time varied by workload. The results do not yet justify adding a binary codec and a separate versioned protocol to every release. No MessagePack dependency is required by the npm package, the standard worker or the Java JAR.

## Results

The same Rust session code classifies records in all three modes. MessagePack encodes the same positional rows as the second JSON mode. The Java dispatcher receives reconstructed Gson objects and counts the rows. There are no database writes.

| Workload, 1,000 rows per batch | JSON objects | Positional JSON | MessagePack |
| --- | ---: | ---: | ---: |
| 100,000 short rows, bytes received | 26,582,627 | 14,982,599 | 10,899,907 |
| 100,000 long rows, bytes received | 38,652,356 | 27,052,328 | 23,069,636 |
| 10 million short rows, elapsed seconds | 69.914 | 71.601 | 75.241 |
| 10 million short rows, JVM CPU seconds | 30.016 | 25.547 | 16.313 |
| 10 million short rows, estimated peak JVM heap (MiB) | 102.5 | 78.4 | 80.0 |
| 10 million long rows, elapsed seconds | 86.942 | 83.690 | 75.240 |
| 10 million long rows, JVM CPU seconds | 34.813 | 30.125 | 15.469 |
| 10 million long rows, estimated peak JVM heap (MiB) | 100.5 | 102.3 | 80.8 |

The 8-byte and 128-byte notes define the short and long rows. Byte counts include the schema, work messages and framing, excluding the final report, configuration and acknowledgements. The MessagePack byte counter also includes the four-byte version marker. JVM CPU time excludes Rust. Heap estimates sum memory pool peaks, which may occur at different times.

Each matrix ran once per scenario on Windows x64, Ryzen 5 2600 and JDK 21 with a 128–512 MiB JVM heap. The three matrices came from different sessions and other activities ran on the machine. Use the [object](baseline.csv), [positional](positional.csv) and [MessagePack](msgpack.csv) results as observations. The tests do not isolate serialization time. See the [original methodology](baseline.md) and [JSON byte counts](positional.md).

### Repeated comparison

A separate run rotated the three encodings across three rounds in the same JVM. Each format ran first, second and third once. All nine runs read the same temporary file of one million short rows with 1,000 rows per batch. Each run started a new worker. The JVM had no separate warm-up. [Raw measurements](msgpack-rounds.csv).

| Median across three runs | JSON objects | Positional JSON | MessagePack |
| --- | ---: | ---: | ---: |
| Elapsed seconds | 7.795 | 7.499 | 6.616 |
| Rows per second | 128,293 | 133,353 | 151,157 |
| JVM CPU seconds | 3.000 | 2.906 | 1.484 |

MessagePack finished first in all three rounds. Median elapsed time fell by 15.1% relative to JSON objects and 11.8% relative to positional JSON. This comparison covers one workload on one machine. Repeat it with representative production files and larger batches before changing distribution defaults.

## Wire format

The [experimental worker](../scripts/msgpack/src/main.rs) and [Java decoder](../scripts/msgpack/MessagePackClient.java) share the [positional protocol](protocol.md) with the JSON worker. Only the Rust-to-client direction uses binary messages. The client sends configuration and one acknowledgement per batch over stdin as UTF-8 JSON Lines.

1. Start `ferron-msgpack <csv-path> --msgpack-v1`. Missing or unknown flags terminate the process before dispatch.
2. On stdout, expect the four ASCII bytes `FMP1` once. Reject any other version before dispatch. After configuration, verify the `positionalV1` header against the requested column names, types and order. An opening error can arrive in place of the header.
3. Read a four-byte big-endian unsigned payload length and exactly that many bytes per frame. The allowed range is 1 to 67,108,864 bytes (64 MiB), excluding the prefix. Each payload contains one MessagePack map with a single envelope key. String keys, arrays, null, booleans, integers and floating-point numbers preserve the JSON data model. Binary blobs and extension types are outside this experiment.
4. Decode `work` frames, reply by chunk ID and stop on a final `report` or `error`. The client validates the process exit status on success. Truncation, extra values, invalid lengths and version mismatches interrupt the session. Never retry a dispatched action automatically.

The frame limit includes the final report. A large `full` report can exceed it even with small batches. Use `metrics` for the benchmark. The limit applies to encoded frames, not total decoded memory. Both sides buffer a frame. The existing input JSON Lines protocol is unchanged.

## Reproduce on Windows

From the repository root with Rust, JDK 21 and Maven, run the following PowerShell commands. The benchmark targets Java 8. All experimental classes and dependencies are kept outside the distributed JAR.

```powershell
cargo build --release --locked -p ferron-engine --bin ferron-worker
cargo build --release --locked --manifest-path scripts/msgpack/Cargo.toml --target-dir target/phase3
mvn -f java/pom.xml clean package dependency:copy-dependencies
mvn -f java/pom.xml dependency:copy '-Dartifact=org.msgpack:msgpack-core:0.9.9' "-DoutputDirectory=$((Resolve-Path java/target/dependency).Path)"
$cp = 'target/phase3;java/target/dependency/*'
$json = 'target/release/ferron-worker.exe'
$binary = 'target/phase3/release/ferron-msgpack.exe'
$sources = (Get-ChildItem scripts/msgpack/*.java).FullName
javac --release 8 -encoding UTF-8 -cp $cp -d target/phase3 (Get-ChildItem java/src/main/java/ferron/*.java).FullName java/ContractTest.java scripts/JsonlBenchmark.java $sources
java -cp $cp ContractTest $json
java -cp $cp MessagePackTest $json $binary
java -cp $cp ferron.FrameTest
java -Xms128m -Xmx512m -cp $cp MessagePackBenchmark $binary
java -Xms128m -Xmx512m -cp $cp MessagePackBenchmark $binary $json
```

The single-worker command runs the twelve scenarios and writes CSV to stdout. The two-worker command runs the rotating comparison. Allow about 1.5 GB of temporary disk space. To repeat the original matrices use `JsonlBenchmark $json OBJECTS` and `JsonlBenchmark $json POSITIONAL_V1` with the same JVM options. Use `node scripts/measure-jsonl-bytes.mjs $json` for the JSON byte counts.
