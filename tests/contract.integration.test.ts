import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { expect, it } from 'vitest';
import { BatchSourceError, executeBatch } from '../typescript/index.js';

const fixture = (name: string) => fileURLToPath(new URL('./contract/' + name, import.meta.url));
const config = JSON.parse(readFileSync(fixture('config.json'), 'utf8'));
const expected = JSON.parse(readFileSync(fixture('expected.json'), 'utf8'));

for (const reportMode of ['metrics', 'full'] as const) {
    for (const scenario of expected.cases) {
        it(`shared contract: ${scenario.name} in ${reportMode}`, async () => {
            const deliveries: unknown[] = [];
            const missing = scenario.error === 'source';
            const result = executeBatch({
                schema: config.schema,
                rules: config.rules,
                defaultAction: config.defaultAction,
                chunkSize: config.chunkSize,
                concurrency: config.concurrency,
                errorPolicy: config.errorPolicy,
                reportMode,
                source: { type: 'csv', path: fixture(missing ? 'missing.csv' : 'input.csv') },
                dispatchers: {
                    database: {
                        async executeBatchMutation({ action, records }) {
                            deliveries.push({ action, payloads: records.map(record => record.values) });
                            if (scenario.name === 'dispatcher') throw new Error('database unavailable');
                            return { affectedRows: records.length };
                        },
                    },
                },
            });
            if (missing) {
                await expect(result).rejects.toBeInstanceOf(BatchSourceError);
                expect(deliveries).toEqual([]);
                return;
            }
            const report = await result;
            expect(deliveries).toEqual([{ action: expected.action, payloads: expected.payloads }]);
            expect(report.status).toBe(scenario.status);
            expect(report.metrics).toMatchObject(scenario.metrics);
            expect(report.items.filter(item => item.status === scenario.itemStatus))
                .toHaveLength(scenario.itemCount);
        });
    }
}
