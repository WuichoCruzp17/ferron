# Ferron Database Output · Phases 22 to 24

**Status** - Phases 22.1 to 22.13 completed. 22.14 in local tests. 22.15 and 22.16 validated with H2. 22.17 partial (Windows and Pan in Ubuntu WSL). 22.18, 23.1, 23.2, 23.2.1, 23.2.2, 23.2.3, 23.2.4, 23.3, 23.4, 23.5, 23.6, 23.7, 23.8, 23.9 and 23.10 tested Windows with H2. 23.11, 23.12 and 23.13 tested Windows with PostgreSQL 17. 23.14 tested Windows with H2, 23.15, 23.16, 23.17 and 23.18 tested Windows with PostgreSQL 17. 23.19 tested Windows with H2. 23.20, 23.21 and 23.22 tested Windows with PostgreSQL 17.

Ferron Database Output accepts rows from any PDI step and uses connections configured in Kettle. The Java writer can run independently of Pentaho. This history starts with JDBC batch inserts. See the [experimental downloads and tested databases](pentaho-plugins.md) for the current scope.

## Phase 22.1 completed · Java core

The [Maven project](../java/database/pom.xml) compiles the module [core](../java/database/core/pom.xml) independently. From the root of the repository, with Maven 3.9 and JDK 8 or later, run `mvn -f java/database/pom.xml verify`. After downloading the test units and the Maven plugins, you can repeat with `mvn -o -f java/database/pom.xml verify`.

The initial contract processes a batch of INSERT by call. The caller decides the size of the batch and delivers a list of rows `Object[]`. Each column maps a source index from zero to a destination name. The executor projects the rows in the order of the mapping and retains the null values. The cell references are shared in read-only mode during the call.

```java
// Inside a method receiving the strategy, rows and cancellation signal.
WritePlan plan = new WritePlan("public", "customers", Arrays.asList(
    new WritePlan.Column(0, "source_index"),
    new WritePlan.Column(1, "customer_id")
), WritePlan.Transaction.WRITER_MANAGED);
WriteResult result = new WriteExecutor(strategy).execute(plan, rows, cancelled);
```

The strategy states its compatibility by `supports(plan)`. If a row lacks a required column, the executor rejects the whole batch before calling to `write`. Strategies must check cancellation during batch and before commitment.

| State in WriteResult | Meaning |
| --- | --- |
| `committed` | The writing was confirmed. In a successful batch with WRITER_MANAGED includes all rows. |
| `pending` | The transaction is still open. In a successful batch with CALLER_MANAGED the caller decides whether to confirm or reverse. |
| `rolledBack` | The rollback was confirmed. |
| `unknown` | The adapter could not determine the result. To reconcile with the destination before retrying. |
| `unsent` | The row was never sent to the destination. |

Each row is counted only once. `WriteFailure` it sets out the cause, the reason and the partial counts. In the face of inconsistent counts, the executor marks the whole batch as unknown and avoids sending it back.

The [contract suite](../java/database/core/src/test/java/ferron/database/core/WriteExecutorTest.java) use a simulated strategy. They were verified 10 cases in Windows with Java 8. Integration with PDI and validation in Linux and macOS remain pending.

## Phase 22.2 completed · JDBC batch INSERT

The [adapter JDBC](../java/database/jdbc/src/main/java/ferron/database/jdbc/JdbcBatchWriter.java) is given an open connection of exclusive use during the call. The application retains the responsibility to close it or return it to the pool `java.sql.Types` The driver provides the identifier delimiters. Use the actual name of the schema, table and columns with respect to the capital and the lower. The values are sent as parameters.

```java
// Inside a method receiving Connection connection and List<Object[]> rows.
WritePlan plan = new WritePlan("public", "customers", Arrays.asList(
    new WritePlan.Column(0, "source_index"),
    new WritePlan.Column(1, "customer_id"),
    new WritePlan.Column(2, "subscription_date")
), WritePlan.Transaction.WRITER_MANAGED);
JdbcBatchWriter writer = new JdbcBatchWriter(
    connection, 500, Types.BIGINT, Types.VARCHAR, Types.DATE);
AtomicBoolean stop = new AtomicBoolean();
WriteResult result = new WriteExecutor(writer).execute(plan, rows, stop::get);
```

In this example, 1,200 rows produce three batches JDBC 500, 500 and 200 rows and a single commit. The size of the batch is independent of the reader's batch. The executor projects in memory all the rows of the call. For large files, deliver lists. The previous confirmed calls do not participate in a later roll back.

| Mode | self-commit on entry | When I finish |
| --- | --- | --- |
| WRITER_MANAGED | true | Ferron opens a transaction, confirms or tries to reverse and restores the state after a successful confirmation or rollback. |
| CALLER_MANAGED | fuse | The caller decides the commit or rollback. The accepted batches remain pending. |

If no support is available JDBC for batches or transactions, or the connection mode is incompatible, the writing is rejected before the batch. The cancellation indicator is consulted between rows, before each batch and before confirming JDBC blocked must return before you can observe the cancellation.

In the face of a mistake, consult `WriteFailure.result`. A failure to confirm leaves unknown results even if later attempts are made to reverse. If restoration fails after the commit, the rows remain confirmed. Discard connections to uncertain state and reconcile the destination before retrying. Atomicity requires transactional tables.

The [Suite JDBC](../java/database/jdbc/src/test/java/ferron/database/jdbc/JdbcBatchWriterTest.java) use H2 in memory and simulated driver failures. 13 cases were verified JDBC and 10 of the Windows core with Java 8. H2 and JUnit are used only in tests. Other drivers are still to be validated.

## Phase 22.3 completed · Pentaho connections

`ConnectionResolver` expand the name variables and search the connection first in the transformation and then in the repository. For a file connection the name recorded in Kettle is used. Pentaho provides the connection options and the JDBC driver. The adapter does not store credentials.

`PdiWriteSession` is used with `try-with-resources`. In an individual connection, Ferron manages the transaction and releases the connection when the session is closed. In a transformation with unique shared connections, Pentaho retains the connection and decides whether to confirm or reverse. After a writing failure the session must be ruled out.

### Reproducing the verification

Configure `JAVA_HOME` with JDK and `PDI_HOME` with the Pentaho folder that contains `lib`. From the root of the project run

```sh
mvn -f java/database/pom.xml verify
python scripts/pdi/test_output.py
```

The [integration test](../pentaho/ferron-output/src/test/java/ferron/pentaho/output/PdiWriteSessionTest.java) was run on Windows with Java 8, Pentaho 8.3, H2 in memory and a temporary file repository. It covers variables, transformation and repository connections, absent driver, failed writing, resource closure and confirmation and rollback by Pentaho. Linux, macOS are still to be verified, JNDI, and SSL.

## Phase 22.4 completed · Ferron Database Output

The output step accepts rows of CSV File Input, Ferron CSV Input and other steps of PDI. Execute INSERT by batches. Use the JDBC driver Pentaho. Input plugin is only necessary if the transformation uses it.

### Compilation and installation

With the JDK, PDI and the Maven modules of the previous phase, run `python scripts/pdi/test_output.py`. Yes SWT is on another route, define `SWT_JAR` with the location of `swt.jar`. The script generates `target/pdi-output/ferron-output.zip`. With Spoon closed, remove the ZIP in `plugins` of PDI so that it exists `plugins/ferron-output/ferron-output.jar` next to your folder `lib`. Reset Spoon.

### Configure the step

1. Connect the input to **Output → Ferron Database Output**. It's a final destination.
2. Select a connection, create it or edit it with Spoon controls. **Test** check the connection. The account needs permissions SELECT e INSERT Because Ferron's looking at the guys JDBC with a zero-row query.
3. Write the exact names of the schema and table or use **Schemas** and **Table**. The empty schema uses the default of the connection.
4. Choose **Get fields** To rebuild the mapping. This action replaces the above assignments. Review the coincidences by name, select an input field for each column and leave blank the columns that should generate the base.
5. Adjust **Batch size** (800 by default, independent of the input batch), press **OK** and save the KTR. When changing the table, get the fields back.

Each batch confirmed in an individual connection remains saved if a later batch fails. Check the destination before retrying to avoid duplicates. In shared connections decides Pentaho. The Output counter measures rows delivered to the driver and can precede shared confirmation.

### Verification

Run `python scripts/pdi/test_output.py --integration --ui` with Ferron Input installed and a desk available `--ui` The script copies the plugins to a temporary directory and uses H2 in memory. In Windows, Java 8 and PDI 8.3 The burden of dialogue was verified SWT, The collection and editing of fields and the reopening of the transformation with both readers. Each reader produced three rows with batches of two, including a chain with a coma. Validation in Linux and macOS and testing with external drivers are pending.

### Tune

The box **Tune** When you save it marked, each run with empty data the whole table before writing the first batch. It does not remove duplicates within the file. With empty input it does not run TRUNCATE. A single local copy is required without partitions and out of the preview.

PostgreSQL requires permission TRUNCATE. Not applicable CASCADE or reboot of sequences. The emptying shares the first writing transaction Continuous COPY and interval 0, a failure before confirming also reverse the emptying. With partial confirmations, the already confirmed changes remain. Other engines can confirm TRUNCATE immediately or not admit.

## Phase 22.5 completed · Capacity detection

In **Ferron Database Output → Write mode**, choose the method of INSERT. New steps use AUTO. Transforms and repository inputs without `ferron_write_mode` conserved BATCH. The record indicates the method requested and the method chosen, for example `Ferron INSERT requested=AUTO selected=BATCH`.

| Mode | Behavior |
|---|---|
| AUTO | Find an adapter BULK compatible, then BATCH if the driver declares support and finally JDBC individual. |
| JDBC | Run a INSERT prepared by row. The size of the batch continues to delimit the individual transaction of Ferron. |
| BATCH | Demand batch support JDBC and uses ecuteBatch. |
| BULK | It requires a compatible adapter. The 22.5 phase package does not yet include native adapters. |

Each copy of the step decides when you receive the first row, before the first row INSERT. All modes require transactional support and a compatible self-Commit state. An error during the batch or confirmation stops the writing. No automatic reattempt or change of method. In the face of an uncertain result, reconcile the destination before repeating the load.

Adapters implement `WriteSelection.BulkProvider` and are recorded by `ServiceLoader` in `META-INF/services/ferron.database.jdbc.WriteSelection$BulkProvider`. The selection checks the API directly or by `isWrapperFor` and `unwrap`. The supplier must evaluate the mapping, types and transaction without sending data or closing the connection. An incompatibility must return null. A connection error interrupts the selection.

### Evidence

28 Maven tests (10 core, 13 writer and 5 selection tests) were passed [selection tests](../java/database/jdbc/src/test/java/ferron/database/jdbc/WriteSelectionTest.java) simulate pool and pool API native. After losing confirmation of a real commitment in H2, an attempt and a row were verified. In Windows with Java 8, PDI 8.3 and H2, CSV native used AUTO → BATCH and Ferron Input used JDBC selected in SWT. Both wrote three rows. To repeat, use the commands of phase 22.4 after rebuilding the Maven modules. The real suppliers and tools are pending.

## Phase 22.5.1 completed · Java and Rust to prepare CSV

For phase 22.6 it is recommended to start with direct Java. The step receives values in the JVM and JDBC will consume the result in the same JVM. In this test, preparing and transferring the batches to a persistent Rust process cost more than serializing them in Java. The decision is limited to this output design.

### Results

Median in milliseconds for 240 000 rows. Each profile uses 12 columns and 300 batches of 800. [Individual measurements in nanoseconds](benchmark/output-java-rust-22-5-1.csv).

| Route | Simple text | Complex text | Input and measured work |
|---|---:|---:|---|
| java_direct | 90.80 | 245.11 | Java strings a CSV UTF-8 in the JVM |
| rust_full | 371.83 | 338.59 | Java strings, packaging, shipping, CSV in Rust and return to Java |
| java_encoded | 26.70 | 42.48 | Plot UTF-8 already available to CSV in Java |
| rust_pipe | 64.21 | 90.54 | Same plot already available, back and forth with CSV in Rust |
| Only serialization in Rust within rust_pipe | 34.80 | 60.65 | Internal process timer, excluding reading and return |

On the first two routes, Java directly processed 2 643 060 and 979 141 rows / s to 645 453 and 708 812 with the external process. The rate is calculated as rows × 1 000 000 000 / median total_ns. The time outside the serializer of rust_pipe was 29.42 and 29.81 ms, calculated as median of total_ns less rust_ns by repetition. Includes coordination, copies and E / S. With packaging included, rust_full of 260.8 a 381.8 more for simple text. The results depend on the implementation, especially the packaging and the escape of quotes.

### Reproduction and scope

Run `python scripts/pdi/output-bench/run.py` with JAVA_HOME pointing at JDK and rustc in PATH. The result is in `target/output-bench/results.csv`. Windows, Java 8u202 was used with 512 MiB fixed heap and Rust 1.100.0 with optimization -O. By profile two heating rounds were discarded and eight were measured by rotating the order. 16 synthetic batches per profile were reused. The generation and start are outside the timer. The complex profile includes Unicode, quotes, commas, line jumps, nils and empty strings. Before measuring, byte to byte is compared the output of the 16 batches per profile.

The experimental plot uses 32-bit lengths in network order and -1 for nil. It is enclosed between quotes each non-zero field and the internal quotes are doubled. Direct Java runs through the quotes without creating replacement strings. The test excludes Spoon, type conversion JDBC, network and writing in database JNI, FTB1 or concurrent processing. Phase 22.6 will measure COPY with PostgreSQL.

## Phase 22.6 completed · PostgreSQL COPY

The [adapter](../java/database/adapters/postgresql) is discovered with Servicoader and uses the API pgJDBC installed in Pentaho. AUTO choose BULK when you find the API and the permitted types of destination (text, whole), NUMERIC, DECIMAL, DATE and BOOLEAN JDBC). For other types continue with selection JDBC. BULK The detection does not check permissions, rules, row policies or performance COPY o specific driver conversions, select BATCH explicitly.

In [CustomersFerronOutput.ktr](../pentaho/example/postgres/CustomersFerronOutput.ktr) is used AUTO to show COPY FROM STDIN. It's generated CSV UTF-8 in memory per batch, with non-null fields between quotes and nil without quotes. An individual connection confirms each batch. A shared connection retains transactional control of PDI. When a load fails, the writing is stopped without retrying. The batches already confirmed remain stored.

