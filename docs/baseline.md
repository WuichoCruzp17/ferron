# Performance reference for JSON Lines

The Java client was measured with the Rust executable of the review `25384ef` in Windows x64, AMD Ryzen 5 2600, JDK 21.0.12, Gson 2.13.2 and Rust release compilation. [Full results in CSV](baseline.csv).

| Rows | Note bytes | Rows / s with batches of 100 | Rows / s with batches of 1 000 |
| ---: | ---: | ---: | ---: |
| 100 000 | 8 | 97 442 | 110 379 |
| 100 000 | 128 | 92 267 | 96 363 |
| 1 000 000 | 8 | 133 944 | 136 216 |
| 1 000 000 | 128 | 113 818 | 113 651 |
| 10 000 000 | 8 | 136 755 | 143 032 |
| 10 000 000 | 128 | 110 117 | 115 020 |

In this cumshot, increase the batch of 100 a 1 000 reduced the time of 73,124 a 69,914 seconds with ten million rows and short notes. With a million rows and long notes the change was minimal. It's a combination pass, no separate heating. The order, the system cache, the compilation JIT and other tasks can influence. Repeat several times and compare medium before choosing a format.

## What's been measured?

The [measurement programme](../scripts/JsonlBenchmark.java) generates a CSV UTF-8 per row combination and width. Each row has an incremental identifier, the fixed name Customer and a note of 8 or 128 characters ASCII. Book up to 1.5 GB time and delete each file at the end of your series.

The [Shared configuration](../tests/contract/config.json) with concurrence 1 and report `metrics`. The dispatcher counts the elements and the program checks the state and total inserted. It is not written in a database.

- `seconds` and `rowsPerSecond` cover the start of the executable, reading, validation, classification, exchange JSONL, Java processing and reporting. Excludes generation of CSV and start of the JVM. This test alone does not isolate the cost of serialization.
- `jvmCpuSeconds` measures time of CPU accumulated Java process during execution.
- `peakHeapPoolMiB` adds the maximum use of the heap regions reinitiated for each case. It is an approximate point because the peaks can occur at different moments.
- `jvmGcMs` sum the collection time recorded by the JVM. It may include concurrent work. To study individual breaks in JDK 21, add `-Xlog:gc*:file=target/gc.log` to Java command and check the pause entries.

The last three metrics exclude the Rust process. This series does not measure total resident memory or CPU The same environment and scope should be maintained when comparing transport.

## Repeat from the root

Example for PowerShell with JDK 21, Maven, Rust and pnpm. The client and contract tests were also run with Java 8. In other systems adjust the classpath separator and the executable extension.

```powershell
cargo build --release --locked -p ferron-engine --bin ferron-worker
cargo test --locked -p ferron-engine --test worker_protocol
pnpm install --frozen-lockfile
pnpm build
pnpm typecheck
pnpm test
mvn -f java/pom.xml clean package dependency:copy-dependencies
New-Item -ItemType Directory -Force target/phase1 | Out-Null
$worker = 'target/release/ferron-worker.exe'
$cp = 'target/phase1;java/target/classes;java/target/dependency/*'
javac --release 8 -cp $cp -d target/phase1 java/ContractTest.java scripts/JsonlBenchmark.java
java -cp $cp ContractTest $worker
java -Xms128m -Xmx512m -cp $cp JsonlBenchmark $worker
```

Only the last line runs the twelve measurements. To compile directly with JDK 8, omit `--release 8`. The cases of [Java](../java/ContractTest.java) and [TypeScript](../tests/contract.integration.test.ts) use the same expected inputs and results. TypeScript access the engine by Node-API without running the auxiliary program [contract](protocol.md) to implement an independent client.
