import { readFileSync } from 'node:fs';
import { executeBatch } from '../../dist/index.js';

const [options, , path] = process.argv.slice(2);
const { version, ...config } = JSON.parse(readFileSync(options, 'utf8'));
const report = await executeBatch({
    ...config,
    source: { type: 'csv', path },
    dispatchers: {
        database: {
            async executeBatchMutation({ records }) {
                return { affectedRows: records.length };
            },
        },
    },
});
console.log(JSON.stringify({ status: report.status, metrics: report.metrics }));
