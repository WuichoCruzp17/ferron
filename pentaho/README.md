# Ferron CSV Input for Pentaho Data Integration

**Both plugins are experimental.** See [downloads, native comparisons, recommended settings and tested databases](../docs/pentaho-plugins.md).

This input step for Spoon and Pan was tested with PDI Community Edition 8.3.0.0-371,
Windows x64 and Java 8. The Rust worker reads a local CSV, converts values, validates the schema and applies rules. Pentaho receives the valid rows.

## How Ferron CSV Input works

Ferron is in charge of reading and validating the file. Pentaho receives ready rows to transform and decides to which destination to send them. The diagram shows three possible destinations. In the example included, the only destination is the test step **Valid rows**.

```mermaid
flowchart TD
    CSV[("Local CSV file")] --> R
    subgraph Rust["Rust engine · ferron-worker"]
        R["Read and convert values"] --> V{"Valid schema and rules?"}
        V -->|Yes| L["Group by action and batch size"]
        V -->|No| E["Count rejection and log reason"]
    end
    subgraph PDI["Pentaho Data Integration"]
        F["Ferron CSV Input"] -->|"One typed row per record"| T["Transform or route"]
        T --> DB["Table Output"]
        T --> REST["REST Client"]
        T --> OUT["Other steps"]
        LOG["Counters and execution log"]
    end
    L -->|"JSON or FTB1 batches"| F
    F -.->|"Batch acknowledgement"| L
    E -->|"Final report"| LOG
```

1. **Read.** The step launches `ferron-worker` with the local CSV path and configuration saved in Spoon.
2. **Validate.** Rust converts values, checks required fields and evaluates rules in order. The first match determines the action. If no rule matches, the worker uses `defaultAction`.
3. **Deliver.** Ferron groups valid records by action and `chunkSize`. Each record becomes a PDI row. Rows in one batch share `_ferron_chunk_id`.
4. **Acknowledge.** The step acknowledges delivery after passing every row to PDI. Check the output step separately to confirm persistence.
5. **Review.** The final log reports records read (`totalRead`), records rejected (`rejectedCount`) and batches acknowledged (`chunksSucceeded`).

**Example of a row.** In [customers.csv](example/customers.csv), line 2 contains
`1,José,90.25,true`. With the [demo configuration](example/customers.json), the step delivers these values to the next component.

| id | name | balance | active | _ferron_chunk_id | _ferron_sequence | _ferron_action | _ferron_source_line | _ferron_rule_id |
| ---: | --- | ---: | --- | --- | ---: | --- | ---: | --- |
| 1 | José | 90.25 | true | chunk-1 | 1 | API | 2 | null |

Here `API` is the default action and `null` indicates that no rule coincided.
To make a HTTP request, set a step **REST Client** after Ferron.


## First test in Spoon

1. Restart Spoon if it was running during installation.
2. Open [FerronDemo.ktr](example/FerronDemo.ktr). Keep [customers.csv](example/customers.csv) beside the KTR.
3. Open **Ferron CSV Input** to review the path and schema. `${Internal.Transformation.Filename.Directory}` resolves to the transformation directory.
4. Run the transformation or preview **Valid rows**. This Dummy step does not persist data.
5. Look for `Ferron PARTIAL_SUCCESS`. Of seven records, five are delivered and two rejected. Line 7 has an empty name and line 8 matches the `inactive` rule.

| Batch | ID of delivered customers | Rows |
| --- | --- | ---: |
| chunk-1 | 1, 2 | 2 |
| chunk-2 | 3, 4 | 2 |
| chunk-3 | 5 | 1 |

## Configure your own file

Find **Ferron CSV Input** under **Input** in Spoon. Place a single copy of the step at the start of the transformation. Select a local file.
You can use Pentaho variables on the path. Each computer that runs the transformation must have the plugin installed and access to the file.

### Load columns from the CSV

1. Press **Review** and selects the CSV. Choose **Separator** and
   **With headers**. You can choose a coma, point and coma, a tabulator or a bar
   Vertical. For another separator ASCII use `csvOptions.delimiter` in **Advanced JSON**.
