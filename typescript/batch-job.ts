import type { BatchActionType } from './contracts/batch-classification.contract.js';
import type {
    BatchDbAction,
    BatchDbExecutor,
    BatchDbMutationRecord,
    BatchDbMutationRequest,
} from './contracts/batch-executor.contract.js';
import type {
    BatchExecutionError,
    BatchExecutionMetrics,
    BatchExecutionReport,
    BatchItemOutcome,
} from './contracts/batch-report.contract.js';

import type { BatchJobOptions } from './contracts/batch-job-options.contract.js';
import type { BatchExecutionPolicy } from './contracts/batch-rule.contract.js';

import {
    BatchConfigurationError,
    BatchProtocolError,
    BatchSourceError,
} from './errors/batch-errors.js';
import { decodeNextWork, decodeReport } from './native/native-batch-report.js';
import type { NativeBatchWork } from './native/native-batch-report.js';
import {
    openNativeBatchSession,
    type NativeBatchWorkSession,
} from './native/native-batch-session.js';

const DEFAULT_CHUNK_SIZE = 500;
const DEFAULT_CONCURRENCY = 4;

interface ResolvedBatchOptions {
    readonly chunkSize: number;
    readonly concurrency: number;
    readonly errorPolicy: BatchExecutionPolicy;
}

interface BatchDispatcherResult {
    readonly affectedRows?: number;
    readonly resultCount?: number;
    readonly result?: unknown;
}

export async function executeBatch(options: BatchJobOptions): Promise<BatchExecutionReport> {
    const resolved = validateOptions(options);
    if (options.signal?.aborted) {
        return cancelledBeforeOpen(options.signal.reason);
    }

    const configuration = {
        version: 1,
        schema: options.schema,
        rules: options.rules,
        defaultAction: options.defaultAction,
        chunkSize: resolved.chunkSize,
        concurrency: resolved.concurrency,
        errorPolicy: resolved.errorPolicy,
        reportMode: options.reportMode,
        ...(options.source.csvOptions === undefined
            ? {}
            : { csvOptions: options.source.csvOptions }),
    };

    let configJson: string;
    try {
        configJson = JSON.stringify(configuration);
    } catch (error) {
        throw new BatchConfigurationError(
            'Batch configuration cannot be serialized to the native engine.',
            { cause: error },
        );
    }

    let session: NativeBatchWorkSession;
    try {
        session = await openNativeBatchSession(options.source.path, configJson);
    } catch (error) {
        throw decodeOpenError(error);
    }

    let cancellationReason: unknown;
    let cancellationPromise: Promise<void> | undefined;
    const onAbort = (): void => {
        cancellationReason = options.signal?.reason;
        if (cancellationPromise === undefined) {
            cancellationPromise = session.cancel().catch(async (error: unknown) => {
                await session.failJob('CANCELLATION_FAILED', errorMessage(error));
            });
        }
    };

    options.signal?.addEventListener('abort', onAbort, { once: true });
    if (options.signal?.aborted) {
        onAbort();
    }

    try {
        const apiResults = configuration.reportMode === 'metrics' ? undefined : new Map<string, unknown>();
        await runScheduler(session, options, apiResults);
        options.signal?.removeEventListener('abort', onAbort);
        if (cancellationPromise !== undefined) {
            await cancellationPromise;
        }
        const serializedReport = await session.report();
        await session.close();
        const nativeReport = decodeReport(serializedReport);
        const chunks = nativeReport.chunks.map((chunk) => {
            const result = apiResults?.get(chunk.chunkId);
            return result === undefined
                ? chunk
                : { ...chunk, result };
        });
        const report: BatchExecutionReport = {
            ...nativeReport,
            chunks,
            ...(options.signal?.aborted
                ? { cancellationReason: cancellationReason ?? options.signal.reason }
                : {}),
        };
        return report;
    } catch (error) {
        options.signal?.removeEventListener('abort', onAbort);
        try {
            await session.close();
        } catch (closeError) {
            throw new AggregateError(
                [error, closeError],
                'Batch execution and native resource cleanup both failed.',
                { cause: error },
            );
        }
        throw error;
    }
}

async function runScheduler(
    session: NativeBatchWorkSession,
    options: BatchJobOptions,
    apiResults: Map<string, unknown> | undefined,
): Promise<void> {
    const active = new Set<Promise<void>>();
    let consecutiveIdleWaits = 0;
    let lastNativeError: string | undefined;

    for (;;) {
        let next;
        try {
            next = decodeNextWork(await session.nextWork());
        } catch (error) {
            lastNativeError = errorMessage(error);
            await session.failJob('NATIVE_PROTOCOL_ERROR', errorMessage(error));
            next = { state: 'waiting' as const };
        }

        if (next.state === 'complete') {
            await Promise.all(active);
            return;
        }
        if (next.state === 'waiting') {
            if (active.size === 0) {
                consecutiveIdleWaits += 1;
                if (consecutiveIdleWaits > 2) {
                    throw new BatchProtocolError(
                        lastNativeError === undefined
                            ? 'The native scheduler remained blocked without an active dispatcher operation.'
                            : `The native scheduler failed: ${lastNativeError}`,
                    );
                }
                continue;
            }
            consecutiveIdleWaits = 0;
            await Promise.race(active);
            continue;
        }

        consecutiveIdleWaits = 0;
        const operation = dispatchWork(session, next.work, options, apiResults);
        active.add(operation);
        void operation.then(
            () => active.delete(operation),
            () => active.delete(operation),
        );
    }
}

