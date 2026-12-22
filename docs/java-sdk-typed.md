# Typed Java API for CSV jobs

SDK-03 adds an optional Java 8 API to the [existing client](../README.md#java-8). The process model is unchanged. Supply the path to a trusted worker and a local CSV file. The service remains responsible for access control, staging and delivery. This example requires no Pentaho or database.

## Run a small job

Build the [Maven project](../java/pom.xml) and the Rust worker using the [baseline commands](java-sdk-baseline.md#reproduce-from-the-repository-root). Put the SDK JAR and its Maven dependencies on your classpath. Save this example as `CustomerJob.java` and pass two arguments, the worker path and `tests/contract/input.csv`.

```java
import ferron.BatchColumn;
import ferron.BatchOptions;
import ferron.BatchResult;
import ferron.BatchSchema;
import ferron.Ferron;
import java.nio.file.Paths;

public final class CustomerJob {
    public static void main(String[] args) throws Exception {
        BatchSchema schema = BatchSchema.builder("Customer")
                .column(BatchColumn.builder("id", BatchColumn.Type.INTEGER)
                        .primaryKey(true).build())
                .column(BatchColumn.builder("name", BatchColumn.Type.STRING).build())
                .column(BatchColumn.builder("note", BatchColumn.Type.STRING)
                        .nullable(true).build())
                .build();

        BatchOptions options = BatchOptions.builder(schema)
                .defaultAction(BatchOptions.Action.API)
                .chunkSize(500)
                .reportMode(BatchOptions.ReportMode.METRICS)
                .build();

        BatchResult result = Ferron.execute(Paths.get(args[0]), Paths.get(args[1]),
                options, batch -> {
                    // Demonstration only. Replace with your application handler.
                    System.out.println("Received " + batch.items().size() + " valid rows");
                    return batch.items().size();
                });

        System.out.println(result.status() + " read=" + result.metrics().totalRead()
                + " rejected=" + result.metrics().rejectedCount()
                + " unknown=" + result.metrics().unknownCount());
    }
}
```

The [sample CSV](../tests/contract/input.csv) produces one callback with two rows and a final line of `PARTIAL_SUCCESS read=3 rejected=1 unknown=0`. The callback counts records in memory. In a service, return the actual result count for API work or the affected row count for database actions. Never acknowledge a write you have not performed.

## Configuration contract

- [BatchColumn](../java/src/main/java/ferron/BatchColumn.java) accepts INTEGER, STRING, BOOLEAN, FLOAT, DATE, JSON and VECTOR. The four flags default to false. Set primary keys explicitly. DATE remains text in the worker. Use `BatchColumn.custom(name, typeName)` for application-specific type names that the worker treats as text.
- [BatchSchema](../java/src/main/java/ferron/BatchSchema.java) preserves insertion order. Mark at least one key. The builder derives key order from the columns. Imported schemas can specify a separate composite key order. Duplicate properties and inconsistent keys are rejected.
- [BatchOptions](../java/src/main/java/ferron/BatchOptions.java) requires a schema, a default action and a chunk size from 1 through Integer.MAX_VALUE. Version 1, concurrency 1, FAIL_FAST, FULL and empty rules are defaults. Choose METRICS for large files. FULL retains per-row outcomes in memory.
- Builders are mutable. Reuse the built options across calls. Rules and CSV options remain Gson values via `rules(JsonArray)` and `csvOptions(JsonObject)`. They are copied and checked against the [v1 configuration](protocol.md#configuration). Check site-specific limits separately.
- Use the five-argument `Ferron.execute(worker, csv, options, Ferron.Format.POSITIONAL_V1, dispatcher)` to select positional input. Both formats expose the same existing `Ferron.Chunk` callback. Its Gson items remain mutable.

## Existing Gson integrations

```java
BatchOptions options = BatchOptions.fromJson(existingConfig);
BatchResult result = Ferron.execute(worker, csv, options, dispatcher);
JsonObject report = result.toJson();
```

You can also pass `options.toJson()` to the existing `Ferron.executeBatch` or read a legacy report with `BatchResult.fromJson(report)`. Exported objects are detached copies. The typed adapter rejects explicit unsupported versions before launch. Existing `executeBatch` calls keep their original normalization behavior.

## Interpreting results

[BatchResult](../java/src/main/java/ferron/BatchResult.java) exposes status, duration, all fourteen counters, item outcomes, chunk outcomes and worker errors. Use `toJson()` for additional fields such as record identifiers and source positions. Diagnostic lists in METRICS mode can be truncated. Use counters for totals.

| Situation | What to inspect |
|---|---|
| Invalid settings | Builder or import validation fails before launch. Check required fields, types, version, sizes and references. |
| Rejected row | Inspect `item.errors()` for the stage and code. A required field rejection may have stage BUSINESS_RULE and code MISSING_REQUIRED_FIELD even when `result.errors()` is empty. |
| Failed destination callback | Inspect `result.errors()` for DB_EXECUTION or API_EXECUTION and JAVA_DISPATCH_ERROR. A chunk may be UNKNOWN. Reconcile before retrying. |
| Other worker errors | SOURCE_INGESTION and JOB are also supported stages. A missing file may raise IOException before a report exists. |
| Interrupted thread | InterruptedException propagates. Preserve cancellation in the calling service. |

Do not log complete reports, exception messages or row values by default. Unexpected worker output and transport errors are separate from report stages. Protocol hardening, cancellation deadlines and resource isolation are tracked in the [roadmap](java-sdk-roadmap.md).
