# Ferron Java SDK for CSV microservices

**Status — [SDK-01 completed on Windows x64 with JDK 8](java-sdk-baseline.md). [SDK-02 completed](#sdk-02-implementation-record). [SDK-03 completed](java-sdk-typed.md). SDK-04 through SDK-11 are planned.** This plan extends the [Java client](../java/src/main/java/ferron/Ferron.java) and its [Maven project](../java/pom.xml). Phase numbers are local to the SDK. The typed API is available in the source tree. Maven publication and platform certification remain pending.

## Goal and compatibility

A Java 8+ application should be able to add a Maven dependency, process a local CSV in bounded batches and decide what to do with each batch. The application owns authentication, tenant authorization, storage, transactions and idempotency. The SDK owns worker selection, process lifetime, protocol validation and delivery. Rust owns CSV parsing and business rules. Pentaho, Node.js, Spring and a database are optional consumers or integrations.

Keep both `Ferron.executeBatch` overloads, the Gson contract, `Chunk`, `Dispatcher`, object JSON Lines and positional v1. Keep explicit worker paths available to trusted deployment code. Preserve current defaults of concurrency 1 and FAIL_FAST. Protect Pentaho's existing package-level integration and TypeScript behavior with regression tests. Additive APIs can offer stricter policies. Document any incompatible change separately.

## Implementation phases

Each phase includes unit tests in the same change. The exit checks below are required evidence for this plan.

| Phase | Deliverable | Exit checks |
|---|---|---|
| SDK-01 | Establish the baseline and threat model. Inventory trusted configuration, untrusted CSVs, worker artifacts, logs and dispatcher effects. Bring [contract checks](../java/ContractTest.java) and [smoke checks](../java/Smoke.java) into the Maven test lifecycle while preserving current launchers. | Record the public API and current outcomes for both formats, empty files, invalid rows and dispatcher failures. Run the existing Java, TypeScript and Pentaho checks before refactoring. Record environment gaps. |
| SDK-02 | Separate orchestration, file policy, process execution, protocol codecs and reporting behind the existing facade. Keep new components internal until tested. | A fake worker can complete a session without a real process. Both real formats still produce the baseline results. The core dependency tree excludes PDI, JDBC drivers and Spring. |
| SDK-03 | Add a typed Java 8 API for immutable job options, schema, batch results and error categories. Supply adapters for existing Gson callers. | Invalid options fail before starting a process. Tests cover missing fields, invalid sizes, null values, mutable inputs, schema order and unknown protocol versions. Compile an unchanged legacy consumer. |
| SDK-04 | Add file and configuration policies for services. Resolve inputs under a trusted per-job directory, check links and regular files, and use private staging when the source can change. Bound upload bytes, rows, columns, field length and batch size at the layer that reads each value. | Reject out-of-scope paths, link escapes, non-files and excessive inputs. Test exact boundaries, concurrent jobs and cleanup. Document which limits require worker changes. Reject unsupported mandatory limits. |
| SDK-05 | Package a version-matched worker for each supported OS and CPU. Resolve it offline from Maven artifacts or an administrator-provided location. Verify trusted provenance and integrity before launch. | Test missing, corrupted, wrong-platform and mismatched workers. Concurrent extraction uses a private directory, atomic publication and safe permissions. No executable comes from request data, the current directory or an implicit network download. |
| SDK-06 | Harden process and protocol handling. Use argument arrays, minimal environment, a controlled working directory and bounded, redacted diagnostics. Limit message bytes before decoding and validate message structure, actions, sequence, widths and acknowledgements. | Fake workers emit truncated, oversized, malformed and out-of-order messages, excessive stderr, missing reports and nonzero exits. No invalid batch reaches the dispatcher. Test paths with Unicode and spaces. |
| SDK-07 | Add configurable admission limits, deadlines, cancellation and bounded shutdown. Keep one outstanding batch per worker. Coordinate independent jobs without sharing mutable state. | Cancel during startup, blocked reads, dispatch and shutdown. Verify worker termination, stream closure, interrupt handling and permit release. Define cooperative callback cancellation and test a callback that ignores interruption. |
| SDK-08 | Define failure and recovery semantics. Separate rejected records, pre-dispatch failures, successful acknowledgements and unknown outcomes. Provide optional metrics and structured errors without row contents. | Simulate a commit followed by a lost acknowledgement. Report uncertainty without automatic replay. Demonstrate an application-owned idempotency key across retries. Assert that sample secrets and CSV values never appear in default diagnostics. |
| SDK-09 | Provide a standalone Java example and an optional microservice example with bounded uploads, worker admission, job cancellation and cleanup. Document application-side access controls. | A clean consumer builds from a local Maven repository and processes a CSV without Rust tooling, Node.js, Pentaho or a database. Verify simultaneous tenants cannot read each other's files or reports. |
| SDK-10 | Validate compatibility and performance. Test the packaged artifacts across the matrix below, compare both transports and check long-running behavior. | Publish measured runtimes, memory, throughput, failures and cleanup outcomes. Compare identical data and limits against SDK-01. Mark unexecuted combinations as pending. |
| SDK-11 | Prepare a release candidate with Maven metadata, sources, Javadoc, licenses, dependency inventory, signed artifacts, checksums, migration guide and security reporting instructions. | Verify reproducible inputs, scan dependencies and secrets, resolve blocking findings, check signatures and install from staging into a clean consumer. Publish only after release approval. |

## SDK-02 implementation record

The [Ferron facade](../java/src/main/java/ferron/Ferron.java) keeps the two public entry points and the existing package-level hooks. All extracted classes remain package-private. Each call owns its worker connection and positional column state.

| Component | Responsibility |
|---|---|
| [BatchConfiguration](../java/src/main/java/ferron/BatchConfiguration.java) | Copy and validate options before launching a worker. |
| [WorkerCommand](../java/src/main/java/ferron/WorkerCommand.java) | Build separate executable, CSV and flag arguments while preserving relative CSV paths. |
| [LocalWorker](../java/src/main/java/ferron/LocalWorker.java) | Start the child, expose the tracking callback, write UTF-8 requests, check exit status and close resources. |
| [JsonLines](../java/src/main/java/ferron/JsonLines.java) | Decode the default response format. Existing custom decoders remain injectable. |
| [BatchRows](../java/src/main/java/ferron/BatchRows.java) | Read the optional header, map positional rows or pass direct rows to PDI. |
| [Acknowledgement](../java/src/main/java/ferron/Acknowledgement.java) | Translate dispatcher counts, exceptions and interrupts into the existing protocol behavior. |
| [BatchSession](../java/src/main/java/ferron/BatchSession.java) | Coordinate configuration, dispatch, acknowledgements and the final report through a launcher and connection interface. |

The [session tests](../java/src/test/java/ferron/BatchSessionTest.java) use an in-memory process. They cover a complete exchange, rejection before launch, invalid headers, unsuccessful exits, interrupted dispatch and decoder setup failures. The [command test](../java/src/test/java/ferron/WorkerCommandTest.java) checks argument boundaries and flag order. Deployments still supply trusted worker and CSV paths. File isolation, worker provenance, message limits and timeouts remain planned controls.

On Windows x64 with JDK 8, Maven passed 13 unit tests and four integration invocations. Comparing the facade and its nested types with `javap -package -s` showed unchanged signatures. The runtime dependency tree contains Gson and its transitive annotations. TypeScript type checking and 24 tests passed, as did PDI Input and Output integration. The MessagePack prototype required rebuilding an older local executable for prefetch. Both prefetch modes and invalid-frame checks passed after rebuilding, with five Rust warnings about the prototype's undeclared `alloc-profile` feature.

For manual compilation include all Java sources in `java/src/main/java/ferron`. Maven consumers keep the same dependency. This phase does not publish a new SDK or update installed plugins.

## SDK-03 implementation record

The [typed Java guide](java-sdk-typed.md) covers builders, report stages and Gson conversion. The two new Ferron.execute methods keep legacy executeBatch calls unambiguous. [Option tests](../java/src/test/java/ferron/BatchOptionsTest.java) cover invalid version, size, null, key and rule inputs, schema order and defensive copies. [Worker tests](../java/src/test/java/WorkerIT.java) check the shared fixture in both formats and compare the typed and legacy reports.

On Windows x64 and Java 8, 19 unit tests and seven integration invocations passed. The unchanged launchers compiled against the SDK-02 JAR and ran with SDK-03. The guide example returned two valid rows and one rejection. TypeScript type checking, all 24 TypeScript tests and both PDI integration suites passed. No service-specific access or quota policy is enabled by this phase.

## SOLID design

| Principle | Design decision | Verification |
|---|---|---|
| Single responsibility | Keep session coordination separate from worker lookup, process I/O, decoding and dispatch. | Codec tests run on streams without launching Rust. |
| Open/closed | Register an additional codec or platform resolver through a small interface. | A test implementation works without editing the session loop. |
| Liskov substitution | Both codecs preserve column order, missing vs null, source positions, actions and failure semantics. | Run the same contract suite against both implementations. |
| Interface segregation | Keep dispatch, cancellation and metrics independent. | A minimal consumer implements only the dispatcher. |
| Dependency inversion | Inject a worker launcher, resolver and clock into orchestration. | Use deterministic fakes for timeouts and process failures, then repeat critical cases with the packaged worker. |

## Test layout and execution

```text
java/
  src/main/java/ferron/       Production API and internal implementations
  src/test/java/ferron/       Unit tests, test doubles and integration tests
  src/test/resources/         Small synthetic CSVs and protocol fixtures
  examples/                   Standalone consumer and optional service
tests/contract/               Shared cross-language fixtures
```

Use a Java 8 compatible test framework. Run unit tests named `*Test` with Maven Surefire and integration tests named `*IT` with Failsafe. Keep test helpers out of production JARs. Use temporary directories and synthetic data. Keep large benchmarks opt-in.

| Command | Expected scope |
|---|---|
| `mvn -f java/pom.xml test` | Fast deterministic unit tests without network, database or installed worker. |
| `mvn -f java/pom.xml verify -Pintegration` | Contract and lifecycle checks with a packaged worker. Fail explicitly when required artifacts are missing. |
| `mvn -f java/pom.xml verify -Pstress` | Repeated workloads, constrained resources and cancellation. Keep reports outside the source tree. |

The unit suite and integration profile are available. The stress profile is planned for SDK-10. See the [current Java instructions](../README.md#java-8) and [client comparison](clients.md).

## Release gates

- **Compatibility.** Target Java 8 bytecode and APIs. Exercise JDK 8, 11, 17, 21 and 25 where available on Windows x64, Linux x64/ARM64 and macOS Intel/Apple Silicon. Record the actual JDK, OS and CPU for every run. Separate compilation, worker smoke tests and full SDK integration results.
- **Security.** Keep secrets and raw exception details out of logs and child environments. Use an independently trusted release key or approved artifact repository. Pair SDK limits with deployment-level CPU, memory, disk and process quotas. Test that failure paths cannot bypass the configured policy.
- **Correctness.** Compare shared fixtures across clients. Verify counts, ordering and payloads. Reject incomplete reports. Acknowledged delivery and durable storage have different meanings. A batch ID alone is not a durable retry key.
- **Performance.** Start with 250,000 rows and repeat finalists on the [two-million-row Customers file](pentaho-plugins.md#test-data-and-metrics). Include wide fields, Unicode, 0%, 1% and 10% rejections, slow dispatch and parallel jobs. Warm up, alternate order and record at least three measured runs per case. Report median throughput, p95 batch latency, JVM heap, worker RSS, CPU, process count and cleanup time separately. Agree on regression limits from the baseline before optimizing.

**Next milestone.** SDK-04 will enforce file and configuration policies for services. Start automatic worker distribution only after the trust boundaries and file policies are defined.
