import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import type {
    BatchDbExecutor,
    BatchDbMutationRequest,
    BatchEntitySchema,
} from '../typescript/index.js';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { executeBatch } from '../typescript/index.js';
import { batchNativeAllocatedBytes, NativeBatchSession } from '../index.js';
import { BatchConfigurationError } from '../typescript/errors/batch-errors.js';

const temporaryDirectories: string[] = [];

afterEach(async () => {
    await Promise.all(temporaryDirectories.splice(0).map((directory) =>
        rm(directory, { recursive: true, force: true })));
});

async function createCsv(contents: string): Promise<string> {
    const directory = await mkdtemp(join(tmpdir(), 'ferron-'));
    temporaryDirectories.push(directory);
    const path = join(directory, 'input.csv');
    await writeFile(path, contents, 'utf8');
    return path;
}

const schema: BatchEntitySchema = {
    entityName: 'User',
    columns: [
        {
            propertyName: 'id',
            dataType: 'integer',
            nullable: false,
            isPrimaryKey: true,
            isGenerated: false,
            updatable: false,
        },
        {
            propertyName: 'name',
            dataType: 'string',
            nullable: false,
            isPrimaryKey: false,
            isGenerated: false,
            updatable: true,
        },
        {
            propertyName: 'operation',
            dataType: 'string',
            nullable: true,
            isPrimaryKey: false,
            isGenerated: false,
            updatable: true,
        },
    ],
    primaryKeys: ['id'],
};

