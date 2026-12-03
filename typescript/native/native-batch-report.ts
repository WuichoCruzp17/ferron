import type { BatchActionType, ClassifiedBatchItem } from '../contracts/batch-classification.contract.js';
import type {
    BatchChunkOutcome,
    BatchExecutionError,
    BatchExecutionMetrics,
    BatchExecutionReport,
    BatchExecutionStatus,
    BatchItemOutcome,
    BatchItemOutcomeStatus,
    BatchSourcePosition,
    BatchStructuredError,
} from '../contracts/batch-report.contract.js';

import { BatchProtocolError } from '../errors/batch-errors.js';

interface SerializedPosition {
    readonly recordNumber: string;
    readonly lineStart: string;
    readonly lineEnd: string;
    readonly byteOffset: string;
}

export interface NativeBatchWork {
    readonly state: 'work';
    readonly work: {
        readonly chunkId: string;
        readonly sequence: number;
        readonly action: Exclude<BatchActionType, 'REJECT'>;
        readonly items: readonly (ClassifiedBatchItem & {
            readonly sourcePosition: SerializedPosition;
        })[];
    };
}

export type NativeBatchNext =
    | NativeBatchWork
    | { readonly state: 'waiting' }
    | { readonly state: 'complete' };

export function decodeNextWork(json: string): NativeBatchNext {
    const value = parseJsonRecord(json, 'next work');
    const state = readString(value.state, 'nextWork.state');
    if (state === 'waiting' || state === 'complete') {
        return { state };
    }
    if (state !== 'work') {
        throw new BatchProtocolError(`Unknown batch scheduler state "${state}".`);
    }
    const work = parseRecord(value.work, 'nextWork.work');
    const action = readAction(work.action);
    if (action === 'REJECT') {
        throw new BatchProtocolError('The native scheduler returned a REJECT chunk.');
    }
    if (!Array.isArray(work.items)) {
        throw new BatchProtocolError('The native scheduler returned invalid chunk items.');
    }
    return {
        state: 'work',
        work: {
            chunkId: readString(work.chunkId, 'work.chunkId'),
            sequence: readNumber(work.sequence, 'work.sequence'),
            action,
            items: work.items.map((item) => decodeWorkItem(item)),
        },
    };
}

export function decodeReport(json: string): BatchExecutionReport {
    const report = parseJsonRecord(json, 'execution report');
    if (!Array.isArray(report.items) || !Array.isArray(report.errors) || !Array.isArray(report.chunks)) {
        throw new BatchProtocolError('The native report has invalid result collections.');
    }
    return {
        status: readStatus(report.status),
        durationMs: readNumber(report.durationMs, 'report.durationMs'),
        metrics: decodeMetrics(report.metrics),
        items: decodeItems(report.items),
        errors: decodeErrors(report.errors),
        chunks: decodeChunks(report.chunks),
    };
}

function decodeWorkItem(input: unknown): NativeBatchWork['work']['items'][number] {
    const item = parseRecord(input, 'work item');
    const action = readAction(item.action);
    if (action === 'REJECT') {
        throw new BatchProtocolError('The native scheduler returned a rejected item for dispatch.');
    }
    return {
        recordIndex: readNumber(item.recordIndex, 'item.recordIndex'),
        sourceLine: readNumber(item.sourceLine, 'item.sourceLine'),
        sourcePosition: decodeSerializedPosition(item.sourcePosition),
        action,
        payload: parseRecord(item.payload, 'item.payload'),
        ...(item.recordIdentifier === null || item.recordIdentifier === undefined
            ? {}
            : { key: parseRecord(item.recordIdentifier, 'item.recordIdentifier') }),
        ...(typeof item.ruleId === 'string' ? { ruleId: item.ruleId } : {}),
    };
}