2. Press **Load columns**. The same Rust reader who uses the transformation
   read a sample of up to 200 records, also limited by the bytes of
   a block. The sample is read in the background without running the output steps.
3. Check **Column**. Click on the cell `Tipo` or `Formato`
   and choose a value from the list. Use the lower controls to edit
   `Admite nulos` and `Clave primaria`. For the brand customer file `Customer Id` as a key and check that
   `Subscription Date` have type `date` and format `yyyy-MM-dd`.
4. **Preview** up to 20 original records, with a maximum of
   200 characters visible per cell KTR save the schema, without the records
   of the sample **OK** and keeps the transformation.

In a new step, choose at least one primary key. You can mark several for a composite key. The names come from the header and are read only on the table CSV no headers are reused by position or are proposed `column_1`, `column_2` and so on.

**Long. max.** shows the highest observed length in the sample. It does not limit the size of the values or define the length of a database column.
Check the types before running the entire file. Phones and integers with initial zeros are kept as text. The dates with bars can be ambiguous. Select the appropriate format manually.
To deliver a Date field in Pentaho, the guy `date` needs a format.

When recharge, the step retains the properties of the columns of the same name and the rules. Request confirmation to remove absent columns and cancel the update if a field required by a rule is missing.
**Cancel** close the dialog without saving changes. Install the changes together JAR and the executable of this version to enable sample reading.

### Advanced JSON

Edit the JSON or press **Import JSON** and choose a file as
[customers.json](example/customers.json). The configuration is saved in the KTR or repository. Modify the file later JSON external does not change the transformation.

- Use `schema.columns` to declare the columns and `primaryKeys` to identify the records.
  The exit names follow the order of `propertyName`. At least one primary key is required.
- `chunkSize` supports a positive integer and takes 800 by default. A batch may be smaller
  by the reading limits, the actions or the rejections. Ferron groups the rows per action.
  Use `_ferron_source_line` to check the original position.
- `csvOptions` control reading. For files defined by point and coma use
  `"csvOptions": {"delimiter": ";"}`. The rules are evaluated in order.
- `REJECT` excludes the row. `API` is the default action. The actions `API`, `INSERT`,
  `UPDATE` and `UPSERT` are labels for the flow. The plugin does not open connections or run
  mutations. Use **Switch / case** on `_ferron_action` to choose the destination.
- The pass processes one batch at a time and strength `concurrency` 1, `reportMode` metrics and
  `errorPolicy` FAIL_FAST. The [Ferron's contract](../docs/protocol.md) describes the fields.

## Batch delivery

Each call to `putRow` delivers a tipated row to the normal flow of PDI. The customer confirms the batch to the engine when all its rows have passed through `putRow`. The batch identifier is repeated in the rows of the same group. This allows to reconstruct it with later steps, but does not guarantee that Pentaho will keep the group together when distributing rows between copies. The transaction size and database confirmations correspond to the output step.

| Type in Ferron | Type in Pentaho |
| --- | --- |
| integer | Integer (Long) |
| float, Number | Number (Double) |
| BigNumber | BigNumber (BigDecimal)) |
| boolean | Boolean |
| string | String |
| date without `format` | String, as in previous transformations |
| date with `format` | Date of Pentaho (`java.util.Date`) |
| json, vector | String with JSON serialized |

The absent fields and the nil JSON are delivered as zero values of PDI.
The step adds five columns reserved at the end of the schema.

| Field | Use |
| --- | --- |
| `_ferron_chunk_id` | Identifier within the execution. It can be repeated in another execution. |
| `_ferron_sequence` | Batch number, from 1. |
| `_ferron_action` | Action classified by Ferron. |
| `_ferron_source_line` | First line of the registration in the CSV, including the header in the numbering. |
| `_ferron_rule_id` | Rule applied or null if default action was used. |

## Integer and String