async function dispatchWork(
    session: NativeBatchWorkSession,
    work: NativeBatchWork['work'],
    options: BatchJobOptions,
    apiResults: Map<string, unknown> | undefined,
): Promise<void> {
    if (options.signal?.aborted) {
        await session.cancel();
        await completeWork(session, {
            chunkId: work.chunkId,
            started: false,
            succeeded: false,
        });
        return;
    }

    let result: BatchDispatcherResult;
    try {
        result = await dispatchChunk(work, options);
    } catch (error) {
        const protocolFailure = error instanceof BatchProtocolError
            || error instanceof BatchConfigurationError;
        if (protocolFailure) {
            await session.failJob(errorCode(error), errorMessage(error));
        }
        await completeWork(session, {
            chunkId: work.chunkId,
            started: true,
            succeeded: false,
            error: {
                code: errorCode(error),
                message: errorMessage(error),
            },
        });
        return;
    }

    try {
        await completeWork(session, {
            chunkId: work.chunkId,
            started: true,
            succeeded: true,
            ...(result.affectedRows === undefined ? {} : { affectedRows: result.affectedRows }),
            ...(result.resultCount === undefined ? {} : { resultCount: result.resultCount }),
        });
        if (result.result !== undefined) {
            apiResults?.set(work.chunkId, result.result);
        }
    } catch (error) {
        await session.failJob('NATIVE_PROTOCOL_ERROR', errorMessage(error));
    }
}

async function dispatchChunk(
    work: NativeBatchWork['work'],
    options: BatchJobOptions,
): Promise<BatchDispatcherResult> {
    const action = work.action;
    if (action === 'API') {
        const api = options.dispatchers?.api;
        if (api === undefined) {
            throw new BatchConfigurationError('No API dispatcher is configured for an API action.');
        }
        const apiResults = await api.executeChunk({
            chunkId: work.chunkId,
            sequence: work.sequence,
            action,
            items: work.items,
        });
        if (!Array.isArray(apiResults)) {
            throw new BatchProtocolError('The API dispatcher must return an array of chunk results.');
        }
        return {
            resultCount: apiResults.length,
            result: apiResults,
        };
    }

    const database = options.dispatchers?.database;
    if (database === undefined) {
        throw new BatchConfigurationError(`No database dispatcher is configured for ${work.action}.`);
    }
    const request = createDatabaseRequest(action, work, options.schema);
    const result = await executeDatabaseRequest(database, request);
    if (
        typeof result !== 'object'
        || result === null
        || typeof result.affectedRows !== 'number'
        || !Number.isSafeInteger(result.affectedRows)
        || result.affectedRows < 0
    ) {
        throw new BatchProtocolError('The database dispatcher returned an invalid affectedRows count.');
    }
    return { affectedRows: result.affectedRows };
}

function createDatabaseRequest(
    action: BatchDbAction,
    work: NativeBatchWork['work'],
    schema: BatchJobOptions['schema'],
): BatchDbMutationRequest {
    const records: BatchDbMutationRecord[] = work.items.map((item) => {
        const values = Object.fromEntries(
            schema.columns
                .filter((column) => action === 'INSERT'
                    ? !column.isGenerated
                    : !column.isPrimaryKey && column.updatable)
                .filter((column) => Object.hasOwn(item.payload, column.propertyName))
                .map((column) => [column.propertyName, item.payload[column.propertyName]]),
        );
        if (action === 'INSERT') {
            return { values };
        }
        const key = item.key;
        if (key === undefined) {
            throw new BatchProtocolError(
                `Native engine emitted ${action} without a primary-key identifier.`,
            );
        }
        return { key, values };
    });
    return {
        entityName: schema.entityName,
        action,
        records,
    };
}

async function executeDatabaseRequest(
    database: BatchDbExecutor,
    request: BatchDbMutationRequest,
): Promise<{ readonly affectedRows: number }> {
    return database.executeBatchMutation(request);
}

async function completeWork(
    session: NativeBatchWorkSession,
    completion: {
        readonly chunkId: string;
        readonly started: boolean;
        readonly succeeded: boolean;
        readonly affectedRows?: number;
        readonly resultCount?: number;
        readonly error?: { readonly code: string; readonly message: string };
    },
): Promise<void> {
    await session.completeWork(JSON.stringify(completion));
}

