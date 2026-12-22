# SDK-01 · Java CSV client baseline and threat model

**Completed on Windows x64 with Oracle JDK 8u202, Maven 3.9.16 and Node.js 24.22.3.** This is a functional baseline for the [Java SDK roadmap](java-sdk-roadmap.md). The security controls in later phases remain open. The production Java source, worker protocol, TypeScript API and Pentaho plugins are unchanged.

## Reproduce from the repository root

Use JDK 8 and Maven 3.9. Maven resolves dependencies on the first run. The unit suite requires neither a worker nor a database.

```sh
mvn -f java/pom.xml clean test
cargo build --release --locked -p ferron-engine --bin ferron-worker
mvn -f java/pom.xml clean verify -Pintegration
```

The integration profile runs from the repository root. It expects `target/release/ferron-worker` on Unix or `target/release/ferron-worker.exe` on Windows. To reuse a trusted build, skip Cargo and add `"-Dferron.worker=/absolute/path/to/ferron-worker"` to the verify command. Never take this setting from an upload or request.

Surefire runs [unit tests](../java/src/test/java/ferron/FerronTest.java). Failsafe runs [WorkerIT](../java/src/test/java/WorkerIT.java), which calls the unchanged [Smoke](../java/Smoke.java) and [ContractTest](../java/ContractTest.java) launchers with assertions enabled. The smoke test prints an expected missing-file diagnostic. Check the Maven result and XML reports under `java/target/surefire-reports` and `java/target/failsafe-reports`. The test timeout protects the build only.

## Public contract before refactoring

The [current facade](../java/src/main/java/ferron/Ferron.java) exposes two static calls returning a Gson JsonObject and declaring IOException and InterruptedException.

```java
Ferron.executeBatch(Path worker, Path csv, JsonObject options, Ferron.Dispatcher dispatcher)
Ferron.executeBatch(Path worker, Path csv, JsonObject options, Ferron.Format format, Ferron.Dispatcher dispatcher)
```

- The first overload uses `OBJECTS`. The second also accepts `POSITIONAL_V1`. Both expose object items to the callback.
- `Chunk(String chunkId, long sequence, String action, JsonArray items)` exposes `chunkId()`, `sequence()`, `action()` and `items()`. The returned Gson array is mutable.
- `Dispatcher.dispatch(Chunk)` returns a long and can throw Exception. A successful response uses `resultCount` for API and `affectedRows` for mutations. Negative counts and ordinary callback exceptions produce a failed acknowledgement. InterruptedException propagates.
- The configuration is copied, version is set to 1, concurrency must be 1, and omitted rules and error policy default to an empty list and FAIL_FAST. Processing is synchronous with one child process per call.
- Preserve the package-level hooks used by Pentaho while separating internals. The SDK JAR has a Gson runtime dependency and does not bundle Rust, JUnit, PDI or JDBC drivers.

## Observed behavior

The [shared fixture](../tests/contract/expected.json) covers both formats and both report modes, full and metrics. The equivalence check also compares source positions, reordered columns, actions, absent values vs explicit JSON null, and reports excluding duration.

| Scenario | Expected outcome |
|---|---|
| Zero bytes or header only, both formats | COMPLETED, zero reads, zero chunks, no callback |
| Two valid IDs with batch size one | Ordered delivery of IDs 1 and 2, two inserted rows reported |
| Shared validation case | PARTIAL_SUCCESS, three read, two inserted, one rejected |
| Dispatcher throws during the first two-row batch | PARTIAL_SUCCESS, two read, zero confirmed inserts, two UNKNOWN, one failed chunk |
| Missing CSV | IOException before dispatch |
| Missing worker in the integration profile | Build fails during setup with the required path. Unit tests remain independent. |

The reported insert counts in these fixtures come from test dispatchers. They do not establish database durability.

## Verification record

| Check | Result |
|---|---|
| Maven clean verify with integration, repeated offline after dependency resolution | Six unit tests and four integration invocations passed, none skipped. The four include the two launchers and one empty-input test per format. |
| Negative control with `-Dferron.worker=target/sdk01-absent` | Unit suite passed. Integration failed as expected. Clean verification with the normal worker then passed. |
| JAR inspection | Only Ferron classes and Maven metadata, no test classes |
| `npm run typecheck` and `npm run test:typescript` | Type check passed and 24 tests passed across three files |
| Windows PDI 8.3 with `pentaho/build.ps1 -Test` | Input integration passed |
| `py -3.12 -B scripts/pdi/test_output.py --integration` with PDI_HOME and JAVA_HOME | Output integration passed, including native and Ferron CSV round trips |

The Windows release worker had SHA-256 `1314b884259246311d10d389a3ee547734c4c99ef0278baa39f7e8e0472efa71`. This identifies the tested binary. It is not a release signature. Other JDKs, operating systems, load tests and live database writes were outside this run. See [earlier client measurements](clients.md) for historical context.

## Threat model and open controls

The service authenticates the caller and authorizes the job. Treat the CSV and its file name as untrusted. Keep deployment settings, worker selection, schemas, routing rules and destination credentials under application control. A dispatcher may have irreversible external effects.

| Boundary | Current implementation and risk | Planned control and verification |
|---|---|---|
| Service to file system | The caller supplies a Path. There is no per-job root policy. A path or link could select another tenant's file. | SDK-04 and SDK-09. Private staging, tenant isolation, file checks and size limits. Verify path escapes and cleanup. |
| Deployment to child process | ProcessBuilder uses separate arguments but accepts the supplied executable and inherits the environment. The child can access service credentials. | SDK-05 and SDK-06. Pin and verify the worker, restrict environment and service permissions. Test mismatched artifacts and sentinel secrets. |
| CSV and worker output to JVM | JSON Lines uses readLine before parsing. Positional schema and row widths are checked, but message bytes and total memory are unbounded by this API. | SDK-04 and SDK-06. Enforce limits before allocation and validate frames before dispatch. Test oversized and incomplete responses. |
| Worker to logs and caller | stderr is inherited. Callback exception text is sent back to the worker. Reports or logs may reveal record values or credentials. | SDK-06 and SDK-08. Limit diagnostics and redact by default. Check logs, exceptions and reports for synthetic sensitive values. |
| Concurrent requests to service | Reads, callbacks and process waits may block. The finally block requests forced termination of a live child, but there is no service deadline or global admission limit. | SDK-07. Bound jobs and deadlines, test cancellation and verify release of processes, streams and permits. |
| Callback to external destination | A write may succeed before its acknowledgement is lost. A repeated chunk ID can refer to a different job. | SDK-08. Preserve unknown outcomes, reconcile before replay and test application-owned idempotency keys. |

Until those controls exist, restrict jobs to trusted deployment configuration and isolated inputs. Avoid logging raw reports and do not retry an unknown outcome automatically. SDK-02 should preserve this baseline while extracting responsibilities.
