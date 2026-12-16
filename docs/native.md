# In-process transport experiments

These prototypes run the existing CSV engine in a Java or Python process. The Rust workspace
under [scripts/native](../scripts/native) is independent of the Node build. Neither native
library is required by the normal Java JAR, Python wheel or npm package.

## Results

| Client | Rows | Worker median | Native median | Time reduction |
| --- | ---: | ---: | ---: | ---: |
| Java 21 with JNI | 1,000 | 42.873 ms | 15.854 ms | 63.0% |
| Java 21 with JNI | 1,000,000 | 8.401 s | 7.925 s | 5.7% |
| Python 3.12 with PyO3 | 1,000 | 21.800 ms | 9.694 ms | 55.5% |
| Python 3.12 with PyO3 | 1,000,000 | 8.832 s | 8.100 s | 8.3% |

The larger relative savings came from small jobs where worker startup accounts for more
of the total time. JNI was slower than the worker in one of the three million-row pairs.
The results support further testing for frequent short jobs. Keep the worker as the default
until the native binaries have been validated for each supported platform and runtime.

Each language used its existing object-based JSON worker as the baseline. Both routes
ran the same Rust engine, decoded JSON objects, called a synchronous counting dispatcher
and checked the completed status and inserted count. The worker route starts one process
per job. Native calls cross a language boundary in the same process. Both still serialize
the work and report and parse the acknowledgements.

[Raw measurements](native.csv) cover Windows x64, a Ryzen 5 2600, Java 21 with a 128–512 MiB
heap and CPython 3.12. Each language ran in one warm process. Each input had a numeric ID,
a fixed name and an 8-byte note. The batch size was 1,000, concurrency was 1 and reporting
used metrics. Each size had one unrecorded warm-up pair followed by three pairs with
alternating order. CSV generation and runtime startup are excluded. Some other development
tasks ran during the measurements. These results are indicative and do not measure database
latency, performance on other platforms or the cost of serialization in isolation.

## Ownership and failures

- Each invocation owns a Rust session on the calling thread. Returning or unwinding drops
  the engine and its CSV reader. No session pointer crosses into the application.
- JNI uses a private, JVM-owned writable direct buffer per execution. The bridge grows
  it when needed. Rust checks its capacity and copies the JSON batch into it while holding
  a local reference. The address is valid for that copy only. Java decodes owned Gson
  objects before calling application code. A local JNI frame releases temporary references
  after each dispatch. JVM reclamation of the direct buffer is asynchronous.
- PyO3 releases the GIL while opening and polling the engine. The callback receives Python-owned
  bytes. Decoded dictionaries can be retained beyond the callback, as can the Java objects.
  Keeping them consumes application memory. Neither adapter is zero-copy.
- Dispatcher exceptions use the same completion semantics as the worker clients. Rows may have
  status `UNKNOWN`. Java interruptions and Python keyboard interrupts propagate after cleanup.
  Confirm external effects before retrying. Native code shares the host process and fault domain.
  Use the worker for process isolation.

## Stability checks

The contract tests covered validation, Unicode, dispatcher errors and a missing source. An
interrupt test exercised early exit. Each native adapter ran 2,000 short sessions alternating
success and dispatcher failure, followed or preceded by a 100,000-row session with a batch size
of one. Tests checked the live Rust session counter returned to zero. Python verified that weak
references to the short-lived chunks cleared. Java 8 and 21 ran with JNI checks, a 128 MiB heap
limit and an 8 MiB direct memory limit. The JVM reported 902 direct-buffer bytes after the
explicit GC observation in each run. The measurement covers the JVM's direct buffer pool.
These checks cannot rule out every native allocation leak.

Java 8 emitted JNI warnings in system initialization and network interface discovery during
temporary file creation. The worker-only control reproduced the same warnings without loading
Ferron's JNI library. Java 21 completed without those warnings.

## Reproduce locally

Run in PowerShell from the repository root with JDK 21, Maven, Rust and a Python 3.12 virtual
environment containing the [local Python client](../python/README.md). Use matching x64 runtimes.
The PyO3 extension is built for the selected Python interpreter. Keep both native modules paired
with their source revision.

```powershell
cargo build --locked --release -p ferron-engine --bin ferron-worker
mvn -f java/pom.xml clean package dependency:copy-dependencies
$env:PYO3_PYTHON = (Get-Command python.exe).Source
$env:FERRON_WORKER = (Resolve-Path target/release/ferron-worker.exe).Path
cargo build --locked --release --manifest-path scripts/native/Cargo.toml --target-dir target/phase5
Copy-Item target/phase5/release/ferron_pyo3.dll target/phase5/ferron_pyo3.pyd -Force
$env:PYTHONPATH = (Resolve-Path target/phase5).Path
$cp = 'target/phase5;java/target/*;java/target/dependency/*'
$sources = (Get-ChildItem scripts/native/java/*.java).FullName
javac --release 8 -encoding UTF-8 -cp $cp -d target/phase5 java/ContractTest.java scripts/JsonlBenchmark.java $sources
java -Xcheck:jni -Xmx128m -XX:MaxDirectMemorySize=8m '-Djava.library.path=target/phase5/release' -cp $cp NativeTest $env:FERRON_WORKER
python scripts/native/python/test_native.py -v
java -Xms128m -Xmx512m '-Djava.library.path=target/phase5/release' -cp $cp NativeBenchmark $env:FERRON_WORKER
python scripts/native/python/benchmark.py
```

For the Java 8 test, use its `java.exe` for the NativeTest command. See the [JNI benchmark](../scripts/native/java/NativeBenchmark.java) and [PyO3 benchmark](../scripts/native/python/benchmark.py) for invocation examples. The Java prototype uses package-private helpers and the Python prototype uses internal client functions. Both are experimental interfaces.