function decodeItems(input: unknown): readonly BatchItemOutcome[] {
    if (!Array.isArray(input)) {
        throw new BatchProtocolError('The native report has invalid items.');
    }
    return input.map((raw) => {
        const item = parseRecord(raw, 'report item');
        const action = item.action === null || item.action === undefined
            ? undefined
            : readAction(item.action);
        return {
            recordIndex: readNumber(item.recordIndex, 'item.recordIndex'),
            sourceLine: readNumber(item.sourceLine, 'item.sourceLine'),
            sourcePosition: decodeSourcePosition(item.sourcePosition),
            ...(item.recordIdentifier === null || item.recordIdentifier === undefined
                ? {}
                : { recordIdentifier: parseRecord(item.recordIdentifier, 'item.recordIdentifier') }),
            ...(action === undefined ? {} : { action }),
            status: readItemStatus(item.status),
            errors: decodeStructuredErrors(item.errors),
        };
    });
}

function decodeMetrics(input: unknown): BatchExecutionMetrics {
    const metrics = parseRecord(input, 'report.metrics');
    return {
        totalRead: readNumber(metrics.totalRead, 'metrics.totalRead'),
        validCount: readNumber(metrics.validCount, 'metrics.validCount'),
        insertedCount: readNumber(metrics.insertedCount, 'metrics.insertedCount'),
        updatedCount: readNumber(metrics.updatedCount, 'metrics.updatedCount'),
        upsertedCount: readNumber(metrics.upsertedCount, 'metrics.upsertedCount'),
        apiDispatchedCount: readNumber(metrics.apiDispatchedCount, 'metrics.apiDispatchedCount'),
        rejectedCount: readNumber(metrics.rejectedCount, 'metrics.rejectedCount'),
        failedCount: readNumber(metrics.failedCount, 'metrics.failedCount'),
        unknownCount: readNumber(metrics.unknownCount, 'metrics.unknownCount'),
        undispatchedCount: readNumber(metrics.undispatchedCount, 'metrics.undispatchedCount'),
        undeliveredSourceCount: readNumber(metrics.undeliveredSourceCount, 'metrics.undeliveredSourceCount'),
        chunksProcessed: readNumber(metrics.chunksProcessed, 'metrics.chunksProcessed'),
        chunksSucceeded: readNumber(metrics.chunksSucceeded, 'metrics.chunksSucceeded'),
        chunksFailed: readNumber(metrics.chunksFailed, 'metrics.chunksFailed'),
    };
}

function decodeErrors(input: unknown): readonly BatchExecutionError[] {
    if (!Array.isArray(input)) {
        throw new BatchProtocolError('The native report has invalid errors.');
    }
    return input.map((raw) => {
        const error = parseRecord(raw, 'report error');
        const chunkId = typeof error.chunkId === 'string' ? error.chunkId : undefined;
        return {
            stage: readStage(error.stage),
            code: readString(error.code, 'error.code'),
            message: readString(error.message, 'error.message'),
            scope: error.scope === 'CHUNK' ? 'CHUNK' : 'JOB',
            ...(chunkId === undefined ? {} : { chunkId }),
        };
    });
}

function decodeChunks(input: unknown): readonly BatchChunkOutcome[] {
    if (!Array.isArray(input)) {
        throw new BatchProtocolError('The native report has invalid chunks.');
    }
    return input.map((raw) => {
        const chunk = parseRecord(raw, 'report chunk');
        const action = readAction(chunk.action);
        if (action === 'REJECT') {
            throw new BatchProtocolError('The native report contains a REJECT chunk.');
        }
        const status = readString(chunk.status, 'chunk.status');
        if (status !== 'SUCCEEDED' && status !== 'UNKNOWN' && status !== 'UNDISPATCHED') {
            throw new BatchProtocolError(`Unknown chunk outcome status "${status}".`);
        }
        const affectedRows = optionalNumber(chunk.affectedRows, 'chunk.affectedRows');
        const resultCount = optionalNumber(chunk.resultCount, 'chunk.resultCount');
        return {
            chunkId: readString(chunk.chunkId, 'chunk.chunkId'),
            action,
            status,
            itemCount: readNumber(chunk.itemCount, 'chunk.itemCount'),
            ...(affectedRows === undefined ? {} : { affectedRows }),
            ...(resultCount === undefined ? {} : { resultCount }),
        };
    });
}