In **Column**, choose `integer` or `string` and open the cell **Format**.
No mask is preserved the previous behavior. The engine rules are applied before these conversions, on the input text.

| Type | Mask | Entry | Exit |
| --- | --- | --- | --- |
| integer | `#,##0` | `1,234` | 1234 |
| integer | `0` | `42` | 42 |
| integer | `0000000000000` | `0000000000042` | 42 |
| integer | `#` | `-42` | -42 |
| integer | `###,###,###` | `1,234,567` | 1234567 |
| integer | `#######` | `1234567` | 1234567 |
| integer | `#####%` | `200%` | 2 |
| string | `0000000000000` | `42` | `0000000000042` |
| string | `#############` | `0012` | `0012` |
| string | `UPPER` | `Niño` | `NIÑO` |
| string | `LOWER` | `Niño` | `niño` |

Integer delivers a 64 bit Long. Decimals, overflows and percentages with fractory result are rejected, as `25%`. For the latter use
Number or BigNumber CSV is separated by commas, writes `"1,234"` with quotes.

In String the zeros fill up to 13 characters on the left
`#` represent optional positions and keep the original text. None of these two masks cut long values or fill empty chains.
UPPER and LOWER use Locale.ROOT. The preview shows the original sample.

## Number and BigNumber

In **Column**, select `Number` (Double) or `BigNumber` (BigDecimal) and choose a mask in **Format**. The above type `float` still available as Number.
Use BigNumber for amounts that must maintain the decimal accuracy of the CSV.

| Format | Entry | Numeric value |
| --- | --- | --- |
| `#,##0.###` | `1,234.567` | 1234.567 |
| `0.00` | `12.30` | 12.30 |
| `0000000000000` | `0000000000042` | 42 |
| `#.#` | `1.2` | 1.2 |
| `#` | `42` | 42 |
| `###,###,###.#` | `123,456.7` | 123456.7 |
| `#######.###` | `123.456` | 123.456 |
| `#####.###%` | `12.5%` | 0.125 |
| `$#,##0.00;($#,##0.00)` | `($1,234.50)` | -1234.50 |

If the CSV use coma as a separator, and put the amounts with comas in double quotes, for example `"($1,234.50)"`. The coin mask is selected without quotes.
In JSON use `"dataType": "BigNumber", "format": "$#,##0.00;($#,##0.00)"` In the column. Without mask, BigNumber accepts simple decimals with point.

The masks use DecimalFormat with decimal point, a coma of thousands and dollars.
The digits of the mask control the presentation. When reading, Ferron retains the additional decimals and supports less digits. To keep initial zeros in identifiers uses `string`. The incomplete values, with a text left over or thousands poorly grouped, generate `INVALID_NUMBER`. Empty cells admit nil according to `nullable`. The engine rules see the text of the CSV before the conversion of BigNumber and the numbers with mask.

## Dates for Table Output

To save a column as a date, add `format` to its definition in **Ferron CSV Input**.
The format should be in line with the text of the CSV. For example, for `2022-03-22`:

```json
{
  "propertyName": "Subscription Date",
  "dataType": "date",
  "format": "yyyy-MM-dd",
  "nullable": false,
  "isPrimaryKey": false,
  "isGenerated": false,
  "updatable": true
}
```

In an existing transformation, it only edits that column in the JSON of the step.
For the test client file you can also import [customers-date.json](../docs/customers-date.json).
Import replaces the complete configuration. If you customized other columns or rules, keep your JSON and adds only the property `format`.

1. In **Select Values → Meta-data**, removes the text-to-date conversion for that column.
   If the same row changed the name, it keeps the renamed in **Select & Alter**.
2. Check in the preview that the field comes as `Date`. In **Table Output** verifies
   the mapping to a column of date or date and time as appropriate.
3. To preserve the previous behavior, omit `format` and leaves the conversion to Select Values.

