# Ferron for Pentaho Data Integration

**First experimental release · 0.1.0-experimental**

Both plugins are experimental. The main benchmarks used Windows x64, PDI 8.3 and Java 8. Database Output still needs testing on more databases. Seeing a connection in Spoon does not establish support for every data type, driver or write mode.

Use **Ferron CSV Input → Table Output** to keep an existing database writer. Use **CSV File Input → Ferron Database Output** to keep an existing reader. Any PDI step that produces compatible typed rows can feed the writer. Change one step at a time when comparing the plugins.

## Downloads

Choose the Input ZIP for the machine running the transformation. Output uses one Java 8 package across platforms and relies on the JDBC driver in Pentaho.

| Platform | Ferron CSV Input | Ferron Database Output |
|---|---|---|
| Windows x64 | [Windows x64 ZIP](../releases/pentaho/0.1.0-experimental/ferron-input-windows-x64.zip) | [Java ZIP](../releases/pentaho/0.1.0-experimental/ferron-output-java8.zip) |
| Linux x64 | [Linux x64 ZIP](../releases/pentaho/0.1.0-experimental/ferron-input-linux-x64.zip) | [Java ZIP](../releases/pentaho/0.1.0-experimental/ferron-output-java8.zip) |
| Linux ARM64 | [Linux ARM64 ZIP](../releases/pentaho/0.1.0-experimental/ferron-input-linux-arm64.zip) | [Java ZIP](../releases/pentaho/0.1.0-experimental/ferron-output-java8.zip) |
| macOS Intel | [macOS Intel ZIP](../releases/pentaho/0.1.0-experimental/ferron-input-macos-intel.zip) | [Java ZIP](../releases/pentaho/0.1.0-experimental/ferron-output-java8.zip) |
| macOS Apple Silicon | [macOS ARM64 ZIP](../releases/pentaho/0.1.0-experimental/ferron-input-macos-arm64.zip) | [Java ZIP](../releases/pentaho/0.1.0-experimental/ferron-output-java8.zip) |

Use **Download raw file** if GitHub opens a ZIP preview. Compare the downloaded file with [SHA-256 checksums](../releases/pentaho/0.1.0-experimental/SHA256SUMS.txt). The Windows build passed integration tests. The Linux and macOS workers were cross-compiled and their formats checked. The Linux x64 worker also passed a two-row test on Ubuntu under WSL with one accepted row and one rule rejection. Native Spoon testing of these packages is pending. The macOS workers have no Apple Developer ID signature or notarization.

1. Close Spoon and stop jobs using the plugin. Back up any existing plugin directory outside `data-integration/plugins`.
2. Extract each selected ZIP into `data-integration/plugins`. Keep the top-level `ferron-input` and `ferron-output` directories separate. Avoid duplicate JARs from earlier builds.
3. For Input on Linux or macOS, check that the worker is executable. From the PDI directory, run `chmod +x plugins/ferron-input/ferron-worker` if needed. Keep the worker and JAR from the same ZIP.
4. For Output, configure the connection in Pentaho and supply the matching JDBC driver. Restart Spoon and test a small file and an isolated table before using real data.

The [Output installer](../install-ferron-output.sh) can also back up and install the release from the repository root.

```bash
bash install-ferron-output.sh releases/pentaho/0.1.0-experimental/ferron-output-java8.zip
```

Set `PDI_HOME` to the PDI directory on Linux, macOS or a custom Windows installation. The Windows default is `C:/data-integration`.

## Test data and metrics