function validateOptions(options: BatchJobOptions): ResolvedBatchOptions {
    if (options.source.type !== 'csv' || options.source.path.trim().length === 0) {
        throw new BatchConfigurationError('A non-empty CSV source path is required.');
    }
    if (options.reportMode !== undefined && options.reportMode !== 'full' && options.reportMode !== 'metrics') {
        throw new BatchConfigurationError('reportMode must be full or metrics.');
    }
    const chunkSize = options.chunkSize ?? DEFAULT_CHUNK_SIZE;
    const concurrency = options.concurrency ?? DEFAULT_CONCURRENCY;
    if (!Number.isSafeInteger(chunkSize) || chunkSize <= 0) {
        throw new BatchConfigurationError('chunkSize must be a positive safe integer.');
    }
    if (!Number.isSafeInteger(concurrency) || concurrency <= 0) {
        throw new BatchConfigurationError('concurrency must be a positive safe integer.');
    }
    if (options.schema.columns.length === 0 || options.schema.primaryKeys.length === 0) {
        throw new BatchConfigurationError('The entity schema requires columns and primary keys.');
    }

    const allowedFields = new Set(options.schema.columns.map((column) => column.propertyName));
    for (const rule of options.rules) {
        if (rule.id.trim().length === 0 || !allowedFields.has(rule.condition.field)) {
            throw new BatchConfigurationError(`Rule "${rule.id}" has an invalid ID or field.`);
        }
        const condition = rule.condition;
        if (
            (condition.operator === 'in' || condition.operator === 'notIn')
            && (condition.values.length === 0 || condition.values.some((value) => typeof value !== 'string'))
        ) {
            throw new BatchConfigurationError(`${condition.operator} requires at least one string value.`);
        }
        if (
            (condition.operator === 'equals'
                || condition.operator === 'notEquals'
                || condition.operator === 'startsWith'
                || condition.operator === 'endsWith'
                || condition.operator === 'contains')
            && typeof condition.value !== 'string'
        ) {
            throw new BatchConfigurationError(`${condition.operator} requires a string value.`);
        }
    }

    const actions = new Set<BatchActionType>([
        options.defaultAction,
        ...options.rules.map((rule) => rule.action),
    ]);
    if (
        [...actions].some((action) => action !== 'REJECT' && action !== 'API')
        && options.dispatchers?.database === undefined
    ) {
        throw new BatchConfigurationError('A database dispatcher is required by the configured actions.');
    }
    if (actions.has('API') && options.dispatchers?.api === undefined) {
        throw new BatchConfigurationError('An API dispatcher is required by the configured actions.');
    }

    return {
        chunkSize,
        concurrency,
        errorPolicy: options.errorPolicy ?? 'CONTINUE_ON_ERROR',
    };
}

function cancelledBeforeOpen(reason: unknown): BatchExecutionReport {
    const metrics: BatchExecutionMetrics = {
        totalRead: 0,
        validCount: 0,
        insertedCount: 0,
        updatedCount: 0,
        upsertedCount: 0,
        apiDispatchedCount: 0,
        rejectedCount: 0,
        failedCount: 0,
        unknownCount: 0,
        undispatchedCount: 0,
        undeliveredSourceCount: 0,
        chunksProcessed: 0,
        chunksSucceeded: 0,
        chunksFailed: 0,
    };
    const items: readonly BatchItemOutcome[] = [];
    const errors: readonly BatchExecutionError[] = [];
    return {
        status: 'CANCELLED',
        durationMs: 0,
        metrics,
        items,
        errors,
        chunks: [],
        cancellationReason: reason,
    };
}

function decodeOpenError(error: unknown): Error {
    const message = errorMessage(error);
    if (message.startsWith('FERRON_BATCH_CONFIGURATION_ERROR:')) {
        return new BatchConfigurationError(message.slice('FERRON_BATCH_CONFIGURATION_ERROR:'.length), {
            cause: error,
        });
    }
    if (message.startsWith('FERRON_BATCH_SOURCE_ERROR:')) {
        return new BatchSourceError(message.slice('FERRON_BATCH_SOURCE_ERROR:'.length), { cause: error });
    }
    return error instanceof Error ? error : new BatchSourceError(message);
}

function errorCode(error: unknown): string {
    if (typeof error === 'object' && error !== null && 'code' in error) {
        const code = error.code;
        if (typeof code === 'string' && code.length > 0) {
            return code;
        }
    }
    return 'DISPATCH_FAILED';
}

function errorMessage(error: unknown): string {
    if (error instanceof Error) {
        return error.message;
    }
    if (typeof error === 'string') {
        return error;
    }
    return `Dispatcher rejected with a non-Error value (${typeof error}).`;
}

export type {
    BatchExecutionError,
};