| Format admitted | Entry value |
| --- | --- |
| `yyyy/MM/dd HH:mm:ss.SSS` | `2022/03/22 14:05:09.123` |
| `yyyy/MM/dd HH:mm:ss.SSS XXX` | `2022/03/22 14:05:09.123 -06:00` |
| `yyyy/MM/dd HH:mm:ss` | `2022/03/22 14:05:09` |
| `yyyy/MM/dd HH:mm:ss XXX` | `2022/03/22 14:05:09 -06:00` |
| `yyyyMMddHHmmss` | `20220322140509` |
| `yyyy/MM/dd` | `2022/03/22` |
| `yyyy-MM-dd` | `2022-03-22` |
| `yyyy-MM-dd HH:mm:ss` | `2022-03-22 14:05:09` |
| `yyyy-MM-dd HH:mm:ss XXX` | `2022-03-22 14:05:09 -06:00` |
| `yyyyMMdd` | `20220322` |
| `MM/dd/yyyy` | `03/22/2022` |
| `MM/dd/yyyy HH:mm:ss` | `03/22/2022 14:05:09` |
| `MM-dd-yyyy` | `03-22-2022` |
| `MM-dd-yyyy HH:mm:ss` | `03-22-2022 14:05:09` |
| `MM/dd/yy` | `03/22/22` |
| `MM-dd-yy` | `03-22-22` |
| `dd/MM/yyyy` | `22/03/2022` |
| `dd-MM-yyyy` | `22-03-2022` |
| `yyyy-MM-dd'T'HH:mm:ss.SSSXXX` | `2022-03-22T14:05:09.123-06:00` |
| `yyyy-MM-dd'T'HH:mm:ss.SSS'Z'` | `2022-03-22T14:05:09.123Z` |
| `yyyy-MM-dd'T'HH:mm:ss` | `2022-03-22T14:05:09` |

Select the type `date` and the format in the table. For compact or ambiguous dates, choose the mask manually. `MM` indicates month, `mm` minutes and `SSS` milliseconds.
The years with `yy` are interpreted between 2000 and 2099 JVM and, if the time is short, the beginning of the day. `XXX` supports `Z` or a displacement as
`-06:00`. The format completed in `'Z'` demands that letter and Ferron interprets it as UTC.
Pentaho receives the instant as `Date` and you can show it in your local area.
An unknown or otherwise applied format prevents saving the configuration in the dialog.

The plugin converts the values after Rust classifies the rows. Ferron's rules continue to compare the original text. An empty cell with `nullable: true` produces a nil.
An impossible date, invalid time or wrong separator cause the row to be rejected before it is delivered `INVALID_DATE`, line, column and format for the first
100 rejections of date. The rejector of the step adds up to Rust's and the dates.
If you activate the strict mode, any of these rejections will fail the transformation at the end.

## Writing in PostgreSQL