In phase 22.6, before incorporating COPY continued, recommended **BATCH**, writing size **10 000** and the connection option **reWriteBatchedInserts = true**. With two million rows, the medium were 35,029 s in Ferron BATCH, 35.826 s in Table Output and 97.922 s in Ferron COPY. The difference between the two methods JDBC is small against the variation between rounds. See [measurements and reproduction](../pentaho/PERFORMANCE.md#phase-226---ferron-database-output).

## Phase 22.6.1 completed · Continuous COPY

In Spoon, select BULK, an individual PostgreSQL connection, **Batch size** 10000 and **Stream commit (rows)** depending on the scope of the rollback. AUTO also serves if you choose a compatible adapter. With an explicit interval, an incompatible strategy or shared connection fails before writing JDBC, BATCH and shared transactions leave the empty interval.

| Stream commit (rows) | Behavior |
|---|---|
| Empty or absent | Conserves the previous behavior. COPY ends when each batch is delivered. |
| 0 | Open a COPY by step copy and confirm at correct end. A failure before confirming to reverse the load of that copy. |
| Positive environment | Confirm each N rows and the rest at the end, even when the interval does not match the batch size. Confirmed intervals are kept after a later error. |

The field is kept as `ferron_stream_commit`. A 256 KiB buffer and a coder are reused UTF-8. The PostgreSQL count is checked before confirming. The step reports confirmed rows at the end of each delivery. With interval 0 you can show Output at zero to the end. A cancellation must wait for the call to return JDBC in progress. Before an error when confirming, check the destination before repeating. No automatic reattempt.

For the customer file it is recommended 0 if the load must be confirmed complete or 100000 if partial confirmations are needed [results and profiles](../pentaho/PERFORMANCE.md#phase-2261---continuous-postgresql-copy) the [example of Spoon](../pentaho/example/postgres/CustomersContinuousCopy.ktr) with AUTO in the measurements and BULK the example. The installation and the KTR previous keep their values until they change.

## Phase 22.6.2 · COPY buffer tuning

In Ferron Database Output, select BULK and configure **Stream commit (rows)** with 0 for a transaction or with a positive interval. **Stream buffer (KiB)** allows you to choose 256, 512, 1024, 2048 or 4096. This value controls the bytes of each batch in COPY The batch size and confirmation frequency are set separately. With the empty or in interval JDBC and BATCH the streaming buffer is not used.

The value of 256 KiB is preserved for new steps and transformations without `ferron_stream_buffer_kib`. To try with customers, start with 2048 KiB and compare several executions with 256 in the same environment [server results and profile](../pentaho/PERFORMANCE.md#phase-2262---postgresql-copy-buffer-sweep). The PostgreSQL sampling is only activated in the test bench. No additional monitoring permits are required in Spoon.

## Phase 22.6.3 · Binary COPY and double buffering

To test in Spoon with PostgreSQL, use a dedicated connection, select **BULK**, writes **0** in **Stream commit (rows)** and choose **2048** in **Stream buffer (KiB)**. The zero groups the whole load in a transaction. With a positive interval, the already confirmed blocks remain if a later block fails.

- **Binary COPY** changes the output format to PostgreSQL. It is independent of transport FTB1 of Ferron CSV Input. Admit destinations JDBC CHAR, VARCHAR, LONGVARCHAR, SMALLINT, INTEGER, BIGINT, DATE and BOOLEAN. Use dates ISO or Java date values and true or false boolean. If the driver reports BIT, The guy's out of this list NUMERIC and DECIMAL leave the box off and use COPY in CSV.
- **Double buffer** It works in both formats. While one thread sends a block, another prepares the next one. With 2048 KiB 4 MiB are reserved by step copy for the two blocks, in addition to the coding memory and rows. The step awaits the pending batch before confirming or cancelling.

Both options come off and are saved as `ferron_binary_copy` and `ferron_double_buffer`. They require an explicit streaming interval **Tune** remains independent. See [results of the four configurations](../pentaho/PERFORMANCE.md#phase-2263---binary-copy-and-double-buffering).

## Phase 22.7 · Spoon connections

In **Ferron Database Output**, select the connection in **Connection**. If there is only one, it is automatically selected. If there are several, the step retains the saved selection or waits for you to choose a. **New**, **Edit** and **Wizard** are the native selector of PDI. The JDBC driver installed in Pentaho only once. Changes in a shared connection may affect other steps.

Press **Test** to open and close the connection without writing rows. The result appears under the selector. Then choose the schema and the table and press **Get fields**. The connection test alone does not verify the permissions of the INSERT. The step keeps the reference by name. PDI manages the definition and credentials of the connection.

The [test SWT](../pentaho/ferron-output/src/test/java/ferron/pentaho/output/OutputIntegrationTest.java) compare the list and selection with Table Output in the same transformation, with a connection, two without selection and two with prior selection. Also test Cancel, Test, field reading, connection change, reopening of the KTR and insertion with H2. A verified environment in Windows, Java 8 and PDI 8.3. The creation and publication of interactive dialogues PDI are left for manual check.

## Phase 22.8 · JDBC dialects

In Ferron Database Output, click **Browse** with **Schema / catalogo**. The step is to see the writing capabilities that the driver declares JDBC and load the list by means of Pentaho. If you support schemes, the field selects the schema within the connection catalogue. If you only support catalogues, select the catalogue. If you do not support any, leave the field empty. An explicit value incompatible stops the load KTR maintain existing field of schema.

Press **Table** and then **Get fields**. Enter the table and column names as they appear in the base, without adding quotes or concentrating the schema. With the empty field, the SQL use the default of the connection. For homonymous tables it is appropriate to choose the schema explicitly. Old drivers can list several schemes if they do not identify the asset.

The column query, INSERT JDBC and the name of the table for TRUNCATE the rules of delimitation of [JdbcDialect](../java/database/jdbc/src/main/java/ferron/database/jdbc/JdbcDialect.java). The compatibility of TRUNCATE and its effects on the transaction depend on the engine SELECT even if the user already has INSERT. Ferron does not change permits or discard an unadmitted qualifier.

They were verified in H2 and PDI 8.3 on Windows the navigation in Spoon, the low-script schemes, the reserved names and the denial of SELECT. The [simulated metadata tests](../java/database/jdbc/src/test/java/ferron/database/jdbc/JdbcDialectTest.java) cover catalogues before and after the table, delimiters and engines without a schema. The actual driver certification is left for phase 22.11.

## Phase 22.9 · Conversion of types into JDBC and BATCH

Ferron decodifies the inlet fields of PDI before accumulating the batch. For compatible couples, [PdiParameterBinder](../pentaho/ferron-output/src/main/java/ferron/pentaho/output/PdiParameterBinder.java) uses the definition of the connection and the method `ValueMetaInterface.setPreparedStatementValue` from Pentaho. The metadata are cloned once per field to treat the data already decoded as normal storage JDBC remains independent of PDI.

| Entry PDI | Destination JDBC with conversion of Pentaho |
|---|---|
| String | CHAR, VARCHAR, LONGVARCHAR |
| Integer | TINYINT, SMALLINT, INTEGER, BIGINT |
| Number | REAL, FLOAT, DOUBLE |
| BigNumber | DECIMAL, NUMERIC |
| Date | DATE, TIMESTAMP |
| Timestamp | TIMESTAMP |
| Boolean | BIT, BOOLEAN, CHAR, VARCHAR |
| Binary | BINARY, VARBINARY, LONGVARBINARY |

The explicit nulos use the type SQL for other combinations, for example String a INTEGER, the conversion is maintained JDBC by column. The modes COPY the coders. No changes are needed in the KTR. To keep exact amounts use BigNumber and define a sufficient accuracy and scale at destination.

The [integration comparison](../pentaho/ferron-output/src/test/java/ferron/pentaho/output/OutputTypeParityTest.java) executed Table Output and Ferron with H2, PDI 8.3 and Java 8 in Windows, with and without batches. The nine three-row columns were compared by mode, including empty strings, Unicode, nil, integers greater than 2 ^ 53, DECIMAL(30.9), bishiesta date, TIMESTAMP(9), boolean and bytes. The rollback test covers a conversion failure after sending a batch into the same transaction. The final accuracy depends on the type and the destination driver. The tests do not cover all the pairs of the table or certify other engines.

## Phase 22.10 · Automatic selection and preview

Select a dedicated connection, a table and at least a column with **Get fields**. Let go **Write mode** in **AUTO** and **Stream commit (rows)** empty to allow the three strategies **Check mode** to check the planned mode. Use the Spoon connection and read the destination types by using SELECT. Not running INSERT or TRUNCATE even if the option to empty the table is marked. With a shared transaction, check the record during the execution.

| Reasons for the pre-hearing and registration | Decision |
|---|---|
| BULK_AVAILABLE | There is a compatible adapter with the connection, the mapped types and the required options. |
| DRIVER_BATCH | The driver allows batches and was not selected BULK. |
| INDIVIDUAL_ONLY | Without BULK no confirmed batch support, is used JDBC individual. |
| EXPLICIT | The requested mode is respected. If not available, the pass stops. |

The preview checks the strategy. The interval, binary encoding, writing permissions and values are validated when setting up or running the load. An explicit interval, including 0, requires BULK continuous and a dedicated connection to keep the confirmation frequency. Each copy reselect when receiving the first row. A connection, sending or confirmation failure is not resolved by changing either mode or by sending rows.

In Windows with PDI 8.3 and Java 8 were checked in H2 the preview AUTO a BATCH and JDBC explicit with Truncate marked, without changing the three existing rows. In PostgreSQL 17 isolated, nine five-row loads with Continuous COPY, COPY by intervals and BATCH After a duplicate key or an invalid date, the rollback retained the control row [selection tests](../java/database/jdbc/src/test/java/ferron/database/jdbc/WriteSelectionTest.java) simulate old drivers, functions not available, loss of connection and uncertain confirmation.

## Phase 22.11 · Database compatibility

Seven engines were tested with Java 8 and PDI 8.3 on Windows [report per driver](benchmark/phase22-11-output.csv) records nine cases. Each case uses a Generic connection JDBC from Pentaho, the same definition for the two steps and a test table PDI and Ferron, the insertion of two rows and the rollback of a batch that starts with a valid row and ends with a duplicate key. The content was verified after each execution, including accents, apostrops, nil and amount 12345.67. The confirmation interval was 10.

| Engine | Controller | AUTO in Ferron | Outcome |
|---|---|---|---|
| PostgreSQL 17.11 | 42.2.5 | BULK | Both steps passed. The name-binding was activated for columns in capital letters. |
| MySQL 8.2.0 | Connector / J 8.4.0 | BATCH | They both passed. |
| MariaDB 11.4.5 | Connector / J 3.3.3 | BATCH | They both passed. |
| H2 1.2.131 | 1.2.131 | BATCH | They both passed. |
| HSQLDB 2.3.2 | 2.3.2 | BATCH | They both passed. |
| Derby 10.14.2.0 | 10.14.2.0 | BATCH | They both passed. |
| SQLite 3.7.2 | SQLite JDBC 3.7.2 | BATCH | Ferron passed. In Table Output failed setBigDecimal and the rollback was not tested with decimal. Both went with the amount as text. |
| SQLite 3.42.0 | SQLite JDBC 3.42.0.0 | BATCH | They both went through decimal. |

The result of SQLite was checked by reading the amount as text and comparing its numerical value. It does not guarantee arbitrary accuracy. The matrix does not cover all Spoon connection settings, TLS of production, types, performance or writing modes. SQL Server is evaluated separately in phase 22.13. Oracle remains pending.

### Repeat the matrix

Comply the ZIP output with integration and indication tests JAVA_HOME and PDI_HOME. The [executor](../scripts/pdi/output_matrix.py) use the ZIP target / pdi-output and the PDI. Embrybos tests use memory or a temporary file. For server tests, PG_BIN and MYSQL_BIN can aim at the bin folders of PostgreSQL 17 and MySQL 8.2. The executor creates disposable local instances in dynamic ports.

To repeat all cases, place mysql-connector-j-8.4.0.jar, mariadb-java-client-3.3.3.jar and sqlite-jdbc-3.42.0.0.jar in target and extract the portable distribution of MariaDB in target /mariadb-11.4.5-winx64. These files are unique to the test bank. You can only indicate the available engines.

```powershell
py -3.12 -B scripts/pdi/output_matrix.py h2 hsqldb derby sqlite sqlite-text sqlite-modern postgres mysql mariadb
```

Target / output-matrix.csv query and target / matrix- * .log. The test generates expected errors of duplicate key. A correct version retains the two initial rows. The executor separately identifies the known limitation of SQLite 3.7.2 [comparison code](../pentaho/ferron-output/src/test/java/ferron/pentaho/output/OutputMatrixTest.java) lives in the test folder.

## Phase 22.12 · Local load in MySQL and MariaDB

In **Ferron Database Output**, use the usual Pentaho connection, select **AUTO**, Stop **Stream commit (rows)** empty and query **Check mode**. A command is used LOAD DATA LOCAL INFILE per batch. The adapter delivers a flow UTF-8 from memory to driver, without creating data files or accepting a user route. The drivers remain responsible for installing PDI.

| Requirement for BULK | MySQL | MariaDB |
|---|---|---|
| Tested driver | Connector / J 8.4.0 | Connector / J 3.3.3 |
| Property JDBC effective | allowLoadLocalInfile | allowLocalInfile |
| Test server | 8.2.0 | 11.4.5 |

The server should allow local_infile and the driver must allow the local load and offer the API Flow. Ferron does not activate these permissions. It retains the restrictions of the environment and uses BATCH if the server or client policy requires it. The tests were done in local disposable instances.

BULK requires a dedicated connection and a visible InnoDB table in information_schema. Admit destinations JDBC CHAR, VARCHAR, LONGVARCHAR, TINYINT, SMALLINT, INTEGER, BIGINT, NUMERIC, DECIMAL, DATE and BOOLEAN. The protocol contains tabulators, line jumps, inverted bars, nil and empty text. Each batch is fully coded in memory. Try first with 1000 rows and adjust according to the size of the columns. For binaries, hours and time marks use BATCH. The options of COPY are exclusive of PostgreSQL.

With Truncate table or a shared transaction, AUTO Discard this adapter JDBC, TRUNCATE can implicitly confirm the transaction BULK explicit fails if the requirements are not met. A different load warning or count than expected aborts the batch. The confirmations of previous batches remain. No automatic reshipment.

See [permit matrix](benchmark/phase22-12-local.csv) and [measurements](../pentaho/PERFORMANCE.md#phase-2212---mysql-and-mariadb-local-loads). To repeat the tests, prepare the drivers and engines of the 22.11 phase, recombine the Java modules and the ZIP and runs `py -3.12 -B scripts/pdi/output_matrix.py --local mysql mariadb`.

## Phase 22.13 · SQL Server Bulk Copy

At Ferron Database Output choose Microsoft connection JDBC, select the table and press **Get fields**. Omit columns IDENTITY generated by SQL Server **AUTO**, Stop **Stream commit (rows)** empty, unmarked **Tune** and press **Check mode**. Initial test with 1000 rows per batch. The adapter uses the API SQLServerBulkCopy of the driver that loads Pentaho ZIP does not include the driver or authentication components.

BULK requires dedicated connection with access to metadata and SELECT. The columns are validated by name and the nils, restrictions and triggers are respected. Ferron manages a transaction per batch. A failure reverses the active batch, without repeating it or undoing already confirmed batches. SQLServerBulkCopy reports the end of the batch. Ferron's counter reflects the rows consumed in the confirmed batch. Check the destination separately if you use triggers that redirect rows or indices with the same number IGNORE_DUP_KEY.

The test covered INT, BIGINT, SMALLINT, BIT, NVARCHAR, VARCHAR, DECIMAL, DATE and VARBINARY. NUMERIC shares the conversion of DECIMAL. For text dates use yyyyy-MM-dd. A decimal out of precision or requiring rounding stops the load. AUTO discards BULK if an identity is mapped, the type is left out of the list (e.g DATETIME2), is requested to truncate, PDI controls the transaction or the API This does not grant permission to insert values into an identity. BULK explicit fails if the destination is not compatible.

[Session test](../pentaho/ferron-output/src/test/java/ferron/pentaho/output/SqlServerSessionTest.java) run on Windows x64, PDI 8.3, Java 8, SQL Server 17.0.1000.7 and Microsoft JDBC 12.10.2.jre8. A Generic connection was used JDBC Pentaho with integrated authentication and two local time session tables in tempdb. They were verified order of columns, Unicode, large integers, decimal accuracy, date bisiesta, binaries, nil against default values, rollback by duplicate key and CHECK. See [results](../pentaho/PERFORMANCE.md#phase-2213---sql-server-bulk-copy).

To repeat with local authorization, prepare the ZIP and defines JAVA_HOME and PDI_HOME. Coloca mssql-jdbc-12.10.2.jre8.jar and mssql-jdbc_auth-12.10.2.x64.dll Microsoft target and run `py -3.12 -B scripts/pdi/sqlserver_session.py`. The test uses localhost in port 1433 and relies on the local certificate exclusively on the test connection. It does not alter the Spoon configuration.

## Organization of the repository

| Module | Liability | Permitted units |
| --- | --- | --- |
| [java / database / core](../java/database/core/) | Writing contracts, mapping, capabilities, results and errors | Java 8 |
| [java / database / jdbc](../java/database/jdbc/) | Parametered feelings, types SQL, batches and transactions | core and JDBC Standard |
| [java / database / adapters](../java/database/adapters/) | Optional motor strategies | core, jdbc and API optional of the corresponding driver |
| [pentaho / common](../pentaho/common/) | Useful PDI sharing plugins where there is a specific need | Java and PDI |
| [pentaho / ferron-output](../pentaho/ferron-output/) | Metadata of the passage, Spoon dialogue, execution and bridge to JDBC | PDI, common and Java engine with its adapters |

The adapters have separate modules for PostgreSQL, MySQL, MariaDB, SQL Server and Oracle. The Java engine is not aware of the classes of PDI and SWT. The output plugin can be installed without Ferron CSV Input or Rust executable. The input code remains in `pentaho/src` and their tests in `pentaho/test`. The SDK existing remains in `java/src`. This organization retains the current collection routes and the API TypeScript.

## Test organization

Each module will have two parallel trees. For example, a future class of JDBC and their test would take these routes.

```text
java/database/jdbc/
└── src/
    ├── main/java/ferron/database/jdbc/JdbcBatchWriter.java
    └── test/java/ferron/database/jdbc/JdbcBatchWriterTest.java
```

- Book `src/main/java` for production. Place unit and double test tests in `src/test/java` with the same package.
- Use `src/test/resources` for test data and example transformations. The resources of the dialogue and its translations will go on `pentaho/ferron-output/src/main/resources`.
- Keep in [tests / integration / database](../tests/integration/database/) the scenarios between modules and real bases. Use disposable schemes, external credentials and verifiable cleaning.
- Run unit tests without network, Spoon or database server. Check the content of the ZIP end to exclude test classes, test data, secrets and drivers JDBC.
- The files `.gitkeep` keep empty directories in Git. Remove them when the directory already contains versioned files.

## SOLID applied to design

| Principle | Decision | Verification |
| --- | --- | --- |
| S · Single responsibility | Separate dialog, connection resolution, mapping and writing | Test the mapping without opening Spoon or connecting to a base |
| O · Open / closed | To register strategies through a capacity contract | Incorporate a test adapter without changing the executor |
| L · Replacement of Liskov | Respect the counting, error and cancellation contract for the announced capabilities | Execute the same contract cases for JDBC and each compatible adapter |
| I · Interface Segregation | Separate batch writing, mass load and key operations | A INSERT can work without implementing DELETE or MERGE |
| D · Investment of units | Inject the connection provider and strategy into the executor | Replace them with test doubles without PDI or supplier drivers |

## Connections, safety and consistency

The step will keep the reference to the connection of PDI and your writing options. Spoon will offer the selector and the native connection dialogues. The bridge will solve `DatabaseMeta` in the context of the transformation and will get the connection JDBC by `Database`. You must respect variables, repositories, options JDBC, SSL and grouping of connections when the environment provides them. Verify these scenarios separately. Reusing a connection definition does not involve sharing the same physical transaction between steps.

The plugin will use the drivers available in Pentaho. If the driver is missing, it will inform which one should be installed in the PDI. The absence of a API mass load will not prevent loading the pass JDBC. Avoid passwords in KTR, records and error messages.

- **AUTO** choose a strategy compatible with the type of operation, columns and transaction policy before sending data. If the mass load is incompatible, you can choose BATCH when respecting the same semantic.
- **JDBC**, **BATCH** and **BULK** allow to ask for an explicit strategy. Inform incompatibilities before writing. Never automatically retry with another method after a partial writing or an unknown result.
- Parametricate values and validate and delimit identifiers according to the engine. Keep the truncate off by default. Separate the input size, writing batch and commit frequency. The 800 Rows of Ferron CSV Input are a reader option.
- Define who opens, confirms, reverses and releases the connection. Respect the transactions managed by PDI. Report confirmed, pending or unreported rows and distinguish the previous commitments that a later rollback can no longer undo.

## Phases and acceptance criteria

| Phase | Delivery | Acceptance criterion |
| --- | --- | --- |
| 22.1 | Modular contracts and compilation | Core Compillar for Java 8 without Pentaho or drivers. Test results and failures with a simulated strategy. |
| 22.2 | Engine JDBC Generic | Run INSERT parametrized with complete and partial batches. Test null, dates, decimals, cancellation and rollback. |
| 22.3 | Integration with Kettle connections | Solve an existing connection from a transformation and repository. Check variables, resource release and errors by absent driver. |
| 22.4 | RFerron Database Output visual pass | Create and edit connections, choose outline and table, get fields and save the mapping KTR and run with CSV and Ferron Input. |
| 22.5 | Capability detection | Try AUTO and explicit modes with and without API native, including connections wrapped by a pool. Check that a failure after the batch does not duplicate data. |
| 22.5.1 | Java and Rust | Compare CSV direct, UTF-8 and external process with equivalent results. |
| 22.6 | PostgreSQL COPY | Compare with JDBC using data and controls of the [Phase 21](../pentaho/PERFORMANCE.md#phase-21---postgresql-write-paths). Verify integrity, duplicate keys and invalid dates. |
| 22.6.1 | Continuous COPY | Separate batches and commit intervals and measure transfer, closure and transactional control. |
| 22.6.2 | Transfer COPY | Compare five buffers and measure PostgreSQL waiting, WAL, memory and GC. |
| 22.6.3 | PostgreSQL COPY | Binary COPY and double buffering optional with integrity and performance tests. |
| 22.6.4 | [Resource consumption in Windows](../pentaho/PERFORMANCE.md#phase-2264---resource-use-during-postgresql-copy) | Measuring CPU, memory and E / S of Rust, Java and PostgreSQL WAL, blocks and latency with concurrent queries. |
| 22.7 | Spoon connections | Compare the selector with Table Output in the same transformation. Select, create, edit and test connections with the dialogues PDI. Reopen the KTR and reuse the reference and the driver installed without duplicating credentials. |
| 22.8 | Dialectos JDBC | Use the capabilities of PDI to solve catalogues, schemes, tables and reserved identifiers. Test engines without schema and limited permissions. |
| 22.9 | Data types | Compare conversions from PDI and values stored with Table Output for null, dates, Unicode text and decimals. |
| 22.10 | Automatic selection | Check that AUTO choose BULK, BATCH or JDBC before writing, without requiring specific engine options. Respect explicit modes and avoid rebatches after a failure. |
| 22.11 | Database compatibility | With the same connection of Spoon, compare field discovery, INSERT and rollback with Table Output. Publish results by engine, driver and version. Distinguish available connection of verified writing. |
| 22.12 | MySQL and MariaDB | Validate each driver separately. Test mass load with enabled and restricted permissions without changing the server security settings. |
| 22.13 | SQL Server | Compare Bulk Copy with JDBC and record limits of types and versions. |
| 22.14 | Oracle | Compare writing for arrangements with JDBC and record limits of types and versions. |
| 22.15 | Resource control | Test optional rows and bytes limits per second with concurrent load. |
| 22.16 | Operations by key | Add UPDATE, UPSERT and DELETE. Prove simple and composite keys, absence of keys and strategies MERGE only on compatible engines. |
| 22.17 | Multiplatform compatibility | Test the same JAR in Windows, Linux and macOS with Spoon and Pan. Register versions of Java, PDI including Java 8 and later versions compatible with each PDI. |
| 22.18 | Performance and distribution | Publish medium, data print, rejection, memory and behavior to failure. Valid independent installation of `ferron-output.zip` and back-up of the input plugin. |

## 22.14 Oracle array binding (under evaluation)

The local list of Oracle AI Database 26ai Free announces `FREEPDB1` in port 1521 ZIP includes the adapter and uses the JDBC driver from Pentaho. The detection of `createOracleArray` with ojdbc8 19.28.0.0 outside Spoon.

To test the adapter select `BULK`, transactions managed by Ferron and batches up to 32 767 rows. Disable streaming and truncating. `AUTO` retains the selection JDBC usual for Oracle during this validation. The adapter generates a PL / blockSQL with `FORALL`, links one collection per column and checks `SQL%ROWCOUNT` before the commit. Use the exact names of the schema, table and columns, usually in capital letters.

- Admit INTEGER, SMALLINT, BIGINT, NUMERIC and DECIMAL by SYS.ODCINUMBERLIST (up 38 significant digits). The accuracy and scale of destination continue to apply.
- VARCHAR use SYS.ODCIVARCHAR2LIST with a preventive limit of 4000 bytes UTF-8 per value. For dates, LOB and other types use BATCH or JDBC.

### Reproducible test

After compiling the ZIP with `scripts/pdi/test_output.py`, defines JAVA_HOME and PDI_HOME. Execute `python scripts/pdi/oracle_session.py ruta/ojdbc8.jar` to verify the package without connecting. For the actual test use an exclusive account in FREEPDB1 with CREATE SESSION and CREATE TABLE. Define FERRON_ORACLE_USER with the name in capital letters FERRON_TEST_ followed by letters or numbers. Add `--live` to command and write the password on the console.

The test creates a global time table with random name and private session data. Compare 10 000 rows per mode in 1000 batches, check the values and check the rollback of the BULK with a duplicate key. Just empty and remove the table you created. Times include writing and committing. They exclude connection, table creation and verification. An execution serves as an initial diagnosis.

The local tests of Maven, H2, Pentaho integration and driver load have passed. The execution of PL /SQL and actual measurements in Oracle.

## 22.15 Resource control by copy of Ferron Output

In Spoon it opens the properties of the transformation, declares these parameters and assigns its values when running. Pentaho variables are also allowed. Each copy reads the values when receiving the first row, before opening the connection.

| Variable | Unit | Example |
|---|---|---:|
| `FERRON_OUTPUT_ROWS_PER_SECOND` | Rows per second | 20000 |
| `FERRON_OUTPUT_BYTES_PER_SECOND` | Estimated bytes per second | 5242880 |

An empty, absent or zero value disables the corresponding limit. Only non-negative integers are allowed. Existing transformations keep their behavior without additional configuration.

Before delivering each batch to JDBC, BATCH or BULK, including the last partial batch, Ferron expects the largest of the times required by both active limits, discounting the time that has elapsed since the previous delivery. If that time has passed, send the batch without accumulating credit. Two copies with 20 000 rows / s each can deliver together up to 40 000 rows / s on average. To reduce bursts use smaller batches. With 20 000 rows / s, a 1000 batch requires at least 50 ms between deliveries.

The bytes are calculated on the mapped fields. The binaries count by length, the nil contribute zero and the other values are counted according to their text representation in UTF-8. This estimate excludes protocol, compression, index and transaction records. Physical shipping and commit depend on buffers and the driver. Waiting can prolong open transactions. The byte calculation is omitted when that limit is disabled.

### Concurrent test with H2 in memory

Windows, Java 8, H2 1.2.131 from Pentaho. Three connections simultaneously wrote on the same table by JDBC Each connection sent ten batches of 100 rows of eight bytes per row. An execution measured the wait and writing with commit.

| Rows / s | Bytes / s | Rows confirmed | Time (s)) |
|---:|---:|---:|---:|
| 1000 | 0 | 1000 | 1016 |
| 0 | 8000 | 1000 | 1015 |
| 2000 | 8000 | 1000 | 1015 |

The test requires at least 1000 ms per connection and 3000 rows at the end. To repeat it, it runs `python scripts/pdi/test_output.py --integration --ui` with JAVA_HOME and PDI_HOME configured after compiling Java modules. This measurement verifies local rhythm control. The consumption of external server resources is outside this test.

## 22.16 Operations by key

In Ferron Database Output selects **Operation** and writes in **Key columns** the exact names of the target columns separated by commas, for example `customer_id` or `tenant_id,customer_id`. Mapping each key to an input field. Use a primary key or a combination with restriction UNIQUE. The step checks the mapping and number of rows affected, without reference to the definition of indices.

| Operation | Behavior |
|---|---|
| INSERT | Predetermined for new and previous transformations. Store existing load modes. |
| UPDATE | Update all mapped fields except keys. Alters the mapeor the fields to be kept. |
| DELETE | Eliminates for all the keys combined with AND. Just map the keys. |
| UPSERT | Insert or update the non-key fields. PostgreSQL uses ON CONFLICT with a compatible unique constraint and H2 uses MERGE KEY. Other engines reject this operation. |

Key operations support JDBC, BATCH and AUTO (BATCH if the driver allows it, JDBC in another case). Disable Truncate table, Binary COPY and Double buffer and leaves Stream commit empty. BULK is reserved for INSERT. The KTR and the repository keep `ferron_operation` and `ferron_key_columns`.

Ferron rejects empty, repeated, unmapped keys or with null values. UPDATE and UPSERT Each execution must report exactly one affected row. Zero rows, multiple rows or an unknown count produce error. If the driver returns SUCCESS_NO_INFO in BATCH, test JDBC. Some drivers return zero when assigning the same value. With transactions managed by Ferron, the failed batch is reversed, retaining already confirmed batches. In shared transactions the decision is the owner of the connection.

**Local validation**. H2 in memory covered high and changes by MERGE, UPDATE, DELETE, simple and composite keys, errors and rollback. For PostgreSQL the generation of the SQL of UPSERT. It is still to be tested on a real server. Pentaho's integration tests covered the regression of INSERT dialogue SWT.

## 22.17 Compatibility of Ferron Output with Pentaho 8.3.0.0-371

The same was tested ZIP of 22.16 in isolated environments with H2 and CSV native. SHA-256 of the package: `d2d377be698f60bb5d84f8cc2afbf81d054301752e0e92aa580bfe20e04f8637`.

| System | JDK | JDBC and BATCH | Pan UPSERT | Spoon SWT dialog |
|---|---|---|---|---|
| Windows x64 | Oracle 8u202 | It happened | It happened | It happened |
| Windows x64 | Oracle 21.0.12 with adjustment JVM | It happened | It happened | It happened |
| Ubuntu 22.04.1 x64 in WSL | Temurin 8u514 | It happened | It happened | Pending due to lack of graphic environment |
| macOS | Pending | Pending | Pending | Pending |

The test compares types with Table Output and runs INSERT in memory. Pan runs a KTR with UPSERT in mode AUTO, selected as BATCH. Other JVM verify that one row was updated and two were inserted into a temporary H2 base SWT opens the pass dialog and verifies connections and mapping. It does not cover the full start of Spoon, the launchers of each system or external servers.

In Windows with Java 21 without settings, Pan finished and the data coincided, but KettleURLClassLoader recorded InaccessibleObjectException when accessing JarURLConnection.factory. To repeat the trial without that exception was established `JDK_JAVA_OPTIONS=--add-opens=java.base/sun.net.www.protocol.jar=ALL-UNNAMED` only for test with Java 21. No this adjustment is required in Java 8.

### Reproduction

1. Use the same file `target/pdi-output/ferron-output.zip` in each system. Define JAVA_HOME for a JDK and PDI_HOME for the installation of Pentaho with the H2 driver.
2. Execute `python3 scripts/pdi/platform_output.py` (on Windows, `py -3 scripts/pdi/platform_output.py`). Verify the printed hash and final message `Pan UPSERT passed`.
3. Add `--ui` in a graphic session to test the dialogue JAR SWT of the platform is in another location, defines SWT_JAR. In macOS the graphic test uses `-XstartOnFirstThread` and requires a SWT compatible with the architecture of JDK.

## 22.18 Performance and distribution

The [Phase 22.17 package](#2217-compatibility-of-ferron-output-with-pentaho-8300-371) in Windows x64 with Java 8u202, PDI 8.3.0.0-371 and H2 1.2.131 in memory. [CSV with the 20 executions and prints SHA-256](benchmark/output-distribution-22-18.csv).

### Median of six executions per mode

| Exit | Time (s)) | Verified rows / s | CPU (ms) | Heap spike (MiB) | Unconfirmed rows | Errors |
|---|---:|---:|---:|---:|---:|---:|
| NATIVE | 896.13 | 446596 | 1523.44 | 294.31 | 0 | 0 |
| JDBC | 976.77 | 409521 | 1195.31 | 237.90 | 0 | 0 |
| BATCH | 1002.03 | 399941 | 1109.38 | 317.88 | 0 | 0 |

Each mode received two 100 000-row heating charges. The order of the three modes was rotated into six rounds of 400 003 rows per run, 800-row batches and a copy of the pass CSV native read four fields and the output saved ID and LABEL, with accents and comas. NATIVE corresponds to Table Output with batch writing. JDBC and BATCH They're Ferron Output. All the charges used INSERT.

The time covers the complete execution of the transformation, including reading. Excludes data generation, preparation of the KTR and verification. Each column has its own medium. CPU The heap peak is the maximum observed every 10 ms with -Xms256m and -Xmx512m. The measurements include Pentaho and H2 in a JVM shared between rounds and are subject to garbage collection. Do not measure resident memory or allow to predict the performance of PostgreSQL, COPY or a network.

The 7 200 054 rows were compared to the expected values in order of ID. The 18 executions produced the same footprint SHA-256 ID, tabulator, LABEL and line jump in UTF-8, `c7e70847eaeb019d21ecc80424fcc5d1f3c3bc039fafcf7ac0184b9241a055cd`. No rejections on valid loads.

### Controlled failure and regressions

In the 7 test of JDBC and BATCH The key 1 was repeated in row 803. In both ways the transformation failed, the 800 confirmed rows were retained and the three of the final batch were reinvested, including two valid CSV records three unconfirmed rows and one error per mode. There is no output of individual rejections. These tests are excluded from the medium.

The test extracted the ZIP in a temporary directory and found that Ferron Input was absent from the record JDBC and BATCH, the CSV and UPSERT with Pan. Then a copy of the input plugin was added installed and the three-row route was checked by Ferron CSV Input in JSON without prefetch. This regression does not cover FTB1.

### Reproduction and delivery

With JAVA_HOME, PDI_HOME and ZIP from the previous section, run `py -3.12 scripts/pdi/platform_output.py --distribution --input-regression` in Windows. Linux uses `python3`. The report is kept in `target/pdi-output/distribution.csv`. The two duplicate key failures are intentional `Distribution and rollback checks passed`. Limit `--input-regression` if Ferron Input is not installed.

To distribute the plugin use `target/pdi-output/ferron-output.zip`. With Spoon closed, back up the previous version off plugins and extract the ferron-output folder into plugins. Store your lib subfolder and use the drivers JDBC from Pentaho. Ferron Input is not required to install the output.

## 23.1 Optimization of JDBC generic on Windows

Ferron Output reuses the prepared sentence and the SQL of INSERT between JDBC batches and BATCH When changing the plan, finding the sentence closed or preparing a truncate, reprepare it. An exception during writing dismisses the sentence without retrying data. The shared transaction connections keep the preparation and closing cycle per call. The plugin retains the commitments per batch and does not require changes in the KTR.

The step directly delivers its rows already ordered by destination column to `WriteExecutor.executeMapped`. This method checks the width and takes the rows in the so-called synchronous. For rows of origin that need projection is preserved `execute`. The output counter is updated once per batch completed.

### Comparison with phase 22.18

Windows, Java 8u202, PDI 8.3 and H2 in memory. Same test of 400 003 rows per load and 800 batches. Each series included two mode heaters and six measured loads in rotational order. The packages were alternated in original order, optimized, optimized, original, in JVM separate. [CSV of the four series](benchmark/output-jdbc-23-1.csv). Each column shows an independent median of twelve valid runs per mode and version.

| Mode | more before | more after | Rows / s before | Rows / s after | CPU more before | CPU more after | Heap MiB before | Heap MiB after |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| NATIVE | 829.5 | 896.9 | 482320 | 446098 | 1453.1 | 1421.9 | 246.6 | 240.5 |
| JDBC | 921.6 | 996.0 | 434029 | 401616 | 1171.9 | 1054.7 | 280.8 | 277.0 |
| BATCH | 954.0 | 943.9 | 419369 | 423858 | 1171.9 | 937.5 | 320.5 | 314.5 |

BATCH recorded 1.1% more rows / s and 20% less time of CPU. JDBC has recorded 7.5% less rows / s and 10% less time of CPU. The control NATIVE, without code changes, also lost a 7.5% performance between series. The change in control limits the conclusions on speed. CPU and heap peak include all the JVM with H2. The results depend on the driver, database and load.

The 72 valid loads coincided in content and footprint. In the eight duplicate key tests there were 800 rows and the three of the final batch were rerevamped. The closure after a failure, plan change, reuse and rejection of rows with incorrect width were checked. They also passed the Pan tests, dialogue SWT and regression with Ferron CSV Input.

To repeat the comparison it conserves both ZIP and runs `py -3.12 scripts/pdi/platform_output.py --distribution --package ruta/al/paquete.zip` per series. Save the file `target/pdi-output/distribution.csv` after each run. The proven packages are identified by your SHA-256.

- Original: `d2d377be698f60bb5d84f8cc2afbf81d054301752e0e92aa580bfe20e04f8637`
- Optimized: `00dbd02ea799491435b246ca93b4ad740bf3e185e31d5bde185d69b58c087cb1`

## 23.2 Conversion of types and parameters JDBC

Ferron checks when starting the step if the mapped fields are already in normal storage. Pentaho conversion continues for deferred or indexed inputs. For standard integers and numbers metadata it is consulted once if the driver supports setLong or requires rounding PDI keep your treatment.

The adapter JDBC use setInt, setLong, setDouble and setString for exact type matches INTEGER also directly links strings ASCII canonical decimals within the 32-bit range. Spaces, positive sign, initial zeros, fractions and overflows are in charge of the driver SQL No changes are required in the KTR.

### Windows and H2 results

The methodology of 23.1 was repeated with both packages in the original order, candidate, candidate, original (before2, b1, b2, before3). Each column shows the median of twelve valid executions by mode and version. NATIVE is the control without change.

| Mode | more before | more after | Rows / s before | Rows / s after | CPU more before | CPU more after | Heap MiB before | Heap MiB after |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| NATIVE | 859.6 | 932.8 | 465339 | 428914 | 1437.5 | 1492.2 | 294.7 | 241.9 |
| JDBC | 1018.0 | 1001.1 | 392924 | 399572 | 914.1 | 984.4 | 247.4 | 244.8 |
| BATCH | 947.1 | 989.4 | 422360 | 404433 | 750.0 | 796.9 | 317.1 | 321.5 |

JDBC recorded 1.7% more rows / s and BATCH a 4,2 % less. The native control lost a 7,8 %. The time of CPU No JVM increased by 7.7% in JDBC and 6.3% in BATCH. The change in control exceeds the changes in Ferron's performance. This test does not show a general improvement CSV above all, it measures whole text and identifiers. Parity tests validate the other types without estimating their individual performance.

[Complete data for the seven series](benchmark/output-jdbc-23-2.csv). The first variant (after and after2) included an additional text route in Pentaho and was discarded. Compared to before and before2, reduced the performance of JDBC and BATCH 4.3% and 8.0%. If the same initial references are used for the final variant, the results are -2.4% and -6.2%. Before3 was added to close the comparison of the final variant with an immediate subsequent original execution.

The valid loads coincided in print. In the face of a duplicate key 800 rows were retained and three rows were reconverted to test. They passed the type tests, the dialogue SWT, Pan and integration with Ferron CSV Input. No external servers were measured.

ZIP 23.2 candidate (SHA-256) `a24225c386474c77155bd31fe26c54b92b2c24953619eac2a9c11818c3f92b6f`.

## 23.2.1 Optional column cache in Ferron Database Output

In Spoon, open the step, select the connection, the schema and the table and complete the mapping. Save the step with **OK** and then keeps the transformation to persist the change in the KTR or repository.

| Control | Behavior |
|---|---|
| Cache table methadata | Activated in new steps. When you press OK, check the structure without reading records and save the metadata of the mapped columns. Unload it to save without connecting and check the table during the execution. |
| Refresh methadata | Check the structure with the current mapping without changing it. OK reconsult to save the latest state. Cancel discards changes. |
| Validate on execution | When you activate it, compare the columns saved to the current ones before writing. If they change, stop the load. |

The steps without `ferron_metadata_cache` keep the usual initial query. To activate it in a KTR old mark the box and save. If the Spoon query fails, check the connection, fields and permission SELECT or disable the cache.

The block version 1 XML contains the indicators, the signature and, by column, name, type JDBC, name of type, accuracy, scale and indicator of nullity JDBC. The firm links the resolved connection, catalogue, schema, table, mapeo and input types to the structure. The block does not save the URL, credentials or input values. Repositories use the same block as the attribute of the step.

A valid cache omits the Ferron column query when starting. The connection continues to open and the specific adapters can consult other capabilities. If the connection, destination, fields or input types change, if the signature is missing or if the driver does not allow to identify the destination, the current types are consulted. This query does not rewrite the transformation. To renew the persistent copy it opens the way and keeps back to the end of the process.

Without validation, an external change in the table can leave the types out of date. It activates validation if the schema changes frequently. The restrictions, keys and value conversions continue to apply in their usual stages.

### Verification

Windows, Java 8 and Pentaho 8.3 with H2. Capture and two reuses of XML required a single structure query. We tested connection changes, table, mapping, input type, version, precision and driver without catalog VARCHAR(50) a VARCHAR(70) activated the lock with validation or truncating SWT, the reopening of the KTR, the serialization of the repository attribute, the parity of types and Pan. The load speed was not measured or an external repository server was tested.

## 23.2.2 Preparation of conversion by column

Ferron Output prepares the conversions when receiving the first row of each step copy. Use the types JDBC of the valid cache or those obtained from the table. The functions are created in memory for the current driver and input metadata. No need to modify the KTR nor renew cache for this update.

| Time | Work done |
|---|---|
| Start of the step | Separate the normal input positions from the deferred or indexed. |
| Selection of JDBC or BATCH | Prepare the functions for INTEGER, VARCHAR, BIGINT, DOUBLE, NUMERIC and DECIMAL. Keep generic conversion for other types. |
| Configuration of INSERT | Choose by column the treatment of Pentaho according to the type of origin, destination and driver options. |
| Each row | Decode only the fields that require it, treat nil and check the real value before using a specialized function. |

In operations by key, the function JDBC is chosen according to the index of the mapped column and applied in the position of the parameter SQL. The adapters BULK maintain their own writing mechanisms.

### Tests in Windows, Java 8 and H2

The ParameterPlanTest test processed two batches in each combination of JDBC and BATCH with live metadata and recovered from XML. Verified 64-bit integers, text converted to INTEGER, decimals of nine positions, Unicode, floating point numbers and nil. The parity test with Table Output also covered dates, time marks, boolean and binary.

The distribution test verified the 18-load tracks and the two-batch roll back with double key SWT, Pan and integration with Ferron CSV Input. The comparison of times with and without cache is for phase 23.2.4.

## 23.2.3 Direct writing of compatible fields

In INSERT with JDBC or BATCH, Ferron delegates the values compatible with the method JDBC chosen when preparing the column. No changes are required in the column KTR. Custom drivers and metadata keep Pentaho conversions when necessary.

| Standard entry of PDI | Destination JDBC | Method and conditions |
|---|---|---|
| String | VARCHAR | setString for non-empty text without cutting or filling and within the declared Pentaho text limit |
| BigNumber | DECIMAL or NUMERIC | setBigDecimal for BigDecimal without conversion to double |
| Boolean | BOOLEAN | setBoolean when connection supports boolean |
| Binary | VARBINARY | setBytes for byte[] |

The Pentaho route is kept for empty or format strings, dates, time marks and boolean for text SQL. Direct writing maintains existing error controls and transactions.

### Results in Windows, Pentaho 8.3, Java 8 and H2

[CSV of the four series](benchmark/output-jdbc-23-2-3.csv). The ZIP 23.2.2 and 23.2.3 in previous, new, new, previous order. Independent middleman of twelve executions by mode and version, with 400 003 rows and batches of 800 NATIVE use Table Output without change.

| Mode | more before | more after | Rows / s before | Rows / s after | CPU more before | CPU more after | Heap MiB before | Heap MiB after |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| NATIVE | 836.4 | 796.9 | 478276 | 501924 | 1820.3 | 1640.6 | 252.1 | 239.1 |
| JDBC | 781.0 | 708.4 | 512303 | 564670 | 1304.7 | 1296.9 | 241.4 | 279.1 |
| BATCH | 699.6 | 703.9 | 571770 | 568259 | 1117.2 | 992.2 | 314.1 | 321.9 |

JDBC won 10.2% in rows / s and native control won 4.9%. BATCH lost 0.6% in rows / s and recorded 11.2% less than CPU. The median heap peak increased by 15.6% in JDBC and 2.5% in BATCH. CPU and heap include all the JVM and H2. The test measures the identifier and text route with CSV native. It does not allow the contribution of change to be isolated or extrapolated to external engines. The other types were verified functionally.

The 72 valid loads produced the same footprint. In eight error tests 800 rows were retained and the three of the final batch were reinvested. They passed the parity of types, the dialogue SWT, Pan and the regression of Ferron CSV Input ZIP has been SHA-256 `5e2ec46f2ab46581b838e8f759ae1474d7f643a36bf94820e1bb9ad59962decf`.

## 23.2.4 Measurement of the metadata cache

The same was used ZIP of 23.2.3 in Windows, Java 8u202, PDI 8.3 and H2 1.2.131 in memory. [Individual results in nanoseconds](benchmark/output-cache-23-2-4.csv).

| Mode | Rows | Cache | Queries | Preparation | Writing ms | Close ms | Total ms |
|---|---:|---|---:|---:|---:|---:|---:|
| JDBC | 10 | Disable | 1 | 0.9503 | 0.1925 | 0.0185 | 1.1583 |
| JDBC | 10 | Active | 0 | 0.8123 | 0.1920 | 0.0190 | 0.9875 |
| JDBC | 10 | With validation | 1 | 0.9231 | 0.1903 | 0.0215 | 1.1259 |
| JDBC | 100003 | Disable | 1 | 0.7860 | 82.6385 | 0.0741 | 83.5598 |
| JDBC | 100003 | Active | 0 | 0.6787 | 80.3810 | 0.0554 | 81.0654 |
| JDBC | 100003 | With validation | 1 | 0.9578 | 79.4464 | 0.0586 | 80.5721 |
| BATCH | 10 | Disable | 1 | 0.8380 | 0.1867 | 0.0170 | 1.0416 |
| BATCH | 10 | Active | 0 | 0.7436 | 0.2122 | 0.0168 | 0.9559 |
| BATCH | 10 | With validation | 1 | 0.9644 | 0.2175 | 0.0203 | 1.2295 |
| BATCH | 100003 | Disable | 1 | 0.7823 | 72.3787 | 0.0619 | 73.2569 |
| BATCH | 100003 | Active | 0 | 0.7344 | 75.4811 | 0.0498 | 76.4038 |
| BATCH | 100003 | With validation | 1 | 0.8112 | 73.6344 | 0.0544 | 74.4282 |

Each time column shows its independent median. The total is calculated from the opening to the closing of each session. The sum of the median may differ from the total.

- **Preparation** includes opening the Pentaho connection, solving the types, selecting the strategy and setting the parameters. The preparation of the sentence in the first batch counts as writing.
- **Queries** the SELECT of structure with WHERE 1 = 0 in the output connection. The test driver intercepts the calls JDBC and check the expected count in each session.
- **Writing** includes linking parameters, running INSERT and confirm batches up to 800 rows. The plugin output session is measured with already mapped rows, unread CSV or start Spoon.
- **Closure** measures the release of the sentence and the connection. The generation of rows, the capture and initial reading of the XML, the cleaning of the temporary table and subsequent verification.

They alternated JDBC and BATCH The three policies were rotated. Each combination had 9 heaters and 30 measurements with 10 rows, and 3 heaters and 9 measurements with 100 003 rows. The 234 measured loads confirmed 5 401 962 rows. All the keys, texts with Unicode and nil, decimal amounts and boolean were verified.

**Interpretation.** The cache without validation eliminated one query per session OFF, the median reduction of preparation was 0.048 to 0.138 ms in local H2. The total time of large loads decreased in JDBC and went up in BATCH. The cache affects the preparation and the variation of writing exceeds the start-up saving. This test does not show a general acceleration or quantify the latency of a remote server.

For stable tables you can reuse the cache. With frequent changes it is appropriate to activate Validate on execution and to keep the structure check. Tracate table forces that check by reusing a valid cache. The test was run without a plugin truncate.

### Reproduction

With JAVA_HOME and PDI_HOME configured and ZIP in target / pdi-output, run `py -3.12 scripts/pdi/cache_benchmark.py`. The test program removes the package into a temporary folder, runs CacheBenchmark with a JVM 256 to 512 MiB of heap and writes `target/pdi-output/cache.csv`. No external credentials required or Ferron CSV Input. Connection times include the test driver that counts queries.

## 23.3 JDBC batch memory

Each copy of Ferron Output reserves row arrangements as needed and reuses at most those of a batch in JDBC and BATCH, including AUTO When you select these modes. After the synchronous writing, you clean the references to the values. The partial batch only exposes the active positions. When you release the step, you rule out the arrangements. BULK, COPY, the KTR and transaction limits maintain their behavior.

[CSV of the four series](benchmark/output-memory-23-3.csv). Packaging order 23.2.3, 23.3, 23.3, 23.2.3. Windows, PDI 8.3, Java 8u202, Parallel GC, height 256 to 512 MiB and H2 in memory. CSV native with two output columns, batches of 800 and 400 003 rows per load. Two 100 000 rows per mode and series heaters. 12-load independent middlemen valid per mode and version. NATIVE use Table Output without change.

| Mode | Version | Bytes / row | Recollections | GC ms | CPU ms | Pico heap MiB | Rows / s |
|---|---|---:|---:|---:|---:|---:|---:|
| NATIVE | 23.2.3 | 827.9 | 6.5 | 104.5 | 1343.8 | 249.5 | 445156.4 |
| NATIVE | 23.3 | 827.8 | 6.5 | 136.0 | 1476.6 | 293.1 | 456948.2 |
| JDBC | 23.2.3 | 409.2 | 4.0 | 63.5 | 960.9 | 261.1 | 407075.3 |
| JDBC | 23.3 | 385.5 | 4.0 | 67.0 | 851.6 | 240.7 | 427741.1 |
| BATCH | 23.2.3 | 449.9 | 4.0 | 63.5 | 812.5 | 324.7 | 417001.8 |
| BATCH | 23.3 | 425.8 | 4.0 | 60.5 | 773.4 | 311.0 | 419397.5 |

The output thread assigned 5.8% less bytes per row in JDBC and 5,3% less in BATCH. For these two columns, 800 arrangements were reused instead of creating 400 003. The savings are equivalent to about 9 MiB of accumulated allocations per load. The median of collections was maintained in four. The speed increased by 5.1% and 0.6% respectively. Native control also varied by 2.7%. There was no uniform reduction in GC time.

- output_thread_bytes measure the bytes assigned during the life of the output thread by ThreadMXBean JDBC and H2 in that thread. It is divided between the rows verified to obtain bytes / row. The value -1 indicates measurement not available, for example when the load fails.
- gc_count and gc_ms are differences in GarbageCollectorMXBean counters during transformation. Time is a cumulative approach to Parallel GC. It does not measure each individual pause. CPU and heap include all the JVM. The heap is sampled every 10 ms.
- The 72 valid loads were in line with the print. The eight error tests kept 800 rows and reversed the three of the final batch.
- Execute `py -3.12 scripts/pdi/platform_output.py --distribution --package ruta/al/paquete.zip` per series and keeps a copy of `target/pdi-output/distribution.csv` after each execution. Use the same program for both ZIP.
- SHA-256 of 23.3 `2216f02cd98a1c324a483ba067302e6d720d444fcade5694d40f0f753a054cf1`.

## 23.4 Batch processing and delivery

In INSERT with JDBC or BATCH and exclusive connection, Ferron retains the manual mode between confirmations and restores autoLet when closing after the last successful commit. For 400 003 rows in batches of 800 with the same plan, 501 commitments are maintained and mode changes go from 1 002 to 2. If the rollback fails, the writer leaves autoLet off. Individual and batch shipping uses separate loops with cancellation controls, BULK, the XML and the default values of the API Java are preserved. No units were added.

[Results of the four series](benchmark/output-processing-23-4.csv). The 23.3 protocol with Windows, Java 8u202 was repeated, PDI 8.3 and H2 in memory. Order 23.3, 23.4, 23.4, 23.3. Median 12 valid loads by mode and version.

| Mode | Version | Bytes / row | Recollections | GC ms | CPU ms | Pico heap MiB | Rows / s |
|---|---|---:|---:|---:|---:|---:|---:|
| NATIVE | 23.3 | 828.0 | 6.0 | 140.0 | 1570.3 | 307.6 | 447972.0 |
| NATIVE | 23.4 | 827.9 | 6.0 | 117.0 | 1390.6 | 296.0 | 431718.1 |
| JDBC | 23.3 | 385.6 | 3.5 | 59.0 | 617.2 | 268.4 | 406883.2 |
| JDBC | 23.4 | 385.5 | 3.0 | 62.0 | 671.9 | 262.0 | 405906.2 |
| BATCH | 23.3 | 426.0 | 4.0 | 55.0 | 781.2 | 245.1 | 409563.4 |
| BATCH | 23.4 | 426.1 | 4.0 | 65.0 | 882.8 | 243.7 | 417761.0 |

BATCH increased by 2.0% in rows / s and JDBC a 0,24 %. The native control without change has reduced a 3,63 %. The time of CPU No JVM increased by 8.9% in JDBC and 13.0% in BATCH. These data do not demonstrate a general acceleration. H2 in memory does not measure the latency of a remote driver either.

75 Java tests passed and integration and dialogue tests SWT. The 72 valid loads produced the same footprint. In the eight error tests, 800 rows were confirmed and three unconfirmed. Measurements on external servers, Linux and macOS are pending.

SHA-256 of the ZIP 23.4 `2ea6abdc748a5ddbe4555cfcb30e3bb929b2c5016b71f33f3a0664fc441e39a6`.

## 23.5 CPU processing JDBC

For simple, non-empty strings of ValueMetaString a VARCHAR without cutting or filling and within the text limit, the adapter uses setString directly. Pentaho conversion is preserved for empty strings and special formats. Date conversions and the use of setObject were separated from the parameter loop. No changes were made to the transactions, the units and the XML.

[Results of CPU](benchmark/output-cpu-23-5.csv). Windows, Java 8u202, PDI 8.3, H2 in memory, batches of 800, 400 003 rows and two columns. The same measurement program was used for the packages 23.4, 23.5, 23.5 and 23.4in that order. Median 12 mode and version charges after heating of 23.3.

| Mode | Version | Bytes / row | CPU output thread ms | CPU JVM ms | Pico heap MiB | Rows / s |
|---|---|---:|---:|---:|---:|---:|
| NATIVE | 23.4 | 828.0 | 289.1 | 1304.7 | 259.2 | 475514.2 |
| NATIVE | 23.5 | 827.8 | 296.9 | 1351.6 | 300.6 | 445346.7 |
| JDBC | 23.4 | 385.5 | 85.9 | 960.9 | 243.9 | 404169.7 |
| JDBC | 23.5 | 385.8 | 62.5 | 953.1 | 299.6 | 421670.7 |
| BATCH | 23.4 | 426.0 | 70.3 | 882.8 | 320.0 | 392942.9 |
| BATCH | 23.5 | 426.1 | 101.6 | 828.1 | 240.4 | 435013.7 |

The new field output_thread_cpu_ms use ThreadMXBean at the end of the step. It includes the work of the driver and H2 on that thread. The -1 value indicates lack of measurement. The observed resolution was about 15.6 ms cpu_ms includes all the threads of the JVM.

The rows / s increased 4.33% in JDBC and 10.71% in BATCH. The native control without change varied − 6.34% CPU of the thread has fallen 27.27% in JDBC and increased 44.44% in BATCH. The CPU No JVM 0.81% and 6.19% respectively. The measurements do not show a uniform savings of CPU. It is appropriate to repeat BATCH with longer loads and profile the driver before attributing the change to a specific conversion.

The 75 Java tests passed, integration and dialogue SWT. The correct 72 charges were in line with the print. The eight errors planned left 800 rows confirmed and three unconfirmed. Tests with external servers, Linux and macOS are pending.

SHA-256 of the ZIP 23.5 `9b3e2bbaac80a70d50de69db557fd1abf7758c52f4969966560001db4b51e73e`.

## 23.6 Processing profile BATCH

In Spoon defines the transformation variable `FERRON_OUTPUT_PROFILE=true` and selects BATCH. Yes AUTO choose BATCH It works, too `Ferron BATCH profile` In Logging at the Basic level when completing the load. Disable it after measuring. By default it is disabled. Each copy reports its own counters without row data. In a shared transaction the external commitments are out of the profile. No change in the profile of the XML and transaction limits.

[Full measurements](benchmark/output-profile-23-6.csv). Execute `py -3.12 scripts/pdi/platform_output.py --batch-profile` with JAVA_HOME and PDI_HOME configured and ZIP The result is in target / pdi-output / batch-profile.csv. Windows, PDI 8.3, Java 8, CSV native, H2 in memory, two columns and batches of 800. After three heaters, twelve loads of 400 003 rows in three active, inactive, inactive, active blocks. The prints were a match. Each profile load recorded 501 batches and 501 commit. The additional duplicate key test retained 800 And he turned three. It does not issue final profile or participate in medium-sized enterprises.

| Field in nanoseconds | Operation | Median accumulated by load (ms) |
|---|---|---:|
| prepareNs | Get space, map fields and convert storage PDI where applicable | 91,25 |
| bindNs | Destination and parameter allocation conversions JDBC | 49,99 |
| addBatchNs | Add rows to batch | 18,84 |
| executeBatchNs | Run the batches on the driver | 103,00 |
| commitNs | Confirm own transactions | 0,78 |

The intervals are time-spent with System.nanoTime and include breaks and clock cost. They exclude getRow, count validation, ClearBatch and other tasks. Independent medium-sized do not add up to the total duration or measure CPU. The average total time was from 966.46 to 1 045.95 ms (+ 8.22%) when the profile was activated. The median speed was from 413 887 to 382 910 rows / s. The profile is for diagnosis. It is appropriate to measure performance with the profile off and repeat with the target driver before extrapolating.

SHA-256 of the ZIP 23.6 `d709ac8fe2d072ef0e4476714e1bf0f4bd98e94c06f56497cd2b830b88a03954`.

## 23.7 Preparation of consecutive fields

Pilot option of JDBC and BATCH. In Spoon, `FERRON_OUTPUT_RANGE_COPY=true` a copy with System.arraycopy and the consecutive columns in order and with normal storage. Each row retains its own reusable arrangement. The separate, repeated, reordered or with pending conversion columns maintain the previous processing JDBC, destination conversions and transaction limits. No changes in XML no dependencies. The option is turned off by default because no global improvement was observed.

Test BATCH in Windows, Java 8, PDI 8.3 and H2 in memory. 23.6 was compared to candidate 23.7 with active copy before adding the switch. Order of packages A, B, B, A by stage. Median of 12 loads per version and profile status, 400 003 rows per load and 800 batches. Preparation with profile and speed without profile was measured.

| Campos | Preparation 23.6 ms | Preparation 23.7 ms | Rows / s 23.6 | Rows / s 23.7 |
|---|---:|---:|---:|---:|
| [2](benchmark/output-ordered-23-7.csv) | 15,99 | 16,09 | 441 372 | 427 471 |
| [12](benchmark/output-wide-23-7.csv) | 33,47 | 20,42 | 359 290 | 347 994 |

In twelve columns the preparation fell by 39%, while the total speed decreased by 3.14%. The profile introduces overload and the times per stage do not predict the overall result. The values of the twelve synthetic columns were verified LABEL. The 96 correct loads and the eight cases of rollback passed [final package with the active option](benchmark/output-wide-final-23-7.csv) was verified separately with twelve loads and one rollback. The Java, integration and interface tests passed.

To reproduce, use `py -3.12 scripts/pdi/platform_output.py --batch-profile --ordered-input` and adds `--wide-input` for twelve fields. The program activates the copy in the ordered tests and accepts `--package` to compare ZIP. Do not modify the installation of Spoon.

## 23.8 Sending batches to the JDBC driver

The optional transformation variable `FERRON_JDBC_BATCH_LIMIT` limits the rows per call to execute when the selected mode is BATCH, also with AUTO. If it is empty, the set-up batch size is used. Accepts positive integers up to 2147483647. A greater limit than the batch does not extend it. Invalid values stop the step before truncating or writing XML, the size of the Pentaho queue and the shared transactions.

For example, with 800-size Batch and 200-limit, the dedicated writer runs four batches and one commit. An error in a later batch reverses the previous ones of the same transaction if the driver supports rollback and it ends correctly. The limit controls calls JDBC. The driver decides how to group them in the network.

With `FERRON_OUTPUT_PROFILE=true`, getRowNs accumulates time within getRow from the second call to the end of entry. It includes Pentaho. rateNs' waiting and work measures speed control, including the set-up pauses. maxExecuteBatchNs records the longest successful call. They are past nanoseconds. The profile is off by default.

[Data from the four series](benchmark/output-driver-23-8.csv). Windows, PDI 8.3, Java 8 and H2 in memory. CSV native with deferred conversion and two rearranged fields. Each load processed 400 003 rows with transactions of 800. The limits of 800, 200, 200 and 800 in that order. By limit were used 12 without profile for speed and 12 with profile for internal times. Each cell shows the independent median.

| Rows per batch | Rows / s | Total ms | Sent | Commitments | getRow ms | Speed control ms | accumulated executeBatch ms | Maximum per load | Cumulative commitment |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 800 | 414 260,50 | 965,771 | 501 | 501 | 522,824 | 0,052 | 97,423 | 13,712 | 0,737 |
| 200 | 421 785,25 | 948,431 | 2 001 | 501 | 490,299 | 0,047 | 96,810 | 12,692 | 0,698 |

The speed increased by 1.82% with 200 rows. The accumulated time of execution has barely changed. H2 local does not reproduce the network latency. The default value is maintained. The highest measured interval was getRow, which alone does not identify the cause of the waiting.

The 48 valid loads coincided on the print. The four tests with duplicates retained 800 rows and reversed three. An additional Java test caused a duplicate in the second batch and verified the rollback of the first. 76 Java tests and integration and dialogue passed SWT. Reproduces with `py -3.12 scripts/pdi/platform_output.py --batch-profile --jdbc-batch-limit 200` and repeats with 800. Save target / pdi-output / batch-profile.csv after each execution.

SHA-256 of the ZIP `a305ab2b8f2ef7e54913d802d7a6d7389b62a1ad3aad21146a4a1cf572bf1112`.

## 23.9 Pentaho input queue

In a copy of the transformation it opens its properties in Spoon (Ctrl + T), it looks for the size of the set of rows between steps (rowset) and compares 1 000 and 10 000 XML is `<size_rowset>` within `<info>`. It is a transformation property and can increase the memory use in each connection between steps. Keep the transaction size fixed. The plugin does not change this property or files KTR.

It was maintained getRow () to respect the delivery and the PDI 8.3. The revised BaseStep and RowSet interfaces offer individual reading `FERRON_OUTPUT_PROFILE=true` in BATCH takes a sample of RowsetInputSize () every 257 calls from the second, outside the time interval. Do not check the size with the profile off.

- that you have Samples and emptySamples count total samples and samples with zero files. depthSum divided between that Samples gives the average sample occupation. peakDepth is the highest observed value.
- slidReads counts calls to getRow of at least 1 ms. slidReadNs adds its duration and maxReadNs records the longest call. They include internal work, waiting and breaks. A sample with data does not rule out that the queue is emptied between samples.

[CSV comparison](benchmark/output-queue-23-9.csv). Windows, Java 8, PDI 8.3, CSV native with two rearranged fields and deferred conversion, Ferron BATCH and H2 in memory. 400 003 rows, 800 rows per transaction, 501 batches and 501 commitments. Order of capacity 10 000, 1 000, 1 000, 10 000. Medians by capacity of 12 loads without profile for performance and heap of JVM and 12 with profile for the rest.

| Capacity | Rows / s | Total ms | Pico heap MiB | Average occupation | getRow ms | Slow reading | Slow time ms | ExecuteBatch ms |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 000 | 426 057 | 938,85 | 221,08 | 554 | 545,66 | 206 | 364,80 | 103,82 |
| 10 000 | 1 151 767 | 347,34 | 227,81 | 8 683 | 102,09 | 1 | 26,15 | 116,56 |

The higher queue reached 2.70 times the performance and reduced the total time by 63.0%. Even its lower speed without profile exceeded the higher of the small queue in these series. The median of empty samples was zero in both series. The result shows a difference in reception without isolating a particular cause of block. It does not show an equivalent improvement with PostgreSQL, COPY o wide rows. Verify memory and performance in the actual destination before adopting the adjustment.

The correct 48 charges were in line with the print and the four error tests kept 800 rows and reversed three. 76 Java tests, sampling test, integration and dialogue were passed SWT. Execute `py -3.12 scripts/pdi/platform_output.py --batch-profile --rowset-size 10000` and repeats with 1000. It keeps target / pdi-output / batch-profile.csv after each series.

SHA-256 of the ZIP `f419d01fc17a38d8e38777fd3ab37cc084b20e16693eae906b8228652837dc50`.

## 23.10 Queue capacity and batch size

As a starting point for this load, try a 10 000 row queue and a 800 batch. In Spoon opens the properties of a copy of the transformation (Ctrl + T), set Rowset size and adjust Batch size on Ferron Database Output. The queue applies to the links between steps. The batch determines both the batch JDBC as the transaction of the dedicated writer when FERRON_JDBC_BATCH_LIMIT The profile and the range copy were deactivated. The default values of the plugin were not changed.

[Individual results](benchmark/output-matrix-23-10.csv). Windows, PDI 8.3, Java 8, height 256 to 512 MiB, CSV native, two rearranged fields with deferred conversion and H2 in memory JVM Each combination was heated with 100 000 rows and six rounds were measured with 400 003 rows per load. Each odd round used a reproducible random order and the next reversed the order. The duration includes the execution of the transformation and excludes the subsequent check of the table.

Independent middle- 12 combined loads. The dispersion is the median of absolute speed deviations from its median, divided by that median and multiplied by 100. The heap peak was sampled every 10 for JVM complete, including H2. It also depends on the collection of garbage and does not measure the exclusive memory of the queue.

| Cola | Batch | Rows / s | Dispersion% | Time | Pico heap MiB |
|---:|---:|---:|---:|---:|---:|
| 1000 | 200 | 502402 | 9.1 | 796.53 | 328.6 |
| 1000 | 800 | 407182 | 5.6 | 982.37 | 284.8 |
| 1000 | 2000 | 433500 | 7.2 | 922.75 | 237.7 |
| 5000 | 200 | 941610 | 12.3 | 425.03 | 377.7 |
| 5000 | 800 | 1131910 | 7.9 | 353.58 | 322.4 |
| 5000 | 2000 | 1060251 | 12.8 | 378.44 | 325.8 |
| 10000 | 200 | 1100566 | 5.5 | 363.50 | 320.5 |
| 10000 | 800 | 1137024 | 4.7 | 351.80 | 276.1 |
| 10000 | 2000 | 1107774 | 7.7 | 361.10 | 337.5 |
| 20000 | 200 | 1104973 | 3.0 | 362.00 | 282.0 |
| 20000 | 800 | 940613 | 13.5 | 425.26 | 336.5 |
| 20000 | 2000 | 1110589 | 4.4 | 360.23 | 324.9 |

The largest median was 10,000 / 800, with 2.79 times the speed of 1 000 / 800. Its advantage over 5 000 / 800 was only 0.45%. It did not win in both JVM The largest individual median was 20 000 / 2 000 and 5 000 / 800. The lowest relative dispersion was observed with 20 000 / 200. The lowest median peak of heap was 1 000 / 2 000, with less speed. Repeat at the target base and with the real row width before adopting an adjustment.

The 144 valid loads coincided in print. In the 24 intentional errors per duplicate key the first batch was retained and the three final rows were reinvested. To play it run twice `py -3.12 scripts/pdi/platform_output.py --batch-matrix` with JAVA_HOME and PDI_HOME set and save target / pdi-output / batch-matrix.csv after each execution. The test uses a temporary transformation and the ZIP 23.9. Each series adds 12 rows of expected error to the report after the 72 correct loads.

## 23.11 Comparison in PostgreSQL with two million customers

[Results of the round](benchmark/output-postgres-23-11.csv). Windows, PDI 8.3, PostgreSQL 17.11 temporary in loopback and pgJDBC 42.2.5. The four transformations used Ferron CSV Input with FTB1, prefitch and 800 blocks, 10 000 queue, same docs / customers.csv and new tables of twelve columns with primary key. It was measured from trans.equite to waitUntilFinished, excluding table creation and verification JVM new mode and a mode execution in the indicated order. Rows / s = 2 000 000 000 / time in more.

| Exit | Time (s)) | Rows / s | Confirmation |
|---|---:|---:|---|
| Ferron BULK COPY | 30.587 | 65387 | In the end |
| Ferron BATCH | 47.667 | 41958 | Every 800 rows |
| Native Table Output | 35.357 | 56566 | Every 800 rows |
| Ferron JDBC | 190.186 | 10516 | Every 800 rows |

Table Output and BATCH used reWriteBatchedInserts = true. JDBC executed one statement per row. COPY continued use CSV, 256 KiB buffer, without double buffer, a command and a transaction. Transmitted 394 088 801 bytes in 1 504 writes. The confirmation frequency changes the behavior to errors. With partial confirmations the already confirmed batches can remain in destination.

In this round COPY It took 13.5% less than Table Output and BATCH 34.8% more. The difference does not allow to isolate the effect of the queue or to establish a general advantage. To measure that effect, you have to alternate capabilities in PostgreSQL by keeping the mode fixed and repeating the rounds.

Each destination contained 2 000 000 of rows. The same print was verified SHA-256 of the twelve columns ordered by source_index, co-incident with phase 21. Two independent evidence of Continuous COPY with 4 001 rows each, one with duplicate key and one with invalid date, reversed the entire load.

To play from PowerShell with JAVA_HOME and the two plugins compiled, run `./scripts/pdi/postgres.ps1 -Csv docs/customers.csv -Phase2311`. The script creates an isolated cluster, checks its identifier before creating the tables, saves results.csv in the running directory within target and removes data from the temporary server at the end. No change Spoon is required.

## 23.12 Tuning Ferron BATCH vs Table Output

For this PostgreSQL load, 10 000 Batch size test on Ferron Database Output, mode BATCH, 10 000 queue between steps and reWriteBatchedInserts = true in the pgJDBC connection FERRON_JDBC_BATCH_LIMIT empty. The input size of Ferron CSV Input is still at 800. The optimization is configuration. It does not change the production code or the existing transformations.

[Measurements of the two rounds](benchmark/output-postgres-23-12.csv). The environment of 23.11 was repeated with the same ZIP, the same entry and new tables JVM by load and reverse order in the second round. Each time cell includes complete transformation without subsequent verification. The aggregate speed is 4 000 000 rows divided by the sum of seconds of both loads.

| Step | Batch | Round 1 (s)) | Round 2 (s)) | Average (s)) | Additional rows / s |
|---|---:|---:|---:|---:|---:|
| Ferron BATCH | 800 | 34.783 | 32.187 | 33.4850 | 59728 |
| Ferron BATCH | 10000 | 31.983 | 28.810 | 30.3965 | 65797 |
| Table Output | 800 | 37.153 | 38.033 | 37.5930 | 53201 |
| Table Output | 10000 | 31.252 | 37.889 | 34.5705 | 57853 |

The larger batch reduced the average time of Ferron by 9.2% and the expected confirmation groups from 2,500 to 200 per load. It increases the amount of rows to be stored and the rollback unit. The test changes the size of the batch and the transaction, so it cannot separate its effects.

The disadvantage of Ferron of 23.11 was not replicated with 800. At 10,000 the native step was faster in the first round and Ferron in the second. The average difference of 12.1% in favor of Ferron is based on two observations per configuration. It does not justify changing default values for other scenarios.

wal_bytes measures the advance of pg_current_wal_insert_lsn() The range between the eight loads was less than 0.3% of the minimum. It does not measure disc latency or network traffic. The eight tables coincided with the reference footprint of 23.11. The two additional rollback checks of the COPY continued left zero rows and are not part of the comparison BATCH.

To reproduce, use `./scripts/pdi/postgres.ps1 -Csv docs/customers.csv -Phase2312 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='`. The target run time directory retains results.csv and a wal-N.txt file per load, numbered in order of execution from 1. The PostgreSQL test instance stops and your data is deleted.

## 23.13 JDBC batch size and commit frequency

For this PostgreSQL load, use Ferron BATCH with Batch size of 10 000 and FERRON_JDBC_BATCH_LIMIT This allows you to send the whole batch in a call to execute. If the driver needs minor batches, it defines FERRON_JDBC_BATCH_LIMIT= 1000 to divide each transaction into ten calls. The variable does not change the rows that accumulate in Pentaho or the rollback range.

[Results and counters](benchmark/output-postgres-23-13.csv). Same environment and CSV 23.12. 10 000 queue, entrance FTB1 with prefitch and blocks of 800, reWriteBatchedInserts = true BATCH was active in the six cases to verify the real calls. The three configurations were repeated in reverse order. The times include the profile. They are not directly comparable to 23.12.

| Rows per batch | Rows for commit | Sent / commit | Average time s | Additional rows / s | executeBatch s | commitment s | Pico heap MiB | WAL MiB |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1000 | 1000 | 2000 / 2000 | 31.0425 | 64428 | 23.094 | 5.243 | 677.3 | 560.7 |
| 1000 | 10000 | 2000 / 200 | 30.8955 | 64734 | 20.541 | 7.377 | 658.8 | 560.8 |
| 10000 | 10000 | 200 / 200 | 27.6710 | 72278 | 21.691 | 3.006 | 666.0 | 561.2 |

The time columns of the execution batch and commit are mean of the cumulative duration by load. The peak of heap corresponds to the use of the JVM Sampled approximately every 100 ms, averaged between executions. WAL measures the progress of the cluster record during the load. It does not measure the memory of the server or its CPU. The aggregate rows / s divide four million between the sum of seconds of each couple.

With 1 000 batches, confirm every 10 000 instead of 1 000 reduced the average time by only 0.47%, with opposite results per round. With confirmations of 10 000, the shift from 1 000 to 10 000 batches reduced the average time by 10.44% and was faster in both rounds. No clear savings were observed WAL. Default values for other drivers are maintained.

The six tables coincided with the historical footprint BATCH additional 1 000 limit and 10 000 transaction, row 4 001 doubled a key after four complete batches. PostgreSQL returned 23505 and the destination was empty. Ferron reported 4 001 reverted rows, zero confirmed and zero unknown.

To reproduce, use `./scripts/pdi/postgres.ps1 -Csv docs/customers.csv -Phase2313 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='`. In results.csv, the mode suffix indicates the rows by transaction and send_limit maximum per batch. Batches and commit meters are checked when running each case. The test uses the existing plugin without changing the installation.

## 23.14 Optional adaptive JDBC batching

Phase 23.16 replaces the initial adjustment rules described in this section.

In Spoon opens Ferron Database Output and brand **Adaptive JDBC batches** under Batch size. It is offered in BATCH and AUTO. It only acts if the mode selected in execution is BATCH. JDBC individual and BULK They ignore the option `Ferron adaptive JDBC batches enabled. Commit interval unchanged.` confirms activation FERRON_OUTPUT_PROFILE.

The option starts off in new steps and in previous transformations. It is saved by step in the KTR and in the repository with the key `ferron_adaptive_batches` (And / N). When you unmark and save it, the fixed batch is recovered API Java allows you to opt for this behavior with `writer.enableAdaptiveBatches()` before writing.

The box off does not create the adaptive driver, the heap is not consulted and no time is taken to adapt batches. Only one activation check is left for each batch, without a row evaluation. The diagnostic profile, if activated separately, continues to take its own measurements.

With the box active each writer starts with the minor of Batch size and FERRON_JDBC_BATCH_LIMIT, If defined. Evaluates only successful complete batches. The last fraction of the batch does not alter the adjustment. The following thresholds are experimental.

- If execution takes at least 100 ms or JVM use at least 90% of your maximum heap, the next batch is low in half, with a minimum of 128 rows or the limit set if less.
- After three consecutive complete batches of up to 40 ms with heap use less than 75%, the size is doubled to the maximum set. In the intermediate area it retains the size and restarts the recovery counter.
- The measurement includes all the JVM The policy limits the parameters accumulated by the driver without reducing the remaining rows of Pentaho. It does not change the confirmations, does not retry errors or alter the rollback.

In H2 an initial delay of 120 ms was simulated. For 512 rows with a 256 limit of batch, the fixed mode sent 256 + 256 and the adaptive 256 + 128 + 128. Also the topes, recovery, rollback, the XML dialogue SWT. AUTO chose BATCH with CSV and Ferron CSV Input. 80 Java tests passed plus integration checks. No postgreSQL gain has been measured or a repository tested PDI Keep the option off for stable loads until you compare to your driver.

ZIP of evidence `target/pdi-output/ferron-output.zip`, SHA-256 `04bbee02b3706a6956ed4fe048f52b12cf08b9b81157e0779895716143f94192`.

## 23.15 Comparison of fixed and adaptive batches in PostgreSQL

For this load it is recommended to maintain **Adaptive JDBC batches** The policy reduced the average peak of heap by about 11.6 MiB and increased the average duration by 7.85%. Each way won a round. With two observations by way, no stable penalty can be attributed to the adjustment or the cost of evaluating the policy.

[Results by load](benchmark/output-adaptive-23-15.csv). Windows, PDI 8.3, pgJDBC 42.2.5 and PostgreSQL 17 isolated local ZIP of 23.14, one JVM new, a new table, the two million rows of customers.csv, Ferron Input FTB1 with prefetch and 800 blocks, 10 000 queue, reWriteBatchedInserts = true, BATCH with a limit of 10 000 and a commitment interval. The profile was activated in both modes to count calls.

| Mode | Time s | Rows / s | Sent | Pico heap MiB | GC ms | WAL MiB | executeBatch s | commitment s | P95 µs query |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Fixed | 29.6560 | 67440 | 200.0 | 659.4 | 232.0 | 560.5 | 22.184 | 4.381 | 447.5 |
| Adaptive | 31.9835 | 62532 | 401.5 | 647.8 | 227.0 | 561.2 | 19.197 | 9.293 | 446.5 |

The rows / s are calculated by dividing four million by the sum of the times of each couple. The other columns are mean of two executions. The time of execution batch and of commit is accumulated by load JVM complete sampled approximately every 100 ms WAL includes cluster activity. The memory of the server was not measured.

The fixed mode made 200 batches per load. The adaptive made 402 and 401, maintaining 200 confirmations. The time accumulated in executeBatch fell, but the time of commit went up on average. The test does not identify the cause of that variation. The adjustment changes the number of calls and therefore does not isolate the cost of the checks.

60 indexed reference queries were conducted per execution and one approximately every 100 ms during loading, on a temporary table of 10,000 keys on another connection CSV includes the number of samples, median and percentile 95 of each period. The upper position of 0.95 × samples was used in the ordered list. The difference of 1 µs between the mean of P95 low load does not demonstrate an advantage for concurrent queries. This light probe does not represent a saturated server.

Eight million rows were verified in four destinations and each table coincided with the reference footprint. In each mode a duplicate was also tested in row 4 001 with batches up to 1 000 and confirmation every 10 000. SQLState 23505, zero confirmed rows and empty destination was checked.

To reproduce, use `./scripts/pdi/postgres.ps1 -Csv docs/customers.csv -Phase2315 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='`. The target execution directory retains results.csv and test -N.csv for each load. The test verifies the active mode by recording, validates the number of commitments and eliminates the test cluster. No change Spoon is required.

## 23.16 Stabilization of adaptive batches

The box **Adaptive JDBC batches** still off by default. No controls were added per row, changes in XML no measurements to fixed mode. When it is active and the effective mode is BATCH, each writer only evaluates successful complete batches. Policy retains its status between transactions of the same execution.

- Three consecutive batches of at least 100 ms reduce the shipping size by half. A lower response to that threshold cuts the streak.
- After a change, four complete batches are ignored for latency decisions. Then three consecutive batches up to 40 ms with less than 75% of the occupied heap are needed to double the size.
- Two consecutive measurements with heap occupancy of at least 90% reduce the batch even during stabilization by half JVM.
- The minimum is still 128 rows or the maximum set if it is smaller. The maximum respects Batch size and FERRON_JDBC_BATCH_LIMIT. The commitment interval does not change.

82 Java tests passed, integration tests and dialogue SWT. In H2, by taking 120 ms each of the first three batches, the fixed mode sent four blocks of 256. The adaptive sent three blocks of 256 and two of 128. The interruption of rachas, the sustained memory and the limits of recovery were verified separately.

### Validation with PostgreSQL 17

[Results by load](benchmark/output-adaptive-23-16.csv). The 23.15 protocol was repeated with the new ZIP and the same command `./scripts/pdi/postgres.ps1 -Csv docs/customers.csv -Phase2315 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='`. Two load per mode, in fixed, adaptive, adaptive, fixed order. The profile was used in both modes. Each load confirmed 200 transactions of 10,000 rows. Each column shows the average of two executions except the aggregate speed. P95 corresponds to the indexed control query during the load.

| Mode | Time s | Rows / s | Sent | Pico heap MiB | GC ms | WAL MiB | executeBatch s | commitment s | P95 µs query |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Fixed | 28.7045 | 69675 | 200.0 | 659.8 | 213.0 | 560.4 | 20.708 | 4.776 | 421.0 |
| Adaptive | 30.6055 | 65348 | 388.0 | 666.9 | 225.5 | 561.0 | 19.201 | 8.383 | 424.0 |

The adaptive batches went from 401.5 in the series before 388 in this. The series were executed at different times. In this direct comparison the adaptive mode took 6.62% more than the fixed and its mean peak of heap was 7.1 MiB greater. The second round favored the adaptive by only 129 ms. It is recommended to maintain the fixed mode for this load. These tests do not demonstrate a general improvement or simulate sustained memory pressure in PostgreSQL.

The four tables coincided with the historical footprint. The two duplicate key tests verified the rollback with zero rows stored. The temporary cluster was removed. SHA-256 of the ZIP `bd655d290aba931121fec3f04df7c3ad18a23fe03f0764b40878d1089d93040a`.

## 23.17 Combined memory, latency and contention stress in PostgreSQL

[Cargo measurements](benchmark/output-stress-23-17.csv). The ZIP of 23.16 without changing the plugin. Windows, PDI 8.3, PostgreSQL 17 isolated premises, CSV of two million customers, BATCH with limit and confirmation interval of 10 000, queue of 10 000, active profile and inlet blocks of 800. Each load started in a JVM new with -Xmx256m, compared to 2 048 MiB of the previous phase.

Three connections competed for the same transactional block of PostgreSQL and held it about 8 ms per query. In each multiple index of 10 000 a trigger of the isolated table acquired that lock and added a rotating wait of 0, 20, 40 or 60 ms. latency was introduced on the server, visible from JDBC. The driver was not changed or network loss was simulated. 8 494 queries were recorded from the three customers and there was at least one session blocked in the 1,796 samples. This shared resource was saturated. The samples include the stress customers and do not show global saturation or that the writer was always blocked.

| Order | Mode | Time s | Sent | Peak executeBatch ms | P95 before / during µs |
|---:|---|---:|---:|---:|---:|
| 1 | Fixed | 48,700 | 200 | 243,65 | 503 / 391 |
| 2 | Adaptive | 47,435 | 401 | 211,49 | 595 / 375 |
| 3 | Adaptive | 47,725 | 411 | 210,90 | 560 / 360 |
| 4 | Fixed | 49,987 | 200 | 4 060,38 | 549 / 402 |

| Mode | Time s | Rows / s | Sent | Pico heap MiB | GC ms | WAL MiB | executeBatch s | commitment s | P95 µs query |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Fixed | 49.3435 | 40532 | 200.0 | 194.4 | 2290.5 | 560.8 | 37.277 | 8.386 | 396.5 |
| Adaptive | 47.5800 | 42034 | 406.0 | 196.3 | 1966.5 | 561.9 | 36.553 | 7.269 | 367.5 |

The mean mean mode and speed are shown as added in 23.16. The adaptive took 3.57% less, with a mean peak of heap 1.9 MiB greater. The accumulated GC dropped by 14.1%. The call of 4.06 s on the last fixed load exceeds the cumulative difference of 3.527 s between the two modes. This measurement was retained. With two rounds and three combined factors cannot be attributed a stable advantage to the algorithm or identify what factor produced it. The indexed control query uses an independent table and does not compete for the block JVM was sampled approximately every 100 ms. Limiting heap does not guarantee that it has activated the 90% threshold of the policy.

The four tables coincided with the historical footprint and the four executions made 200 commitments each. After the loads, two additional unsupported tests checked the rollback against a duplicate key and zero rows stored. The temporary cluster was removed. It is recommended to keep the fixed mode as default and to repeat the factors separately before activating the production adjustment.

Reproduction with `./scripts/pdi/postgres.ps1 -Csv docs/customers.csv -Phase2317 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='`. The running directory under target retains results.csv, probe-N.csv probes and records of each step CSV published, queries counts stress queries, blockedSessions sum sessions blocked by sample, withBlockers counts samples with blocks and observations total samples.

## 23.18 Independent memory, latency and contention tests

[Results by implementation](benchmark/output-stress-23-18.csv). Windows, Java 8, PDI 8.3 and PostgreSQL 17 temporary local. The 23.16 package was used without changing policy. Each load read the two million rows of docs / customerss.csv with FTB1, prefitch and blocks of 800. 10 000 queue, mode BATCH, batches of up to 10,000, confirmations every 10,000, reWriteBatchedInserts and active profile. Each test started a JVM new and wrote in an empty table with primary key. The second round reversed the order of the scenarios and the modes.

All tables used a trigger in the multiple indices of 10,000. The indexed query probe of 23.15 was maintained in all four scenarios.

- Reference to -Xmx2048m and trigger without delay or lock.
- Heap limited with -Xmx256m as the only change.
- Lentency with -Xmx2048m and breaks of 0, 20, 40 and 60 ms in rotation within the trigger. It simulates delay in the server, without altering the driver or the network.
- Contenement with -Xmx2048m and three additional connections that compete for the same transactional block that takes the trigger. Each client keeps the block about 8 ms per query. The trigger does not add artificial breaks. The 8 340 stress queries produced blockages in the 1 492 observations of this scenario and in none of the 3 851 other observations. The count covers all sessions, not only the writer.

| Scenario | Mode | Round 1 s | Round 2 s | Average s | Rows / s | Sent | Pico heap MiB | GC ms | P95 µs query |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Reference | Fixed | 37.323 | 31.050 | 34.1865 | 58503 | 200.0 | 659.7 | 232.5 | 414.5 |
| Reference | Adaptive | 31.254 | 29.969 | 30.6115 | 65335 | 397.0 | 657.0 | 228.0 | 454.5 |
| Limited Heap | Fixed | 29.775 | 36.697 | 33.2360 | 60176 | 200.0 | 196.3 | 2284.0 | 447.0 |
| Limited Heap | Adaptive | 26.726 | 33.323 | 30.0245 | 66612 | 389.5 | 182.2 | 1885.5 | 432.5 |
| Latency | Fixed | 40.311 | 38.689 | 39.5000 | 50633 | 200.0 | 657.5 | 259.5 | 427.5 |
| Latency | Adaptive | 39.639 | 40.752 | 40.1955 | 49757 | 397.0 | 646.3 | 252.5 | 417.0 |
| Contenement | Fixed | 37.985 | 39.465 | 38.7250 | 51646 | 200.0 | 651.2 | 269.0 | 394.5 |
| Contenement | Adaptive | 34.944 | 47.357 | 41.1505 | 48602 | 397.0 | 650.0 | 267.0 | 389.5 |

Rows / s is calculated over four million rows and the accumulated time of both rounds JVM, collection time and P95 The data is checked out of the loading time. All cases made 200 commitments and the 16 tables coincided with the historical footprint. Two additional tests of double key without injected stress left zero rows behind the rollback.

In reference and with limited heap the adaptive took 10.46% and 9.66% less respectively and won the two rounds. With 256 MiB the mean peak fell from 196.3 to 182.2 MiB. The longer calls to execution in fixed mode with limited memory lasted 3.668 and 2.726 s, compared to 0.138 and 0.591 s in adaptive. The sample does not show that the memory pressure has triggered the adjustment. The peaks were sampled every 100 ms approximately.

With latency and with contention each mode won a round. The adaptive took on average 1.76% and 6.26% more respectively. A pause of 2,794 s in the second adaptive case with contention contributed to the variation. The reference differs from 23.16 even with the same package. It is necessary to test the option with limited memory and to keep the default fixed mode until more repetitions are available in the destination environment.

To repeat from the root with JAVA_HOME configured and both plugins compiled, runs the following commands. It replaces the directory with the route indicated in Isolated run. The exporter checks the matrix, prints, confirmations, customer activity and rollback results before writing stress.csv in that directory.

```powershell
./scripts/pdi/postgres.ps1 -Csv docs/customers.csv -Phase2318 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='
py -3.12 scripts/pdi/export_stress.py target/ferron_ID
```

## 23.19 Batch adjustment strategies JDBC

In Ferron Database Output, the selector **Adaptive JDBC batches** replace the previous box. It is enabled in BATCH and AUTO and only acts when the effective mode is BATCH. The commitment interval is preserved and the shipping size is respected `FERRON_JDBC_BATCH_LIMIT`.

| Strategy | When it reduces the batch by half |
| --- | --- |
| OFF (Default) | Maintains fixed size without measuring memory or latency for adjustment. |
| MEMORY | Two consecutive readings with at least 90% of the maximum heap of the JVM in use. |
| LATENCY | Three consecutive calls to `executeBatch()` 100 ms or more. |
| BALANCED | either of the two conditions. |

Only complete batches are evaluated. The minimum is 128 rows or the maximum set if less. After a change, four batches are expected before the latency and recovery evaluation. Memory pressure can reduce the batch during that wait. Three favourable consecutive batches double the size to the limit. MEMORY requires less than 75% of used heap, LATENCY requires 40 ms or less and BALANCED requires both conditions. The optional profile `FERRON_OUTPUT_PROFILE` remains independent.

The XML and the repository of Pentaho keep `ferron_adaptive_strategy`. If missing, the old box `ferron_adaptive_batches` with active Y value BALANCED and N or active absence OFF. The versions that only read the box interpret MEMORY and LATENCY how BALANCED.

In Windows, they passed 84 Maven tests and integration with PDI 8.3, H2, CSV native, Ferron CSV dialogue SWT. With 1 024 rows and three initial batches, slow simulated, OFF and MEMORY sent four batches of 256. LATENCY and BALANCED They sent three of 256 and two of 128. All confirmed the 1 024 rows. Phase 23.20 compares the strategies in PostgreSQL. The stored one is to be validated in an external repository.

## 23.20 Strategies JDBC under load in PostgreSQL 17

[Results of the 32 loads](benchmark/output-stress-23-20.csv). Windows, PDI 8.3, Java 8, PostgreSQL local temporary and Ferron Database Output in BATCH. Each load processed two million rows of customers.csv with FTB1, prefitch and blocks of 800. The order was reversed in the second round. The 64 million rows accumulated reproduced the reference footprint on each load. Each execution did 200 commitments of 10 000 rows and generated between 587,2 and 588,9 MB of WAL. The four additional duplicate key tests reversed 4 001 rows per strategy and left zero stored.

- baseline uses 2 048 MiB of maximum heap.
- heap limits the JVM at 256 MiB.
- latency adds 0, 20, 40 or 60 ms every 10 000 rows by a trigger.
- contention uses three customers who compete for a PostgreSQL advisory block.

R1 and R2 columns measure seconds by transformation. The performance divides two million rows between the average time. The last four columns measure the batches JDBC, the Java heap peak, the garbage collection time and the 95 percentile of an indexed control query on another table during loading. The heap excludes the memory of the PostgreSQL server.

| Scenario | Mode | R1 s | R2 s | Average s | Rows / s | Sent | Heap MiB | GC ms | p95 µs |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | OFF | 28.101 | 36.872 | 32.4865 | 61564 | 200 | 667.3 | 241 | 462 |
| baseline | MEMORY | 31.720 | 31.915 | 31.8175 | 62858 | 200 | 660.0 | 220 | 426 |
| baseline | LATENCY | 28.047 | 27.907 | 27.9770 | 71487 | 397 | 650.7 | 235 | 453.5 |
| baseline | BALANCED | 30.934 | 31.057 | 30.9955 | 64525 | 397 | 658.6 | 222.5 | 427.5 |
| heap | OFF | 30.025 | 32.374 | 31.1995 | 64104 | 200 | 196.0 | 2237.5 | 469 |
| heap | MEMORY | 30.532 | 32.872 | 31.7020 | 63088 | 200 | 201.5 | 2314 | 463 |
| heap | LATENCY | 31.133 | 30.305 | 30.7190 | 65106 | 397 | 198.9 | 1892.5 | 456 |
| heap | BALANCED | 32.091 | 32.323 | 32.2070 | 62098 | 397 | 193.6 | 1888 | 433 |
| latency | OFF | 37.754 | 39.555 | 38.6545 | 51740 | 200 | 600.2 | 267.5 | 392 |
| latency | MEMORY | 37.925 | 38.781 | 38.3530 | 52147 | 200 | 662.8 | 247.5 | 456.5 |
| latency | LATENCY | 40.023 | 41.638 | 40.8305 | 48983 | 397 | 654.6 | 248 | 414 |
| latency | BALANCED | 38.315 | 41.280 | 39.7975 | 50254 | 397 | 661.7 | 249.5 | 420.5 |
| content | OFF | 38.947 | 39.714 | 39.3305 | 50851 | 200 | 664.6 | 258 | 389 |
| content | MEMORY | 45.056 | 39.221 | 42.1385 | 47463 | 200 | 647.7 | 251 | 389 |
| content | LATENCY | 40.163 | 41.674 | 40.9185 | 48878 | 397 | 666.3 | 254.5 | 383 |
| content | BALANCED | 38.419 | 42.647 | 40.5330 | 49343 | 397 | 651.9 | 250 | 375.5 |

Keep OFF as initial value. LATENCY received the lowest average time in baseline and heap, but with induced delays it took 5.6% more than OFF. MEMORY maintained the same 200 batches that OFF in all charges. BALANCED reduced the average GC time by 15.6% with limited heap compared to OFF, Although the transformation took 3.2% more. With two rounds per combination and variation between executions, it is necessary to repeat with the actual load before changing the configuration.

To play on Windows with the compiled plugins, run from the root and replace the second command path with the directory indicated in the register.

```powershell
.\scripts\pdi\postgres.ps1 -Csv docs/customers.csv -Phase2320 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='
py -3.12 scripts/pdi/export_stress.py target/ferron_ID
```

## 23.21 Dynamic latency reference JDBC

LATENCY and BALANCED learn the rhythm of each writer without changing the saved configuration. OFF follows as default. MEMORY the writer only evaluates full batches and keeps the limit of batch and the time of commitment independent.

1. It takes the median of the first five times per row, BALANCED keep on responding to memory pressure.
2. The expected time is the reference per row multiplied by the rows of the batch. At maximum size, each sample without detected memory pressure and below the slow threshold updates the reference with a weight of 1 / 8.
3. Three consecutive batches of at least twice the expected time and at least 100 ms reduce the batch by half. The reference is kept while the size is reduced.
4. After four stabilization batches, three consecutive times up to the greater 40 ms to 125% of the expected time allow the batch to double to the limit. BALANCED also requires that the heap used is below 75%.

A constant delay from the start can be part of the reference. The algorithm detects relative deterioration and does not identify the cause of a wait. Automated tests cover boot with extreme values, gradual drift, sustained duplication of time and recovery. They passed 87 Maven tests and integration with H2, PDI 8.3 and SWT.

### Comparison with PostgreSQL 17

[Results by implementation](benchmark/output-stress-23-21.csv). The protocol and the 23.20 commands were repeated with the new package. R1, R2 and a half are expressed in seconds. Sites, heap peak, GC time and p95 of the control query are averages of the two rounds.

| Scenario | Mode | R1 s | R2 s | Average s | Rows / s | Sent | Heap MiB | GC ms | p95 µs |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | OFF | 32.927 | 29.484 | 31.2055 | 64091 | 200 | 657.6 | 258 | 459 |
| baseline | MEMORY | 38.566 | 38.647 | 38.6065 | 51805 | 200 | 661.7 | 228 | 426 |
| baseline | LATENCY | 28.855 | 36.925 | 32.8900 | 60809 | 200 | 660.9 | 225 | 460.5 |
| baseline | BALANCED | 34.438 | 32.690 | 33.5640 | 59588 | 200 | 664.9 | 247.5 | 473 |
| heap | OFF | 37.331 | 42.819 | 40.0750 | 49906 | 200 | 198.9 | 2030.5 | 437.5 |
| heap | MEMORY | 35.440 | 32.574 | 34.0070 | 58811 | 200 | 197.3 | 2239.5 | 456 |
| heap | LATENCY | 26.560 | 38.198 | 32.3790 | 61768 | 200 | 198.8 | 2196.5 | 443.5 |
| heap | BALANCED | 29.650 | 36.809 | 33.2295 | 60187 | 202 | 200.3 | 2065 | 459 |
| latency | OFF | 41.374 | 40.733 | 41.0535 | 48717 | 200 | 658.8 | 257.5 | 417 |
| latency | MEMORY | 37.639 | 55.237 | 46.4380 | 43068 | 200 | 656.9 | 267.5 | 409 |
| latency | LATENCY | 36.355 | 50.476 | 43.4155 | 46066 | 200 | 657.5 | 268 | 447.5 |
| latency | BALANCED | 39.911 | 53.440 | 46.6755 | 42849 | 200 | 550.8 | 305 | 446 |
| content | OFF | 40.731 | 76.902 | 58.8165 | 34004 | 200 | 588.6 | 290.5 | 387.5 |
| content | MEMORY | 42.122 | 53.883 | 48.0025 | 41664 | 200 | 576.1 | 260.5 | 391 |
| content | LATENCY | 39.316 | 41.081 | 40.1985 | 49753 | 200 | 663.0 | 255 | 377 |
| content | BALANCED | 49.499 | 39.009 | 44.2540 | 45194 | 200 | 654.2 | 256 | 387 |

The 32 loads kept the reference footprint and the 200 commitments for two million rows. The four duplicate key tests left zero rows stored. LATENCY and BALANCED The total number of batches from 6 352 to 3 204 (49.56% less) BALANCED with limited heap in the second round made 204 batches. The profile does not allow to attribute that adjustment to a specific signal.

The accumulated time of LATENCY from 280,890 to 297,766 and from BALANCED from 287,066 to 315,446 s. OFF It also went from 283,342 to 342,301. The variation between rounds and between sessions prevents the attribute of the speed change to the algorithm OFF The two versions should be alternated in the same session and a sustained delay introduced after learning to isolate the effect on performance.

## 23.22 Direct latency comparison

[36 load measurements and final validation](benchmark/output-latency-23-22.csv). PDI 8.3, PostgreSQL 17 temporary, Java 8, BATCH with LATENCY, 10 000 rows by commit. Isolated copies of the 6 policies were implementeddc4dc2 and 988e056 with the same trace by full batch. The sample contains the first 250 000 row of custodiers.csv. The order was alternated by couple and round in the same instance with JVM Each version processed 4.5 million rows in three rounds per stage. All sample loads coincided in print and confirmed 25 transactions each.

| Scenario | Median 23.20 (s)) | Median 23.21 (s)) |
|---|---:|---:|
| Normal | 4.354 | 4.124 |
| 256 MiB Heap | 4.651 | 4.594 |
| Progressive delay | 7.761 | 13.095 |
| Sudden saturation | 10.432 | 10.739 |
| Contention with three clients | 5.393 | 4.837 |
| Recovery | 6.657 | 5.988 |
| Medium-sized | 39.248 | 43.377 |

The maximum heap was 2 048 MiB except in the memory test. From row 70 000, a trigger added 20 more per 10 000 rows in the progressive test and 350 m every 10 000 in the sudden. In recovery, the delay of 350 ms was only applied between rows 70 000 and 120 000 even.

- 23.21 won four scenarios and reduced the accumulated batches from 817 to 513 (37.2%). The median peak of heap sampled increased from 269.1 to 275.6 MiB.
- In the ramp, 23.21 kept the whole batch in the three rounds. 23.20 had already reduced it before the delay began. The difference of 5.334 s in this scenario decided the result. With only three rounds and important variations, it is appropriate to maintain OFF as default.
- In the light of the sudden delay, 23.21 reduced to 5 000 in row 90 000. The median was 1 456 ms from row 60 000. In recovery it returned to 10 000 in row 135 000, median of 198 ms from row 120 000. 23.20 did not recover the initial size on those three charges CSV, empty times indicate that the transition was not observed in the corresponding window. The trace expresses accumulated row and new size.
- 23.20 was the least sum of medium CSV corresponds to its normal validation with two million rows in 32.299 s, 61 921 rows / s, 393 batches, 200 commitments and the expected historical footprint. Only the selected version was assessed on a large scale.
- Double key (23505) and query cancellation were verified during writing (57014) in both versions. Each case reversed 4 001 rows and left zero stored. The first series repeated the duplicate key of 23.21. After correcting the order, the four cases were repeated in another isolated instance.

### Reproduction

With the compiled plugins and the two available Git commitments, run from the root. Replace the folder with the one indicated when starting. The exporter supports as an optional second argument the folder of another series of rollback obtained with `-RollbackOnly2322`.

```powershell
.\scripts\pdi\postgres.ps1 -Csv docs/customers.csv -Phase2322 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='
py -3.12 -B scripts/pdi/export_latency.py target/ferron_ID
```

## 24. Optional length validation

**Status** — 24.1 through 24.4 tested with H2 and 24.5 with PostgreSQL 17 on Windows. The phase 24.6 was found with H2 and PostgreSQL 17. 24.7 tested with seven engines on Windows. 24.8 tested with PostgreSQL 17. Oracle Earrings live for 24.7.

### Expected flow

```mermaid
flowchart TD
    A[Receive a Pentaho row] --> B{Validation enabled?}
    B -- No --> G[Add to batch]
    B -- Yes --> C{More selected fields with applicable limits?}
    C -- No --> G
    C -- Yes --> D[Read next mapped field]
    D --> E{Over limit?}
    E -- No --> C
    E -- Yes --> F[Stop validation and count one rejection]
    F --> H[Record the first cause only]
    H --> I{Error hop configured?}
    I -- Yes --> J[Send the row to the error hop once]
    I -- No --> K[Discard row]
    J --> L[Continue with next row]
    K --> L
    G --> M[Write through JDBC or BULK when ready]
    M --> L
```

Example of acceptance: if the name supports 50 characters and receives 65, that row is rejected without assessing the last name or the mail. If the other 9 999 records are valid, the 9 999 can reach the writer. The database continues to apply its restrictions, including those that are outside the length validation.

### Implementation plan

| Phase | Delivery | How to verify it |
|---|---|---|
| 24.1 | Get name, type JDBC, native type and text length from JDBC or cache. | Direct and saved metadata deliver the same limit and respect the mapping order. |
| 24.2 | Show type and length in the Spoon table. Add a global box and selection by column. | Get fields shows known lengths. The above transformations open with the option off. |
| 24.3 | Prepare the selected fields once and validate before adding to the batch. | A second instrumented field is never consulted after the first one has failed. With the option off the route is omitted. |
| 24.4 | Integrate the Pentaho error flow when configured. | Issue a single row by rejection with code, column, limit and length observed. |
| 24.5 | Apply the same discard in JDBC, BATCH and BULK. | An invalid row at the beginning, in the middle or at the end is left out of the batch. Also try a completely invalid batch and avoid truncating the table by a rejected row. |
| 24.6 | Accumulate warnings for first failed column and show a summary. | No fate errors, received = accepted + rejected. Avoid messages per row and sensitive values. |
| 24.7 | Verify the length units per driver and engine. | Try accents, emojis, multibyte strings, exact limits and unlimited types. To avoid rules whose unit cannot be determined with certainty. |
| 24.8 | Measure cost with 250 000 rows per load. | Compare off, no-error and no-fault option and turn on rejections. Check counting, content, memory and speed. |

### 24.1 Target metadata

`Destination.columns` gets data by means of existing query without rows. `DestinationColumn` conserves name, code JDBC, driver type name, accuracy, scale and nullability. `textLength()` returns an optional length from the accuracy of recognized text types of families CHAR, VARCHAR, NCHAR and NVARCHAR. A length informed by JDBC still requires to confirm how the engine measures it.

The numerical types, dates, binary, LOB, TEXT, unknown names, non-positive details and the integer marker.MAX_VALUE a driver can report a synthetic precision for columns without a limit. This phase does not use that figure to reject records.

`TableMetadataCache.Lookup.resolveColumns` retains the order of destination and reuses the XML version 1 without new tags. A reusable cache avoids query except when you ask to check the schema or to truncate the table. Without that check, an external length change can leave the cache out of date until refresh it. The writing path that only needs the codes JDBC is preserved.

The separate tests in `TableMetadataCacheTest` cover VARCHAR(35), CHAR(7), DECIMAL(12.2), date, CLOB, binary, optional metadata absent, inverted mapping, reading of XML and changes in VARCHAR(50) a VARCHAR(70). The integration into PDI 8.3 with Java 8 and H2. Control of other engines is pending.

### 24.2 Map table and column selection

Version 24.2 only saved the configuration. Since 24.3 is applied when running. The validation box of the schema when running remains independent.

1. Open Ferron Database Output and select connection, schema and table.
2. Use **Get fields** to rebuild the mapping by name. If you already have manual mapping, use **Refresh methadata** to update the types and lengths without replacing them. It also works with the cache off.
3. Active **Enable field length validation** and brand **Validate** only text boxes with known length and assigned input field are enabled. Disable the general box keeps individual selections.
4. Press **OK** to save. **Cancel** discards changes in dialogue.

| Database column | Input field | Data type | Length | Validate |
|---|---|---|---:|---|
| ID | id | INTEGER | | Disable |
| LABEL | name | VARCHAR | 100 | Selectable |

The type and length are read only. The type name depends on the driver. An empty length cell indicates that there is no usable text limit. If there is a snapshot, the dialog shows your data when opening. Without cache, use **Refresh methadata** to recover the lengths and enable the boxes. Change the destination to clean the data and selections from the previous destination.

The label `ferron_length_validation` of the KTR and the repository attribute of the same name keep the general option and the columns chosen by destination name. The old transformations are opened with the option deactivated. The no-input columns are omitted when saving.

They were tested on Windows with PDI 8.3, Java 8 and H2 repeated load, mapeor soda, type selection, cache reopening, cancellation and persistence in KTR. Repository attribute serialization was tested without connecting an external repository.

### 24.3 Reject rows at the first length violation

**When you update from 24.2, the selections you saved on start to rule out rows.** Check the mapping before running. Without the general box or selected columns, the pass retains the previous writing route and omits the validation path.

The step prepares the rules once per copy, in order of mapping, with the lengths obtained from cache or from JDBC. Stop DELETE only consider keys. Pentaho String entries are checked with a known text destination and limit. incompatible selections are omitted with a notice. Nails pass without validation of length.

The first chain that exceeds its limit increases **Rejected** Once and end processing of that row before booking space in the batch. The row is completely discarded, without cutting values. From 24.6 the execution record summarizes the rejections per column at the end. From 24.4 you can keep the original row by the flow of Pentaho errors.

Since 24.7 the unit depends on the engine and the type of destination. The limits in bytes, units UTF-16, driver conversions and other destination restrictions can continue to cause errors. If the schema is modified, update the cache or activate your check.

The immediate cut was verified with a second instrumented field PDI 8.3, Windows, Java 8 and H2 were tested CSV native with deferred conversion and Ferron CSV, both with JDBC and BATCH. With VARCHAR(1), A and C reached the table and the middle row too long was rejected. By repeating with three invalid rows and active table truncate, the two previous rows remained intact. Phase 24.5 includes PostgreSQL.

### 24.4 Native Pentaho error handling

1. In Ferron Database Output active **Enable field length validation** and marks the columns in **Validate**.
2. Add a receiving step, for example **Dummy (do nothing)** to count rejections or **Text file output** to keep them.
3. In Spoon, open **Define Handling Error** from the context menu of Ferron Database Output. Enable error management and choose the receiving step as a error destination. Configure the names of the diagnostic fields without duplicating existing names.
4. Save the transformation. Check the counter **Rejected** and the rows read by the receiver. The rejection limits set in Pentaho can stop the transformation.

The receiver receives the original input row, including the unmapped columns, and the diagnostic fields you configure. Choose an appropriate destination for these data. Example with the Lin, Ana and a destination input value LABEL length 1.

| Pentaho field | Suggested name | Example value |
|---|---|---|
| Number of errors | `error_count` | 1 |
| Fields with error | `error_column` | LABEL |
| Error codes | `error_code` | FERRON_LENGTH_EXCEEDED |
| Description | `error_description` | Field length exceeded: limit = 1 current = 8 unit =UTF16_UNITS |

Only the first excess length is reported in order of mapping. Pentaho counts a row rejected for each call to `putError`. Without active flow, Ferron counts and discards the row. The connection, writing and transaction errors keep its previous behavior.

Windows tests with Java 8, PDI 8.3 and H2. It was kept and reopened KTR with a Dummy receiver for CSV and Ferron CSV in JDBC and BATCH. In each combination, the original row, the four diagnoses, two insertions and one rejection were verified. With three invalid rows, three rejections were received, zero insertions were received and the table was kept with activated table truncate. The phase 24.5 cover BULK in PostgreSQL.

### 24.5 Row rejection in JDBC, BATCH and PostgreSQL COPY

[Results of 42 cases](benchmark/output-length-24-5.csv). Functional tests on Windows with Java 8, PDI 8.3, Ferron CSV The temporary input and PostgreSQL 17. Each combination was run with and without error flow, with two-row batches and active table truncate JDBC, BATCH, BULK per batch, Continuous COPY CSV, COPY with commitment every two rows, COPY binary and COPY binary with double buffer.

| Scenario | Received | Written | Rejected | Sent to flow if active | Previous row preserved |
|---|---:|---:|---:|---:|---|
| clean | 8 | 8 | 0 | 0 | No |
| mixed | 8 | 5 | 3 | 3 | No |
| all | 8 | 0 | 8 | 8 | Yes |

The columns first_name and last_name Three characters were admitted. In mixed, rows 1, 4 and 8 failed. The first and the last were over both limits first_name in those rows, respecting the order of the mapping. The row 4 failed in last_name. The three-character values were accepted. The stored identifiers, the pass counters and, where appropriate, the first cause and code of each rejection were checked.

The 24 profiles of COPY in streaming confirmed the format, the double buffer, the confirmed rows and the number of commands COPY. The mixed ones used a continuous command or three commands with two-row commits. There was no rollback in these profiles. These small tests verify functional behavior. Performance measurements correspond to 24.8.

To repeat on Windows with the Java and Ferron Input modules compiled, run from the root with JAVA_HOME pointing at JDK 8. The second command generates its own CSV, Start PostgreSQL local in a temporary port, check the identity of the instance and delete your data when you finish. The file length-results.csv is in the directory indicated by Isolated run.

```powershell
$env:PDI_HOME = 'C:\data-integration'
py -3.12 -B scripts/pdi/test_output.py --integration
.\scripts\pdi\postgres.ps1 -Phase245 -PdiHome $env:PDI_HOME
```

### 24.6 Length rejection summary

In **Execution Results → Logging**, use the Basic level or more detailed and search `Ferron length validation received=`. Each copy of the step with active rules emits a line when normally finished. If there are rejections, the line includes `WARNING`. The summary omits the input values. No need to activate the performance profile.

Example of the mixed test in PostgreSQL 17

```text
WARNING: Ferron length validation received=8 accepted=5 rejected=3 rejectionRate=37.5% firstFailures=[first_name=2, last_name=1]
```

| Metric | Meaning |
|---|---|
| received | Rows received by this step copy. |
| accepted | Rows that passed length checks. Check destination metrics to confirm writes. |
| rejected | Rows discarded or routed because of length, counted once per row. |
| rejectionRate | 100 × rejected / received, or 0% for empty input. Sum the counters across copies before computing a combined rate. |
| firstFailures | Counts by the first failing destination column. Omitted when there are no rejections. |


The columns are counted in order of mapping. The percentage and text are calculated once at the end. If the step is interrupted or the writing fails, the final summary may be missing. The individual detail remains available by the flow of Pentaho errors.

The 42 cases of 24.5 were repeated with automatic check of a line by execution, the counts, the percentage, the columns and the presence of WARNING The unit tests also cover empty input, 15 rejections between two million rows (0.00075%) and more than the maximum of a 32-bit integer.

### 24.7 Unicode lengths by database

Each copy resolves the unit when preparing the active rules. SQL Server and Oracle consult additional metadata when opening the session, even with cache. No queries per row or changes in the XML. The error detail includes `unit`. If a reliable unit is not identified, that rule is omitted and how many are active is advised.

| Tested engine | Column | Unit | Accepted | Rejected |
|---|---|---|---|---|
| PostgreSQL 17.11 | VARCHAR(2) | CODE_POINTS | 😀é | 😀é東 |
| MySQL 8.2.0 and MariaDB 11.4.5 | VARCHAR(2) utf8mb4 | CODE_POINTS | 😀é | 😀é東 |
| H2 1.2.131, HSQLDB 2.3.2 and Derby 10.14.2 | VARCHAR(2) | UTF16_UNITS | 😀 | - |
| SQL Server 17 | NVARCHAR(2) | UTF16_UNITS | 😀 | - |
| SQL Server 17 | VARCHAR(4) in UTF-8 | UTF8_BYTES | 😀 | 東é |
| SQL Server 17 | VARCHAR(2) in Windows-1252 | CP1252_BYTES | Ea | éab |

Each case compared the filter with two insertions JDBC and verified the stored text. SQL Server used a local session table in tempdb and it was found that NVARCHAR(MAX) The 42 cases of 24.5 from Ferron were repeated CSV Input with e-mail VARCHAR(3) and e-e-e-e as excess.

The letter and followed by a combination accent occupies two points of code. Ferron does not normalize or cut the text. The length validation does not guarantee that the driver can represent the value. For Windows-1252 it is avoided to refuse by length when the conversion is uncertain VARCHAR other than 1252 and UTF-8 are out of the filter.

Oracle admits here CHAR and VARCHAR2 with AL32UTF8 according to BYTE or CHAR. The rules were tested with simulated metadata. The query and writes in Oracle are not validated. Additional physical limits of the engine continue to apply [Oracle over CHAR_USED](https://docs.oracle.com/en/database/oracle/oracle-database/26/refrn/ALL_TAB_COLUMNS.html) and [Microsoft on VARCHAR](https://learn.microsoft.com/en-us/sql/t-sql/data-types/char-and-varchar-transact-sql?view=sql-server-2017).

To repeat on Windows, configure JAVA_HOME and PDI_HOME and prepares the drivers and servers of the integration matrix. --sqlserver requires integrated access to tempdb and Microsoft driver with its DLL authentication.

```powershell
py -3.12 -B scripts/pdi/test_output.py --integration
py -3.12 -B scripts/pdi/unicode_lengths.py --sqlserver
.\scripts\pdi\postgres.ps1 -Phase245 -PdiHome $env:PDI_HOME
```

### 24.8 Length validation performance

In Windows with Pentaho and PostgreSQL 17 temporary, run from the root with Python 3.12 and the requirements of the PostgreSQL script.

```powershell
./scripts/pdi/postgres.ps1 -Phase248 -Csv docs/customers.csv
```

The first 250 000 rows per load are used. After a mode heating the cases are alternated in three rounds. It is measured from the start of the execution to the end of the transformation, excluding the prior emptying and the subsequent check of the 12 columns against the clean reference. COPY use continuous binary format.

- `off` and `clean` use the same clean data with the off and off validation respectively.
- `reject1` and `reject10` exceed the limit of 64 characters in 1% and 10% of rows, alternating name, surname and company.
- `route10` sends the same 10% rejections to a Dummy step by the flow of Pentaho errors.

[Data of the 30 loads](benchmark/output-length-24-8.csv). The last four columns show medium. The speed uses rows received divided by seconds. The memory peak is shown every 25 ms in the heap of the JVM shared (maximum 2 GiB). Includes all processing and objects pending collection. GC measures the time of collection of waste.

| Mode | Case | Roundings (m)) | Time (s)) | Rows / s | Pico (MiB)) | GC (ms) |
|---|---|---|---:|---:|---:|---:|
| BATCH | off | 3993, 4029, 3775 | 3993 | 62610 | 399.6 | 27 |
| BATCH | clean | 4535, 3919, 3773 | 3919 | 63792 | 369.4 | 32 |
| BATCH | reject1 | 4106, 3749, 3712 | 3749 | 66684 | 417.5 | 26 |
| BATCH | reject10 | 4017, 3648, 3485 | 3648 | 68531 | 362.9 | 21 |
| BATCH | route10 | 3782, 3837, 3538 | 3782 | 66103 | 456.7 | 16 |
| COPY | off | 3143, 3076, 2741 | 3076 | 81274 | 424.5 | 15 |
| COPY | clean | 3644, 2423, 3275 | 3275 | 76336 | 315.0 | 18 |
| COPY | reject1 | 3074, 2970, 2697 | 2970 | 84175 | 451.9 | 13 |
| COPY | reject10 | 2748, 2612, 2555 | 2612 | 95712 | 339.0 | 8 |
| COPY | route10 | 2393, 1780, 1791 | 1791 | 139587 | 395.1 | 14 |

Across 7,500,000 input rows, the writers stored 7,185,000 and rejected 315,000, including 150,000 routed to error handling. Counts and stored values matched in every run.

With clean input, median time changed by −1.9% for BATCH and +6.5% for COPY. At 10% rejection, routing changed median time by +134 ms and −821 ms respectively. Three variable runs cannot establish a routing advantage. Rejecting rows also reduces the number of writes.

## Review before closing each phase

1. Review module responsibilities and relevant SOLID principles.
2. Run module and contract tests. Record tested and pending environments.
3. Document new options and compatibility with existing transformations. Preserve explicit user settings.
4. Mark a phase complete only after verifying its acceptance criteria.
