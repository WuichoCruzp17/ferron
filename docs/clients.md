# Client comparison

The three clients processed the same 100,000-row UTF-8 CSV in three rounds on Windows x64.
Each round rotated the starting order. Every run returned `COMPLETED` and 100,000 inserted
rows. The dispatcher counted records without writing to a database.

| Client | Connection | Median seconds | Median rows/s |
| --- | --- | ---: | ---: |
| TypeScript on Node.js 24 | Node-API | 1.7139 | 58,345 |
| Java 21 | JSON Lines, objects | 1.5882 | 62,963 |
| Python 3.12 | JSON Lines, objects | 1.8512 | 54,019 |

[All nine measurements](clients.csv) include client startup, module loading, CSV processing,
reporting and process exit. Java and Python also start a local Rust process. The CSV is created
before timing, the OS file cache is shared, and each client process runs once per invocation.
The JVM uses a 128–512 MiB heap. Each run uses batches of 1,000 rows, concurrency 1,
`metrics` mode and 8-byte notes. The [fixture](../tests/contract/config.json) supplies the
remaining settings.

Individual times varied substantially. These observations describe cold application launches
on one machine. They cannot predict performance in long-running applications or isolate the
cost of a particular transport. For a native adapter evaluation, compare the same language
and workload with and without the worker, including repeated runs in a warm process.

## Reproduce on Windows

Use JDK 21, Maven, Node.js 24, pnpm, Rust and a Python environment with the
[local wheel installed](../python/README.md). Run from the repository root:

```powershell
pnpm install --frozen-lockfile
pnpm build
cargo build --locked --release -p ferron-engine --bin ferron-worker
mvn -f java/pom.xml clean package dependency:copy-dependencies
New-Item -ItemType Directory -Force target/clients | Out-Null
$cp = 'target/clients;java/target/*;java/target/dependency/*'
javac --release 8 -cp $cp -d target/clients scripts/clients/Compare.java
python scripts/clients/compare.py target/release/ferron-worker.exe $cp
```

The [comparison script](../scripts/clients/compare.py) starts the installed Python client,
the [Java client](../scripts/clients/Compare.java) and the [compiled TypeScript API](../scripts/clients/compare.mjs).
These tools are only needed to reproduce the comparison.