The [examples of load](example/postgres/README.md) use a test table, without truncating, and the same client schema. To use standard steps, open [CustomersBatch.ktr](example/postgres/CustomersBatch.ktr).
If you need a file transaction, check
[CustomersBufferedCopy.ktr](example/postgres/CustomersBufferedCopy.ktr).
The [comparative writing](PERFORMANCE.md#phase-16--postgresql-writes)
includes Table Output, PostgreSQL Bulk Loader and COPY with buffer.

## Rejections, errors and cancellation

The execution record includes totals and a sample of diagnoses with line and motif.
The metrics mode keeps up to 100 entries per collection. Rejected records are not sent to normal flow. This first version does not include a separate output with the rejected rows.

With the option **Marking the transformation as failed if rows are rejected** The validation rejections are disabled and allow the valid rows to be terminated. If the active, the step fails when the final report is received. A fatal error of reading or delivery fails the transformation in both ways. Stop the transformation interrupts the local process. None of these cases reverse already delivered rows. Before repeating an execution checks the destination.

## If Spoon shows “Unable to find class loader for plugin”

In PDI 8.3, that the step appears in **Input** does not guarantee that Spoon can open the dialog. The corrected version uses the charger that Pentaho records for the plugin folder `-TestDialog` request the class by
`PluginRegistry.getClass`, like Spoon does.

If you update an earlier installation, save your transformations, close Spoon and check that there is only one copy of the plugin in `plugins/ferron-input`.
Support the JAR previous out of `plugins` and uses the JAR of the ZIP corrected.
When you re-open Spoon, double-click **Ferron CSV Input**. The route of the CSV and the configuration editor. Existing transformations retain the same passing identifier, `FerronInput`.

## Build and install on Windows x64

From the root of the repository, with Rust, Maven, JDK 8 and an installation of PDI 8.3:

```powershell
mvn -f java/pom.xml package
.\pentaho\build.ps1 -PdiHome 'C:\data-integration' -JdkHome 'C:\Program Files\Java\jdk1.8.0_202' -Test -TestDialog
```

The script is looking for Gson 2.13.2 in the local Maven repository. You can pass another location from it JAR with `-Gson`. The option `-Test` it performs isolated transformations, including negative tests that produce expected errors in the registry. `-TestDialog` also tests the dialogue SWT in a graphic session. The script only generates the package.

It's not `target/pentaho/ferron-input.zip` within `plugins` of PDI by keeping the folder
`ferron-input`. The directory must contain `ferron-input.jar`, `ferron-worker.exe`,
`lib/gson.jar` and `LICENSE`. Reboot Spoon. Do not copy dependencies to the global folder
`lib`. Node.js, Python not required, JNI nor a Rust installation in the execution team.

## Performance

See [measurements and steps to activate the time profile](PERFORMANCE.md) of the plugin and the Rust engine.

### Transfer mode

In **Ferron CSV Input → Performance → Transfer mode** choose one of the two options **OK** and keeps the transformation.

| Mode | Use |
| --- | --- |
| Compatible (JSON) | Predetermined for new steps and previous transformations JSON in the order of the schema. |
| High performance (FTB1) | Receive binary batches and create Java rows directly. Keep dates, rules, rejections and five metadata fields. |

The mode is kept by step in the KTR or repository. If the label is missing
`binary`, the pass uses JSON. To return to JSON select **Compatible (JSON)**.
You don't need to edit the schema or recreate the links JSON configuration and batch confirmations are used in both modes.

To try customers, select **High performance (FTB1)**, uses 500 rows per batch and activates **Early reading**. The record shows
`Ferron transport=FTB1 prefetch=true`. To check the data before writing in the database, connect the step to **Dummy** in a copy of the transformation [comparison of phase 14](PERFORMANCE.md#phase-14--packaged-plugin-and-native-csv-input)
includes times and memory with both modes and CSV File Input.

FTB1 supports messages up to 64 MiB. If it appears `Frame exceeds 64 MiB`, reduce the batch. If a single row exceeds the limit, use JSON. A transport error stops the pass without retrying in another way. Before repeating a load, check the rows that the destination has already confirmed.

### Step-by-step performance

Install together the JAR and the executable of the same ZIP. Reboot Spoon after updating the plugin. To set an existing transformation, open
**Ferron CSV Input**, adjust **Performance**, pulsa **OK** and keeps the transformation. No need to modify `Spoon.bat` or `spoon.sh`.

| Control | Use |
| --- | --- |
| Batch size (rows)) | Positive interface. The default value is 800. |
| Enable prefetch (Prefitch)) | Use an additional thread to read the next block while processing the current one. Keep the usual delivery order per share and confirm one batch at a time. |
| Activate performance statistics | Write a line `Ferron profile` in the basic record with rows, reading mode and times in milliseconds. It is followed by the diagnosis and disactival to measure speed without instrumentation. |

The boxes are saved for each step in the KTR or repository. When pressing
**OK** both selections are kept, even if they are unmarked.
**Cancel** A previous transformation that does not yet have these options retains the global values of `FERRON_PREFETCH` and `FERRON_PROFILE`. Without global configuration, both options start off. The values saved in the step have priority.

