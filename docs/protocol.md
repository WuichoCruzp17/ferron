# Ferron worker protocol

Configuration version 1 supports both named objects and positional rows. The version identifies the configuration, and transport negotiation is not available. Test each client with the worker it distributes.

The worker reads a CSV and a configuration, groups rows by action and reports outcomes based on client acknowledgements. The application owns connections and transactions. TypeScript uses Node-API with its own types and concurrency settings. The following instructions apply to the local worker.

## Worker lifecycle

1. Start `ferron-worker <csv-path>` with the path as one argument. Relative paths use the working directory. Start a new process for each run.
2. Write one compact JSON object per line to stdin in UTF-8 without a BOM. Send the configuration first. Read stdout as JSON Lines and reserve stderr for diagnostics. Escape newlines inside strings.
3. Inspect the top-level key of each response. For `work`, process the batch and acknowledge its `chunkId`. The worker waits for that acknowledgement before sending more work.
4. On `report`, retain the report and check for exit code 0. On `error`, retain the message and expect a nonzero exit code. Treat missing terminal messages, malformed JSON or unexpected exits as incomplete runs. Close the streams and release the process in all cases.

## Optional format of positional rows

Running without options retains the objects of the first version. To receive positional rows, start `ferron-worker <csv-path> --positional-v1`. The selection is made when creating the process. The configuration remains version 1. The Java client allows you to choose `Ferron.Format.POSITIONAL_V1` in the overload of `executeBatch`. The original signature uses `Ferron.Format.OBJECTS`.

After opening the origin, the process emits one header per session, even if there are no batches. Each entry is a couple of property name and type in the order of `schema.columns`. Validate the header against the configuration before sending. If the process returns an initial error or an earlier executable omits the header, end the session without running the action. The header does not require response.

Example with [config.json](../tests/contract/config.json), [input.csv](../tests/contract/input.csv), LF and `chunkSize` 1-adjusted:

```json
{"positionalV1":[["id","integer"],["name","string"],["note","string"]]}
{"work":{"chunkId":"chunk-1","sequence":1,"action":"INSERT","rows":[[1,2,{"recordNumber":"1","lineStart":"2","lineEnd":"2","byteOffset":"13"},{"id":1},null,[1,"José",""],[]]]}}
```

Each entry of `work.rows` contains seven positions. The action is common to the batch.

| Contents | Content |
| ---: | --- |
| 0 | `recordIndex` |
| 1 | `sourceLine` |
| 2 | `sourcePosition` with its four decimal strings |
| 3 | `recordIdentifier` or `null` |
| 4 | `ruleId` or `null` |
| 5 | The following values are used: `payload`, one per column of the header |
| 6 | Indexes of absent columns, starting at zero, in increasing order and without duplicates |

An absent property occupies a space `null` in the values and their index is shown in the last list. An explicit null of a column JSON conserved `null` and his index is off the list `id`, `note` and `extra`, values `[1,null,null]` and absences `[1]` rebuild `{"id":1,"extra":null}`. An empty chain conserves `""`.

The confirmation, error and reporting messages are identical in both formats. To repeat the comparison, see the [Phase 2 measurements](positional.md).

## Configuration

Start from [config.json](../tests/contract/config.json). Read it as JSON and serialize it in a single line. Send the keys in camelCase and avoid unknown fields. The route is passed apart. The default values that apply each SDK may differ from those that accept the executable.

| Field | Value in the local process |
| --- | --- |
| `version` | 1. Another version makes error before the first batch. |
| `schema` | Object with `entityName`, `columns` and `primaryKeys`. Optional `tableName` and `schema`. |
| `rules` | List ordered. Each rule has `id` unique, `condition` and `action`. The first match wins. Use `[]` if there are no rules. |
| `defaultAction` | `INSERT`, `UPDATE`, `UPSERT`, `API` or `REJECT`. Rejections are recorded without being dispatched. |
| `chunkSize`, `concurrency` | Positive integers. Use concurrency 1 for the local worker. A batch may contain fewer rows than the limit. |
| `errorPolicy` | `FAIL_FAST` stops scheduling work when a batch fails. `CONTINUE_ON_ERROR` allows to continue. |
| `reportMode` | Optional. `full` by default or `metrics` to keep counters and up to 100 diagnostics per collection. |
| `csvOptions` | Optional. [Reader options](../typescript/contracts/csv-reader-options.ts), with independent reading error policy. |

