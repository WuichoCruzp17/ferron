# Ferron

Ferron processes CSV files in batches. The Rust engine validates rows, evaluates rules in order, and passes batches to application-provided TypeScript dispatchers. This first release exposes an ESM API for Node.js 24 and later.

## Project structure

| Path | Responsibility |
| --- | --- |
| `crates/csv` | CSV reading, decoding, and structural validation |
| `crates/engine` | Schemas, rules, scheduling, cancellation, and reporting |
| `src` | Node-API bindings and native allocation tracking |
| `typescript` | Public API and TypeScript dispatcher coordination |
| `tests` | Integration tests for the native binding and TypeScript API |

You can build and test the reader and engine crates with Rust. Building the Node.js package also requires pnpm 10.0.0 and the native build tools for your platform.

```sh
pnpm install --frozen-lockfile
cargo test --locked -p ferron-engine -p ferron-csv
pnpm build
pnpm typecheck
pnpm test
pnpm pack
```

## Usage

The example expects a `customers.csv` file with an `id` header and at least one row containing an integer. The supplied dispatcher receives each batch of records and returns its affected row count.

```ts
import { executeBatch, type BatchEntitySchema } from '@ferron-engine/batch';

const schema: BatchEntitySchema = {
    entityName: 'Customer',
    columns: [{
        propertyName: 'id',
        dataType: 'integer',
        nullable: false,
        isPrimaryKey: true,
        isGenerated: false,
        updatable: false,
    }],
    primaryKeys: ['id'],
};

const report = await executeBatch({
    source: { type: 'csv', path: 'customers.csv' },
    schema,
    rules: [],
    defaultAction: 'INSERT',
    chunkSize: 100,
    concurrency: 1,
    reportMode: 'metrics',
    dispatchers: {
        database: {
            async executeBatchMutation({ records }) {
                console.log(records.map(({ values }) => values));
                return { affectedRows: records.length };
            },
        },
    },
});

console.log(report.metrics);
```

The example dispatcher logs records to the console. Applications can supply a repository, a transaction, or an HTTP client. Rules support equality, membership, field presence, empty values, prefixes, suffixes, and substrings. The first matching rule determines the action. Patterns are case-sensitive.

The `full` mode retains individual outcomes. The `metrics` mode keeps all counters and up to 100 diagnostic entries per collection. `FAIL_FAST` stops scheduling new work when a dispatcher fails. `AbortSignal` cooperatively stops scheduling and lets in-flight operations finish.

## Distribution and migration

Install a locally built tarball with `npm install /path/to/ferron-engine-batch-0.1.0.tgz`. Build and pack on the target platform to include its native binary. The npm package is `@ferron-engine/batch`. The [release guide](docs/release.md) explains how to prepare a cross-platform tarball and publish it.

Ferron grew out of the Batch module and CSV reader in TyORM. TyORM applications can keep using entity metadata, transactions, and `Repository.saveMany` through a supplied dispatcher. The TyORM repository contains the PostgreSQL import example that uses Ferron.