describe('executeBatch', () => {
    it('keeps complete totals with bounded diagnostics and discards successful API payloads', async () => {
        const rows = Array.from({ length: 240 }, (_, index) =>
            `${index + 2},Customer,${index < 120 ? 'ok' : 'fail'}`);
        const path = await createCsv(['id,name,operation', '1,,fail', ...rows, ''].join('\n'));
        const executeChunk = vi.fn(async (chunk: { readonly items: readonly { readonly payload: Record<string, unknown> }[] }) => {
            if (chunk.items[0]?.payload.operation === 'fail') {
                throw Object.assign(new Error('Dispatcher unavailable'), { code: 'DB_DOWN' });
            }
            return [{ largePayload: 'result' }];
        });

        const report = await executeBatch({
            source: { type: 'csv', path },
            schema,
            rules: [],
            defaultAction: 'API',
            dispatchers: { api: { executeChunk } },
            chunkSize: 1,
            concurrency: 1,
            reportMode: 'metrics',
        });

        expect(executeChunk).toHaveBeenCalledTimes(240);
        expect(report.status).toBe('PARTIAL_SUCCESS');
        expect(report.metrics).toMatchObject({
            totalRead: 241,
            apiDispatchedCount: 120,
            rejectedCount: 1,
            unknownCount: 120,
            chunksSucceeded: 120,
            chunksFailed: 120,
        });
        expect(report.items).toHaveLength(100);
        expect(report.items[0]).toMatchObject({ status: 'REJECTED', sourcePosition: { lineStart: 2n } });
        expect(report.items.slice(1).every(item => item.status === 'UNKNOWN')).toBe(true);
        expect(report.errors).toHaveLength(100);
        expect(report.chunks).toHaveLength(100);
        expect(report.chunks.every(chunk => chunk.status === 'UNKNOWN' && chunk.result === undefined)).toBe(true);
    });



    it('frees native report storage when closing a session still referenced by JavaScript', async () => {
        const rows = Array.from({ length: 2000 }, (_, index) => `${index},Customer,`).join('\n');
        const path = await createCsv('id,name,operation\n' + rows + '\n');
        const session = await NativeBatchSession.open(path, JSON.stringify({
            version: 1,
            schema,
            rules: [],
            defaultAction: 'REJECT',
            chunkSize: 100,
            concurrency: 1,
            errorPolicy: 'FAIL_FAST',
        }));

        try {
            expect(JSON.parse(await session.nextWork())).toEqual({ state: 'complete' });
            expect(JSON.parse(await session.report()).items).toHaveLength(2000);
            const withReport = batchNativeAllocatedBytes();

            await session.close();

            expect(withReport - batchNativeAllocatedBytes()).toBeGreaterThan(100_000);
            await expect(session.report()).rejects.toThrow('Batch session is closed');
        } finally {
            await session.close();
        }
    });



    it('streams records into database and API dispatchers and preserves positions', async () => {
        const path = await createCsv(
            'id,name,operation\n1,Alice,INSERT\n2,Bob,API\n3,Cara,UPSERT\n4,,UPSERT\n',
        );
        const databaseCalls: BatchDbMutationRequest<unknown>[] = [];
        const database: BatchDbExecutor = {
            async executeBatchMutation(request) {
                databaseCalls.push(request);
                return { affectedRows: request.records.length };
            },
        };
        const api = {
            async executeChunk(chunk: { readonly items: readonly unknown[] }) {
                return chunk.items.map(() => ({ accepted: true }));
            },
        };

        const report = await executeBatch({
            source: { type: 'csv', path },
            schema,
            rules: [
                {
                    id: 'insert-new',
                    condition: { operator: 'equals', field: 'operation', value: 'INSERT' },
                    action: 'INSERT',
                },
                {
                    id: 'send-api',
                    condition: { operator: 'equals', field: 'operation', value: 'API' },
                    action: 'API',
                },
                {
                    id: 'upsert-existing',
                    condition: { operator: 'equals', field: 'operation', value: 'UPSERT' },
                    action: 'UPSERT',
                },
            ],
            defaultAction: 'REJECT',
            chunkSize: 2,
            concurrency: 2,
            dispatchers: { database, api },
        });

        expect(databaseCalls.map((call) => call.action)).toEqual(['INSERT', 'UPSERT']);
        expect(databaseCalls[0]?.records[0]?.values).toEqual({ id: 1, name: 'Alice', operation: 'INSERT' });
        expect(databaseCalls[1]?.records[0]?.key).toEqual({ id: 3 });
        expect(report.metrics.totalRead).toBe(4);
        expect(report.metrics.validCount).toBe(3);
        expect(report.metrics.insertedCount).toBe(1);
        expect(report.metrics.upsertedCount).toBe(1);
        expect(report.metrics.apiDispatchedCount).toBe(1);
        expect(report.metrics.rejectedCount).toBe(1);
        expect(report.items.find((item) => item.recordIndex === 2)?.sourcePosition?.lineStart).toBe(3n);
        expect(report.items.find((item) => item.recordIndex === 4)?.status).toBe('REJECTED');
        expect(report.chunks.find((chunk) => chunk.action === 'API')?.result).toEqual([
            { accepted: true },
        ]);
    });

    it('records chunk failures as unknown and continues under CONTINUE_ON_ERROR', async () => {
        const path = await createCsv(
            'id,name,operation\n1,Alice,INSERT\n2,Bob,INSERT\n3,Cara,INSERT\n',
        );
        let calls = 0;
        const database: BatchDbExecutor = {
            async executeBatchMutation(request) {
                calls += 1;
                if (calls === 1) {
                    throw Object.assign(new Error('database unavailable'), { code: 'DB_DOWN' });
                }
                return { affectedRows: request.records.length };
            },
        };

        const report = await executeBatch({
            source: { type: 'csv', path },
            schema,
            rules: [],
            defaultAction: 'INSERT',
            chunkSize: 2,
            concurrency: 1,
            errorPolicy: 'CONTINUE_ON_ERROR',
            dispatchers: { database },
        });

        expect(calls).toBe(2);
        expect(report.metrics.unknownCount).toBe(2);
        expect(report.metrics.insertedCount).toBe(1);
        expect(report.items.filter((item) => item.status === 'UNKNOWN')).toHaveLength(2);
        expect(report.errors).toMatchObject([
            {
                scope: 'CHUNK',
                stage: 'DB_EXECUTION',
                code: 'DB_DOWN',
                message: 'database unavailable',
            },
        ]);
    });

    it('stops scheduling after a FAIL_FAST error and reports queued work as undispatched', async () => {
        const path = await createCsv(
            'id,name,operation\n1,Alice,INSERT\n2,Bob,API\n3,Cara,INSERT\n',
        );
        const database: BatchDbExecutor = {
            async executeBatchMutation() {
                throw new Error('write rejected');
            },
        };
        const api = {
            executeChunk: vi.fn(async () => []),
        };

        const report = await executeBatch({
            source: { type: 'csv', path },
            schema,
            rules: [
                {
                    id: 'api-row',
                    condition: { operator: 'equals', field: 'operation', value: 'API' },
                    action: 'API',
                },
            ],
            defaultAction: 'INSERT',
            chunkSize: 2,
            concurrency: 1,
            errorPolicy: 'FAIL_FAST',
            dispatchers: { database, api },
        });

        expect(api.executeChunk).not.toHaveBeenCalled();
        expect(report.metrics.unknownCount).toBe(1);
        expect(report.metrics.undispatchedCount).toBe(1);
        expect(report.items.map((item) => item.status).sort()).toEqual(['UNDISPATCHED', 'UNKNOWN']);
    });

    it('cancels cooperatively, waits for started dispatches, and preserves AbortSignal.reason', async () => {
        const path = await createCsv(
            'id,name,operation\n1,Alice,INSERT\n2,Bob,INSERT\n3,Cara,INSERT\n',
        );
        const controller = new AbortController();
        const reason = { code: 'USER_STOP' };
        let markStarted: (() => void) | undefined;
        let releaseDispatch: (() => void) | undefined;
        const started = new Promise<void>((resolve) => {
            markStarted = resolve;
        });
        const gate = new Promise<void>((resolve) => {
            releaseDispatch = resolve;
        });
        const database: BatchDbExecutor = {
            async executeBatchMutation(request) {
                markStarted?.();
                await gate;
                return { affectedRows: request.records.length };
            },
        };

        const execution = executeBatch({
            source: { type: 'csv', path },
            schema,
            rules: [],
            defaultAction: 'INSERT',
            chunkSize: 1,
            concurrency: 1,
            dispatchers: { database },
            signal: controller.signal,
        });
        await Promise.race([
            started,
            execution.then(() => { throw new Error('Batch completed before dispatch started.'); }),
        ]);
        controller.abort(reason);
        releaseDispatch?.();

        const report = await execution;
        expect(report.status).toBe('CANCELLED');
        expect(report.cancellationReason).toBe(reason);
        expect(report.metrics.insertedCount).toBe(1);
        expect(report.metrics.totalRead).toBe(1);
    });

    it.each([null, { affectedRows: -1 }, { affectedRows: 0.5 }, { affectedRows: NaN }])(
        'stops scheduling on invalid database dispatcher result %j',
        async (result) => {
            const path = await createCsv('id,name,operation\n1,Alice,INSERT\n2,Bob,INSERT\n');
            const executeBatchMutation = vi.fn<BatchDbExecutor['executeBatchMutation']>();
            // Simulate a response from a JavaScript dispatcher outside the typed contract.
            // @ts-expect-error The response can be null at runtime.
            executeBatchMutation.mockResolvedValue(result);

            const report = await executeBatch({
                source: { type: 'csv', path },
                schema,
                rules: [],
                defaultAction: 'INSERT',
                chunkSize: 1,
                concurrency: 1,
                errorPolicy: 'CONTINUE_ON_ERROR',
                dispatchers: { database: { executeBatchMutation } },
            });

            expect(executeBatchMutation).toHaveBeenCalledTimes(1);
            expect(report.status).toBe('FAILED');
            expect(report.items.map((item) => item.status)).toEqual(['UNKNOWN']);
            expect(report.metrics.insertedCount).toBe(0);
            expect(report.errors).toEqual(expect.arrayContaining([
                expect.objectContaining({ scope: 'CHUNK', stage: 'DB_EXECUTION' }),
                expect.objectContaining({ scope: 'JOB', message: expect.stringContaining('affectedRows') }),
            ]));
        },
    );

    it('rejects physical column names in the CSV header before dispatch', async () => {
        const path = await createCsv('user_id,name,operation\n1,Alice,INSERT\n');
        const executeBatchMutation = vi.fn(async () => ({ affectedRows: 1 }));

        await expect(executeBatch({
            source: { type: 'csv', path },
            schema,
            rules: [],
            defaultAction: 'INSERT',
            dispatchers: { database: { executeBatchMutation } },
        })).rejects.toThrow(BatchConfigurationError);
        expect(executeBatchMutation).not.toHaveBeenCalled();
    });


    it('dispatches using the first matching string pattern', async () => {
        const path = await createCsv('id,name,operation\n1,Alpha,\n2,Beta,\n3,Gamma,\n4,alpha,\n');
        const executeChunk = vi.fn(async () => []);

        const report = await executeBatch({
            source: { type: 'csv', path },
            schema,
            rules: [
                { id: 'prefix', condition: { operator: 'startsWith', field: 'name', value: 'Al' }, action: 'API' },
                { id: 'suffix', condition: { operator: 'endsWith', field: 'name', value: 'eta' }, action: 'API' },
                { id: 'substring', condition: { operator: 'contains', field: 'name', value: 'amm' }, action: 'API' },
                { id: 'fallback', condition: { operator: 'contains', field: 'name', value: 'ph' }, action: 'REJECT' },
            ],
            defaultAction: 'REJECT',
            dispatchers: { api: { executeChunk } },
        });

        expect(executeChunk).toHaveBeenCalledWith(expect.objectContaining({
            items: [
                expect.objectContaining({ recordIndex: 1, ruleId: 'prefix' }),
                expect.objectContaining({ recordIndex: 2, ruleId: 'suffix' }),
                expect.objectContaining({ recordIndex: 3, ruleId: 'substring' }),
            ],
        }));
        expect(report.metrics.apiDispatchedCount).toBe(3);
        expect(report.items.find((item) => item.recordIndex === 4)?.status).toBe('REJECTED');
    });


    it('rejects invalid rule configuration before opening the source', async () => {
        await expect(executeBatch({
            source: { type: 'csv', path: 'missing.csv' },
            schema,
            rules: [
                {
                    id: 'bad-field',
                    condition: { operator: 'exists', field: 'unknown' },
                    action: 'INSERT',
                },
            ],
            defaultAction: 'REJECT',
        })).rejects.toBeInstanceOf(BatchConfigurationError);
    });
});