Each column requires `propertyName` unique, `dataType` and the Boolean `nullable`, `isPrimaryKey`, `isGenerated` and `updatable`. Admitted `columnName` optional. The non-empty list of primary keys must match the marked properties.

Example of rule with sensitive to capital case comparison:

```json
{"id":"skip","condition":{"field":"name","operator":"equals","value":"Omitir"},"action":"REJECT"}
```

Use `value` for `equals`, `notEquals`, `startsWith`, `endsWith` and `contains`. Use `values` with a list of strings for `in` and `notIn`. Only the field and operator are required for `exists`, `notExists`, `isEmpty` and `isNotEmpty`.

## Values and positions

| Column type | Payload representation |
| --- | --- |
| `integer` | Decimal integer between −9007199254740991 and 9007199254740991. The engine rejects values outside the range. |
| `float` | Double-precision finite number. To keep exact decimal digits use text. |
| `boolean` | Boolean JSON. The reader accepts exactly `true` or `false`. |
| `string`, `date` | Text without automatic conversion of time zone. |
| `json` | JSON value, including `null`. The safe integer check does not apply recursively. |
| `vector` | JSON array of finite numbers. |

An absent and optional property is out of the `payload`. An empty cell in a nullable text column conserves `""`. An empty integer fails conversion even if it is nullable. A mandatory column not generated empty or absent produces `MISSING_REQUIRED_FIELD`.

## Work items and acknowledgements

Example of response for the first row of [input.csv](../tests/contract/input.csv) with `chunkSize` 1 and LF line ends:

```json
{"work":{"chunkId":"chunk-1","sequence":1,"action":"INSERT","items":[{"recordIndex":1,"sourceLine":2,"sourcePosition":{"recordNumber":"1","lineStart":"2","lineEnd":"2","byteOffset":"13"},"recordIdentifier":{"id":1},"action":"INSERT","payload":{"id":1,"name":"José","note":""},"ruleId":null}]}}
```

Treat `chunkId` as an opaque identifier of the session. `sequence`, `recordIndex` and `sourceLine` are numbers that start in 1. Detailed positions are decimal strings to preserve accuracy. Byte offsets start at zero and depend on line endings. `recordIdentifier` and `ruleId` may be null. The order of the properties of the objects is meaningless.

Send exactly one of these confirmations according to the result. Use the received identifier and non-negative integer counts. The lines show independent alternatives for a mutation, a call API and a failure after the operation has started.

```json
{"chunkId":"chunk-1","started":true,"succeeded":true,"affectedRows":1}
{"chunkId":"chunk-1","started":true,"succeeded":true,"resultCount":1}
{"chunkId":"chunk-1","started":true,"succeeded":false,"error":{"code":"DB_DOWN","message":"Destino no disponible"}}
```

If it is known that the operation never started, send `started:false` and `succeeded:false`. The engine counts the rows as `UNDISPATCHED`. Avoid sending external service response bodies.

## Report, errors and recovery

The final execution message contains `report` with `status`, `durationMs`, `metrics`, `items`, `errors` and `chunks`. The engine states are `COMPLETED`, `PARTIAL_SUCCESS`, `FAILED` and `CANCELLED`. The current process lacks a cooperative cancellation message. A output 0 indicates that the report was delivered. Always consult your status and counters to know what was processed.

An invalid configuration, a file that cannot be opened or a confirmation with the wrong identifier can end with `{"error":"..."}` and code 1. The error text depends on the system. A failure informed by the dispatcher after starting the batch can produce a partial report with rows `UNKNOWN` and a batch error.

If a connection drops after a write, the destination may have committed even though Ferron received no acknowledgement. The worker keeps no durable session state. Reconcile with the destination or use your own idempotency keys before retrying. A `chunkId` may recur in a later run.

## Independent verification

With the original configuration and the CSV a batch of two elements is received. Confirm it with `affectedRows` 2. The third row is rejected and the partial report must be in line with the case `validation` of [expected.json](../tests/contract/expected.json). Repeat with error confirmation for case `dispatcher`. The case `missing` use a missing file path and must fail before delivering data. Compare the fields indicated in both reporting modes. Local times and texts may vary.

The [process tests](../crates/engine/tests/worker_protocol.rs) also cover the action API, incompatible versions and no or incorrect confirmations [instructions and measurements](baseline.md).