The size of the batch is saved in `chunkSize` of the JSON. When editing or importing
JSON, The field shows that value. When you leave the field or accept a new size, the dialogue updates the JSON and rising `csvOptions.chunkSize` if the reading limit is lower. If you edit the JSON directly, the least of both limits is respected. The Ferron batch uses 800 rows by default and the reader CSV it retains its default limit of 1,000. The explicit values are respected.
Byte limits, actions and rejections can reduce the actual batch.

Changing size affects `_ferron_chunk_id` and `_ferron_sequence`. The size of the table output commit is set separately [batch size](PERFORMANCE.md#phase-6--batch-size-and-rust-ownership)
and [prefetch](PERFORMANCE.md#phase-7--bounded-csv-prefetch) used
Dummy as destination.

### Memory and garbage collection

The [Phase 15](PERFORMANCE.md#phase-15--memory-and-garbage-collection)
reduces repeated conversions of dates in both modes. FTB1 release the references to the rows delivered and adjust the buffer after large batches. These improvements apply when updating the plugin.

For the customer file, start with 500 rows and prefetch.
The test script accepts `-Memory` to measure allocations and collections,
`-HeapMiB` to limit the memory of the mound of the JVM of the test and
`-Binary` to measure FTB1 The limits of 256 and 512 MiB were tested with Dummy output. It preserves the Spoon configuration and dimensiones each load according to its steps and data.

### Detailed diagnosis of Rust and Java

Install the JAR and the executable of the same ZIP. In **Ferron CSV Input →
Performance**, brand **Activate performance statistics** and executes the transformation with the basic registration level **Logging** Look for the two lines at the end of the pass.

- `Ferron profile` discovers Java time. `pipeReadMs` includes the
  waiting for messages. `decodeMs` measure the rest of the reception,
  including decoding of JSON or FTB1. With FTB1 also includes
  the construction of Java rows.
- `Ferron Rust profile` shows the reader's times CSV and engine.
  `nextWorkMs` including the collection and preparation of the batch.
  `releaseMs` measure how long it takes Rust to release the confirmed batch.

Early reading can be performed as well as processing of the previous batch. Java can also be waiting while Rust works. Avoid adding the times of both processes
[a guide to accountants and results](PERFORMANCE.md#phase-8--detailed-rust-and-java-timings).
Dismark the box to disable both diagnostic reports.

### Memory optimization in phase 9

The engine prepares the values in the order of the schema and avoids copying the column names in each row of the positional format JAR and the executable of the same ZIP. Configuration of each step is preserved.
The [comparison of phase 9](PERFORMANCE.md#phase-9--reducing-per-row-allocations)
includes the times and memory of Rust and Java with Dummy output.

### Performance phase 10

In the [MessagePack test with prefetch](PERFORMANCE.md#phase-10--messagepack-with-prefetch), the prototype that reads only the fields necessary for Pentaho has reached
202 102 rows / s medium with 500 batches and Dummy output. The distributed plugin does not use MessagePack. The prefetch box retains its function and the existing transformations do not require changes.

### Performance phase 11

The [Typically-typed binary prototype](PERFORMANCE.md#phase-11--typed-binary-transport)
reached a median of 212 157 rows / s with batches of 500 and output Dummy.
Rust sends the values in the order of the schema and omits the metadata that the step discard `-Typed` belongs to the test script.
From the 14 phase you can select FTB1 in the passage of Spoon.

### Parallel validation phase 12

The [comparison with one, two and four threads](PERFORMANCE.md#phase-12--parallel-validation)
maintained prefetch and experimental binary transport.
With batches of 500 customers and Dummy output, a thread obtained the best medium
(235 349 rows / s). The engine retains a default validation thread.
The option `-ValidationThreads` It belongs to the test script. No changes are required in Spoon, in the JSON or in the files KTR.

### Direct delivery of rows, phase 13

The [direct row prototype](PERFORMANCE.md#phase-13--direct-java-rows)
converts the simple values of binary transport to `Object[]` without creating Gson objects for each cell. In four rounds with Dummy output, the median was 249 703 rows / s compared to 244 379 with Gson `-DirectRows` only applies to the test bank. In Spoon uses the pass selector.