The performance file comes from [Datablist's sample CSV collection](https://www.datablist.com/learn/csv/download-sample-csv-files). We used **Customers, 2,000,000 records**, stored locally as `docs/customers.csv`. The header does not count as a customer. The length checks and smaller database tests use separate samples as described below.

| PDI type | Source columns |
|---|---|
| Integer | Index |
| String | Customer Id, First Name, Last Name, Company, City, Country, Phone 1, Phone 2, Email, Website |
| Date with `yyyy-MM-dd` | Subscription Date |

Keep telephone numbers as strings to preserve leading zeros, extensions and punctuation. The twelve source columns are independent of Ferron's diagnostic fields.

- **Elapsed time** covers the whole transformation. Steps overlap, so adding step durations would overstate the time.
- **Rows/s** equals rows divided by elapsed seconds. For three rounds we use the median time. For two rounds we divide total rows by total elapsed time.
- **Time change** equals `100 × (Ferron time / native time − 1)`. Negative values mean Ferron finished sooner.

Compare results within a series. Worker versions, batch sizes, JVMs and commit intervals changed across phases. A few local runs cannot establish a universal winner.

## Ferron CSV Input vs CSV File Input

The read-only tests end at Dummy. The last pair uses the same native Table Output step with a commit interval of 1,000 rows, so it includes PostgreSQL writes.

| Series and destination | Reader | Rounds (s) | Median (s) | Rows/s | Time change |
|---|---|---|---:|---:|---:|
| 14 · Dummy | CSV File Input | 7.932 / 7.749 / 7.674 | 7.749 | 258 098 | Reference |
| 14 · Dummy | Ferron JSON, 500 | 12.577 / 10.200 / 11.098 | 11.098 | 180 213 | +43.2 % |
| 14 · Dummy | Ferron FTB1, 500 | 8.472 / 8.199 / 8.250 | 8.250 | 242 424 | +6.5 % |
| 20 · Dummy | CSV File Input | 7.755 / 7.525 / 7.882 | 7.755 | 257 898 | Reference |
| 20 · Dummy | Ferron FTB1, 650 | 6.717 / 6.785 / 6.996 | 6.785 | 294 768 | −12.5 % |
| 20 · PostgreSQL | CSV File Input | 52.663 / 56.840 / 61.859 | 56.840 | 35 186 | Reference |
| 20 · PostgreSQL | Ferron FTB1, 650 | 53.819 / 53.444 / 53.758 | 53.758 | 37 204 | −5.4 % |

The native reader won [phase 14](../pentaho/PERFORMANCE.md#phase-14--packaged-plugin-and-native-csv-input). After Rust optimizations, Ferron finished first in all three [read-only rounds](benchmark/phase20-input.csv) and two of three [PostgreSQL rounds](benchmark/phase20-postgres.csv), excluding warm-up. Both the engine and batch size changed. The read-only verification compared ordered hashes of all twelve typed fields. PostgreSQL checks used row counts and a sum of row hashes, which cannot prove exact equality.

### Recommended Input settings

| Setting | Starting point |
|---|---|
| Schema | Use **Cargar columnas** (load columns). Check types, nullability and dates because samples can miss unusual values. |
| Transport | Try **FTB1** with **prefetch** for high volume. Keep JSON for compatibility. |
| Input batch | Start with the default `chunkSize=800`. Try 650 to reproduce phase 20. Reduce it for wide rows. |
| Diagnostics | Look for `Ferron transport=FTB1 prefetch=true` in the log and check accepted and rejected counts. |

In separate manual Spoon runs without a database, native took **7.193 s**. Ferron took **5.885 s** at 800, **5.942 s** at 850 and **5.948 s** at 900. These single observations differ by only 63 ms across the three Ferron batch sizes.

**Advantages.** Ferron combines conversion, business rules and traceability by batch ID, sequence, action, source line and rule. It can feed the native writer.

**Trade-offs.** Ferron requires an OS-specific Rust executable. Review mappings for five extra diagnostic fields. The native step has fewer deployment requirements for simple CSVs and was faster in phase 14. It does not apply Ferron's business rules.

## Ferron Database Output vs Table Output

The following tests kept Ferron CSV Input fixed and changed the writer. Each run loaded two million customers into a fresh PostgreSQL 17.11 table with a primary key. Timing includes reading, delivery and writing. The twelve-column verification ran afterwards.

| Series | Writer | Rounds (s) | Reference time (s) | Rows/s |
|---|---|---|---:|---:|
| 22.6 · median | Table Output | 35.826 / 39.720 / 34.734 | 35.826 | 55 825 |
| 22.6 · median | Ferron BATCH | 39.525 / 35.029 / 32.941 | 35.029 | 57 096 |
| 22.6 · median | Ferron COPY per batch | 98.302 / 97.229 / 97.922 | 97.922 | 20 424 |
| 23.11 · single run | Table Output | 35.357 | 35.357 | 56 566 |
| 23.11 · single run | Ferron continuous COPY | 30.587 | 30.587 | 65 387 |
| 23.11 · single run | Ferron BATCH | 47.667 | 47.667 | 41 958 |
| 23.11 · single run | Ferron JDBC per row | 190.186 | 190.186 | 10 516 |
| 23.12 · mean | Table Output, 800 | 37.153 / 38.033 | 37.5930 | 53 201 |
| 23.12 · mean | Ferron BATCH, 800 | 34.783 / 32.187 | 33.4850 | 59 728 |
| 23.12 · mean | Table Output, 10 000 | 31.252 / 37.889 | 34.5705 | 57 853 |
| 23.12 · mean | Ferron BATCH, 10 000 | 31.983 / 28.810 | 30.3965 | 65 797 |

- In [22.6](benchmark/phase22-6-postgres.csv), with input chunks of 650 and commits every 10,000 rows, the 0.797 s median gap between BATCH and Table Output was smaller than run-to-run variation. The earlier COPY implementation issued 200 commands and took much longer.
- In [23.11](benchmark/output-postgres-23-11.csv), with input chunks of 800 and a 10,000-row queue, continuous COPY took **13.5% less time** than Table Output. COPY committed once and Table Output committed every 800 rows. Ferron BATCH took **34.8% longer** than native.
- In [23.12](benchmark/output-postgres-23-12.csv), the second round reversed the order. At 10,000 rows Ferron BATCH reduced mean time by **12.1%**, though each writer won one round. Both used pgJDBC with `reWriteBatchedInserts=true`.

### Tested databases and limitations

The large native comparisons above cover PostgreSQL. Evidence for other engines is narrower.

| Tested engine | Scope |
|---|---|
| PostgreSQL 17.11 | Full loads, BATCH, JDBC, COPY, native comparisons, content checks, rollback and length checks. |
| MySQL 8.2.0 and MariaDB 11.4.5 | Inserts, rollback, LOCAL INFILE permissions, lengths and [writer timings](benchmark/phase22-12-times.csv). |
| SQL Server 17.0.1000.7 | [Bulk Copy and BATCH](benchmark/phase22-13-sqlserver.csv) in session-local tempdb tables, types, constraints, rollback and lengths. |
| H2 1.2.131, HSQLDB 2.3.2 and Derby 10.14.2 | [JDBC insert and rollback checks](benchmark/phase22-11-output.csv) and Unicode lengths. |
| SQLite 3.7.2 and 3.42.0 | Insert and rollback checks. The original native case on 3.7.2 did not support the tested type. A text variant passed. |

**Pending live validation.** Oracle checks covered driver API detection and simulated length metadata. No live Oracle load is claimed. Other databases remain unverified. See the [Output test history](database-output-roadmap.md) for type and engine limitations.

Local **10,000-row** tests measured three rounds of Ferron BATCH and BULK. Median times in milliseconds were 1,740.069 / 220.923 for MySQL, 66.058 / 63.138 for MariaDB and 244.316 / 136.964 for SQL Server. These tests excluded CSV parsing and Table Output. Tables and drivers differed across engines.

### Recommended Output settings

| Scenario | Starting point and precautions |
|---|---|
| First connection | Reuse Pentaho's JDBC connection. Try **Test**, **Get fields** and **Check mode** on an isolated table. Check what AUTO selected. For a repeatable baseline, select BATCH with 1,000 rows. |
| PostgreSQL batches | Try BATCH at 10,000 rows, a 10,000-row PDI queue and `reWriteBatchedInserts=true`. Reduce the batch to limit memory use and rollback scope. Input chunk size is independent. |
| PostgreSQL full load | Try BULK, **Stream commit (rows) = 0**, 256 KiB, CSV COPY and double buffering off. A failure may require replaying the entire transaction. For partial commits try 100,000 rows and plan recovery first. |
| Oversized strings | Enable length checks only on bounded columns. The first violation rejects the row. Connect a Pentaho error hop to retain it. Otherwise the step counts and discards it. |
| Existing data | Keep **Truncate table** off. Enabling it removes existing rows before writing. Some databases commit that operation immediately. |

[Phase 24.8](benchmark/output-length-24-8.csv) used 250,000 rows per load and three 64-character columns. Enabling checks on clean data changed median BATCH time from 3.993 to 3.919 s and binary COPY from 3.076 to 3.275 s. Across 30 loads, 7,185,000 rows were written and 315,000 rejected, including 150,000 routed to an error hop. Rejecting rows also reduces the amount written.

**Advantages.** Ferron accepts rows from native steps, supports specialized bulk writers, controls commit intervals and can filter oversized strings before submitting a batch.

**Trade-offs.** Ferron adds deployment and driver-specific testing. Length checks cannot prevent duplicate keys, constraint violations or every conversion error. Table Output is a simpler baseline for stable jobs and unverified destinations. It won several rounds.

## Repeat the comparison in Spoon

1. Use the same file, types, machine, JVM and rules for each repetition. Record functional differences between readers.
2. Compare readers against Dummy, then the same writer. For writer comparisons, keep the reader fixed and use isolated tables with identical indexes and constraints.
3. Warm up each configuration and alternate order for at least three rounds. Record total time from **Metrics**, counts and errors from **Step Metrics**, the actual mode and the commit interval.
4. Verify all twelve columns, rejected rows and recovery after a failure. Keep slow runs when calculating medians.

See the [Input guide](../pentaho/README.md), [benchmark history](../pentaho/PERFORMANCE.md) and [Output roadmap](database-output-roadmap.md).
