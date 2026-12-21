# Ferron in different languages

This road map proposes how to integrate Ferron into other projects without requiring a language, framework or destination tool. The first phase sets the reference to evaluate subsequent proposals. Each optimization depends on the measurements of the previous phase.

## Starting point

The Rust engine reads CSV, Valid rows, apply rules and coordinate batches. Each application decides how to run the actions and returns the result to the engine.

| Current client | How to access the engine | What the application receives |
| --- | --- | --- |
| TypeScript on Node.js 24 + | NoAPI within the process | Applications for database dispatchers and API |
| Java 8 + | Local process `ferron-worker` with JSON Lines in UTF-8 | One `Ferron.Chunk` for the time being, with the action and the classified elements |
| Python 3.10 + | Local process `ferron-worker` with JSON of objects or positional | One `Chunk` with records and metadata of origin |

The [contract of the local process](protocol.md) document the current exchange. Java and Python work with concurrence 1 and still lack cooperative cancellation. TypeScript maintains its own coordination of concurrence and cancellation.

## TypeScript compatibility commitment

The direct route of Node-API. Existing applications will continue to use `@ferron-engine/batch` and `executeBatch` without migration, auxiliary processes or Java units. Exports are maintained ESM, types, options, default values, dispatchers, errors, reports and behavior of `AbortSignal`.

To verify each implementation change that may affect the engine or package npm:

1. Run `pnpm build`, `pnpm typecheck` and `pnpm test`. Compare public statements with those in the previous version.
2. Try the same CSV and configurations before and after. Compare actions, data delivered, errors and meters in the modes `full` and `metrics`. Include concurrence, cancellation and `FAIL_FAST`.
3. Run `pnpm pack`, install the package in a clean project and run the [TypeScript example](../README.md#usage) without Java or the auxiliary executable. Check the platforms of the [publication guide](release.md).

If a change alters the observable contract of TypeScript, correct it before integrating the phase.

## Phase 1. Document the common contract and measure current performance

The [contract with examples](protocol.md), the [cases](../tests/contract/expected.json) and [twelve baseline measurements](baseline.md). The results correspond to Windows x64. Validation in Linux and macOS is pending.

Describe the cycle of an execution with reproducible examples. The client indicates the origin and configuration, receives an identified batch, confirms the result or communicates an error and finally gets the report. Specify types, nil, numerical accuracy, optional fields, accepted versions and what happens if communication is interrupted after an action is executed.

Create cases shared with CSV, Configuration and expected results. Include Unicode characters, empty fields, rejections, dispatcher errors and absent files. Compare equivalent data between customers, respecting each other's capabilities.

Measuring JSON Lines with 100 thousand, 1 million and 10 million rows, varying the row width and batch size, CPU, maximum memory and waste collection breaks where appropriate. Separate the cost of the transport of writing time at destination by a sender that only counts rows.

**Closing criteria.** Another client can play the examples with the specification and there is a repeatable reference measurement.

## Phase 2. Evaluate positional rows in JSON

The local process supports [positional rows](protocol.md) The names and types are sent once per session. The objects remain the default format [Windows x64 measurements](positional.md) show a saving of bytes and variable speed results.

The order follows the schema. The absence indices distinguish omitted properties from explicit nodes. The tests compare identifiers, action, rule, source position and report between formats. TypeScript retains the direct route of Node-API.

**Closing criteria.** Rebuild the same records and reports from phase 1 and measure byte savings, CPU and memory. If the improvement is negligible, keep the current format.

## Phase 3. Compare MessagePack with JSON Lines

The three formats were compared in Windows x64 [MessagePack experiment](msgpack.md) reduces bytes transferred, with variable time results. It is preserved as an isolated prototype. The current distribution maintains both modes JSON and TypeScript continues to use Node-API.

**Closing criteria.** Publish comparable results with the same machine, data and configuration. Adopt the optional format only if the improvement justifies the units and additional maintenance.

## Phase 4. Validate integration from another environment

The [Python client](../python/README.md) implements both formats JSON using only the standard library and the Rust executable. The shared cases were verified in Python 3.12, Java 8 and 21 and TypeScript [customer comparison](clients.md) document start and processing tests on Windows x64.

The independent plugin [Ferron CSV Input](../pentaho/README.md) converts the batches into tipped rows of Pentaho Data Integration. The types, connections and transactions conversions specific to each tool belong to the adapter. Each integration will have its own package and publication cycle.

**Closing criteria.** The new customer processes the reference cases without adding the units of his environment to the engine or to the npm package.

## Phase 5. Assess native access

Assessed JNI with a direct buffer managed by Java and PyO3 with batches of bytes owned by Python [Windows x64 results](native.md) include 24 measurements, memory life cycle, interruption tests and steps to replicate the experiment. Each adapter completed 2,000 short sessions and a 100,000 batch execution.

**Decision.** Keep the adapters in `scripts/native` As independent prototypes. The relative savings were greater with small files. Java and Python keep the local process by default. TypeScript maintains Node-API. The remaining platforms should be validated before the distribution of native binaries and the actual charges of consumer projects measured.
