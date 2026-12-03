import type { BatchEntitySchema } from './batch-entity-schema.contract.js';
import type { BatchDbExecutor, ExternalApiClient } from './batch-executor.contract.js';
import type { CsvReaderOptions } from './csv-reader-options.js';

import type { BatchExecutionPolicy, BatchRule } from './batch-rule.contract.js';

export interface BatchJobOptions {
    readonly source: {
        readonly type: 'csv';
        readonly path: string;
        readonly csvOptions?: CsvReaderOptions;
    };
    readonly schema: BatchEntitySchema;
    readonly rules: readonly BatchRule[];
    readonly defaultAction: Exclude<BatchRule['action'], 'REJECT'> | 'REJECT';
    readonly chunkSize?: number;
    readonly concurrency?: number;
    readonly errorPolicy?: BatchExecutionPolicy;
    readonly reportMode?: 'full' | 'metrics';
    readonly dispatchers?: {
        readonly database?: BatchDbExecutor;
        readonly api?: ExternalApiClient<Record<string, unknown>, unknown>;
    };
    readonly signal?: AbortSignal;
}