function decodeStructuredErrors(input: unknown): readonly BatchStructuredError[] {
    if (!Array.isArray(input)) {
        throw new BatchProtocolError('The native report item has invalid errors.');
    }
    return input.map((raw) => {
        const error = parseRecord(raw, 'item error');
        return {
            stage: readStage(error.stage),
            code: readString(error.code, 'item.error.code'),
            message: readString(error.message, 'item.error.message'),
        };
    });
}

function decodeSourcePosition(input: unknown): BatchSourcePosition {
    const position = parseRecord(input, 'source position');
    return {
        recordNumber: readBigInt(position.recordNumber, 'sourcePosition.recordNumber'),
        lineStart: readBigInt(position.lineStart, 'sourcePosition.lineStart'),
        lineEnd: readBigInt(position.lineEnd, 'sourcePosition.lineEnd'),
        byteOffset: readBigInt(position.byteOffset, 'sourcePosition.byteOffset'),
    };
}

function decodeSerializedPosition(input: unknown): SerializedPosition {
    const position = parseRecord(input, 'work source position');
    return {
        recordNumber: readString(position.recordNumber, 'sourcePosition.recordNumber'),
        lineStart: readString(position.lineStart, 'sourcePosition.lineStart'),
        lineEnd: readString(position.lineEnd, 'sourcePosition.lineEnd'),
        byteOffset: readString(position.byteOffset, 'sourcePosition.byteOffset'),
    };
}

function readStatus(value: unknown): BatchExecutionStatus {
    if (value === 'COMPLETED' || value === 'PARTIAL_SUCCESS' || value === 'FAILED' || value === 'CANCELLED') {
        return value;
    }
    throw new BatchProtocolError(`Unknown batch execution status "${String(value)}".`);
}

function readAction(value: unknown): BatchActionType {
    if (value === 'INSERT' || value === 'UPDATE' || value === 'UPSERT' || value === 'API' || value === 'REJECT') {
        return value;
    }
    throw new BatchProtocolError(`Unknown batch action "${String(value)}".`);
}

function readItemStatus(value: unknown): BatchItemOutcomeStatus {
    if (value === 'SUCCEEDED' || value === 'FAILED' || value === 'REJECTED' || value === 'UNDISPATCHED' || value === 'UNKNOWN') {
        return value;
    }
    throw new BatchProtocolError(`Unknown item outcome status "${String(value)}".`);
}

function readStage(value: unknown): BatchStructuredError['stage'] {
    if (
        value === 'SOURCE_INGESTION'
        || value === 'BUSINESS_RULE'
        || value === 'DB_EXECUTION'
        || value === 'API_EXECUTION'
        || value === 'JOB'
    ) {
        return value;
    }
    throw new BatchProtocolError(`Unknown batch error stage "${String(value)}".`);
}

function parseJsonRecord(json: string, name: string): Record<string, unknown> {
    let value: unknown;
    try {
        value = JSON.parse(json);
    } catch (error) {
        throw new BatchProtocolError(`Invalid ${name} JSON from native engine.`, { cause: error });
    }
    return parseRecord(value, name);
}

function parseRecord(value: unknown, name: string): Record<string, unknown> {
    if (typeof value !== 'object' || value === null || Array.isArray(value)) {
        throw new BatchProtocolError(`Invalid ${name} object from native engine.`);
    }
    return value as Record<string, unknown>;
}

function readString(value: unknown, name: string): string {
    if (typeof value !== 'string') {
        throw new BatchProtocolError(`Invalid ${name} from native engine.`);
    }
    return value;
}

function readNumber(value: unknown, name: string): number {
    if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < 0) {
        throw new BatchProtocolError(`Invalid ${name} from native engine.`);
    }
    return value;
}

function optionalNumber(value: unknown, name: string): number | undefined {
    return value === null || value === undefined ? undefined : readNumber(value, name);
}

function readBigInt(value: unknown, name: string): bigint {
    if (typeof value !== 'string' || !/^\d+$/.test(value)) {
        throw new BatchProtocolError(`Invalid ${name} from native engine.`);
    }
    return BigInt(value);
}
