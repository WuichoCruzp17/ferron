# Loading customers into PostgreSQL with Pentaho

These five transformations use **Ferron CSV Input** to read a twelve-column CSV into `public.ferron_customers_stage`. They use FTB1, prefetch, one step copy and strict validation. Input chunks contain 500 rows, or 650 for CustomersFerronOutput and CustomersContinuousCopy. Each KTR embeds the JSON configuration. The examples store no credentials and do not truncate the table.

| Transformation | When to choose it |
| --- | --- |
| [CustomersContinuousCopy.ktr](CustomersContinuousCopy.ktr) | Ferron Database Output 22.6.1 with BULK and Stream commit = 0. One transaction for the entire load. It requires individual connection. |
| [CustomersFerronOutput.ktr](CustomersFerronOutput.ktr) | It requires Ferron Database Output 22.6 and the JDBC PostgreSQL PDI. AUTO select COPY for this schema. Confirm every 10 000 rows with an individual connection. |
| [CustomersBatch.ktr](CustomersBatch.ktr) | To work with the standard Table Output step. Activate the JDBC batches, `reWriteBatchedInserts=true` and commit 10 000 rows. |
| [CustomersBufferedCopy.ktr](CustomersBufferedCopy.ktr) | To load the file into a transaction with COPY and check the count before the commit. It requires the user-defined Java Class step and the JDBC driver from PostgreSQL. |
| [CustomersCopy.ktr](CustomersCopy.ktr) | To use PostgreSQL Bulk Loader from PDI in mode INSERT with COPY FROM STDIN. |

## First execution in Spoon

1. Use the JAR and the executable of the same Ferron package, phase 14 or later.
   Reboot Spoon after installing the plugin. Tests used PDI 8.3, Java 8
   and the PostgreSQL 42.2.5 driver included in that installation.
2. In a test base, create a new table with [customers.sql](customers.sql).
   The primary key is `source_index`, for `Index` in this CSV.
   The client identification in the Ferron schema uses `Customer Id`.
3. Configure the variables in the following table in PDI before running.
   For the first load use [customers-demo.csv](customers-demo.csv).
4. Open up **a** of the transformations. Check the connection **Ferron PostgreSQL**,
   the file path and the target table. Keep the name **Ferron CSV Input**
   in the buffer version because the code consults its rejections.
5. Run and compare the counters with the verification query
   three rows must produce three records and dates between 2023-11-03 and 2025-01-01.

| Variable | Value |
| --- | --- |
| `FERRON_CUSTOMERS_CSV` | Absolute route to CSV in the implementation team |
| `FERRON_PG_HOST` | PostgreSQL server |
| `FERRON_PG_PORT` | Server port |
| `FERRON_PG_DATABASE` | Evidence base |
| `FERRON_PG_USER` | User with permissions to insert in the table |
| `FERRON_PG_PASSWORD` | Password supplied in operation, outside of KTR and the repository |

```sql
SELECT count(*) AS filas, min(subscription_date) AS desde,
       max(subscription_date) AS hasta
FROM public.ferron_customers_stage;
```

**Each execution inserts rows.** Use an empty table for each test.
If you repeat the file on the same table, the existing keys will cause an error. Examples do not update rows or merge records. Ferron's five diagnostic fields are excluded from the target columns.
`Subscription Date` becomes a date using `yyyy-MM-dd`.

## Choose the writing method

The Ferron batch controls the transfer between Rust and Java
Table Output controls the transaction in PostgreSQL. To test the optimization in a copy of your transformation, open the PostgreSQL connection, add the option
JDBC `reWriteBatchedInserts` with value `true`, active **Use batch update for inserts**, disable **Tune**, disable the return of generated keys and test a 10 000 commitment. If the connection is shared between transformations, create a dedicated connection for this test.

The buffer version uses the JDBC driver to send CSV UTF-8 to the server in blocks of approximately 131 072 characters, always at the end of a row.
The judgment COPY and the list of columns are found in the pass code
**Write custodiers**. If you change your destination, you also update that sentence.
The buffer version cancels the load before any rejections or write errors before the commit. Previous Table Output commitments can remain even if the transformation fails. After any interruption, check the destination before retrying.

To compare methods without using your usual server, see the
[Phase 16 tests](../../PERFORMANCE.md#phase-16--postgresql-writes).

## Phase 21 in Spoon

The [PostgreSQL comparison](../../PERFORMANCE.md#phase-21---postgresql-write-paths)
use 650 batches on Ferron. The exporter generates a folder with the three tested variants. It retains the absolute route of the file and the connection variables of Pentaho.

1. In a test base, run only once `00-setup.sql`. Create three
   empty tables in `public`. If any exists, the transaction fails.
2. Open up `03-buffered.ktr` to load customers in `ferron_p21_buffered`
   in a single transaction. Check the connection and route before running.
3. To compare partial commitments, open `01-rewrite_1000.ktr` or
   `02-rewrite_10000.ktr`. Each variant uses its own table.
4. Check the count in the corresponding table
   insert without emptying the tables. Repeat the load in a populated table
   can cause duplicate keys.
