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

![Median worker and native times for Java and Python at two job sizes](native-times.svg)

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

## How the two routes work

### Worker process

```mermaid
flowchart TB
    subgraph app["Application process"]
        A["Java or Python dispatcher"] <--> B["Ferron client"]
    end
    subgraph worker["Separate ferron-worker process"]
        C["Rust engine"] --> D["Validate rows and apply rules"]
        D --> C
    end
    B -->|"stdin · configuration and acknowledgements"| C
    C -->|"stdout · batches and final report"| B
    E[("CSV file")] --> C
```

The client starts a worker for each job. The worker reads the CSV and waits for a
dispatcher acknowledgement before sending the next batch.

### Native execution

```mermaid
flowchart TB
    subgraph host["Single application process"]
        A["Java or Python dispatcher"] <--> B["JNI for Java or PyO3 for Python"]
        B <-->|"Batch data and acknowledgements"| C["Rust engine"]
        C --> D["Validate rows and apply rules"]
        D --> C
    end
    E[("CSV file")] --> C
```

The native adapter calls Rust inside the host process. Both prototypes still encode
and decode JSON batches. The worker startup cost disappears from each invocation.

## Choosing between worker and native

**Use the worker by default** for Java and Python. It keeps the engine in a separate
process and lets different clients use the same executable. Consider testing native
execution when an application runs many short jobs and startup time matters.

| Decision factor | Worker | Native (JNI or PyO3) |
| --- | --- | --- |
| Startup | Starts a new process for each job. | Loads the library into the host runtime and avoids launching a worker for each job. |
| Data transfer | Exchanges JSON over standard input and output. | Uses in-process calls. JSON encoding, decoding and copying still take time. |
| Failure isolation | A worker crash interrupts the job. The host can handle the failure and start another worker. | A fatal native fault can terminate the JVM or Python interpreter. |
| Deployment | Ship a worker executable for the target OS and architecture. | Build and validate a library for the host runtime, OS and architecture. |
| Integration | New languages can implement the documented worker protocol. | Each runtime needs its own bindings and memory management. |
| Availability | Default in the Java and Python clients. | Experimental builds under `scripts/native`. |

For a future Pentaho Data Integration step, start with the worker to isolate engine
failures from the JVM running the transformation. If profiling shows that repeated process
startup matters, compare JNI on the same transformation, including downstream steps.
The counting dispatcher in these tests excludes JDBC writes, HTTP calls and Pentaho processing.

## Reading the results

| Column | Meaning |
| --- | --- |
| Client | The host language and version. JNI is the Java native adapter and PyO3 is the Python adapter. Both routes run the same Rust engine. |
| Rows | Total CSV data rows per job. With 1,000 rows per batch, these inputs produced one batch or 1,000 batches. |
| Worker median | The middle of three elapsed times for a complete job through the external worker, including worker startup. |
| Native median | The middle of three elapsed times for the same job inside the already running JVM or Python interpreter. |
| Time reduction | Percentage of the worker median saved by native execution. Positive values mean less elapsed time. Negative values mean the worker was faster. |

### Time reduction

Use the same unit for both medians. The worker is the baseline.

$$
\text{Time reduction} = \frac{T_{\mathrm{worker}} - T_{\mathrm{native}}}{T_{\mathrm{worker}}}\times 100\%
$$

For one million Java rows, the unrounded medians in seconds give

$$
\frac{8.401067 - 7.924981}{8.401067}\times 100\% \approx 5.7\%
$$

That saves about **476 ms per job**.
For 1,000 Java rows, the reduction was **63.0%** but the absolute saving was only **27 ms**.
Use the absolute saving and the number of jobs to estimate the impact on your application.

### Throughput

Divide the total row count by the unrounded median in seconds from the [raw measurements](native.csv).
The rates below include per-job overhead and are rounded to the nearest row per second.

| Client | Rows | Worker rows/s | Native rows/s |
| --- | ---: | ---: | ---: |
| Java | 1,000 | 23,325 | 63,076 |
| Java | 1,000,000 | 119,032 | 126,183 |
| Python | 1,000 | 45,872 | 103,157 |
| Python | 1,000,000 | 113,225 | 123,455 |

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
