import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createInterface } from 'node:readline';

const worker = process.argv[2];
if (!worker) throw new Error('Expected path to ferron-worker');
const config = JSON.parse(await readFile(new URL('../tests/contract/config.json', import.meta.url)));
const rows = 100_000;

async function measure(csv, chunkSize, positional) {
    const args = positional ? [csv, '--positional-v1'] : [csv];
    const child = spawn(worker, args, { stdio: ['pipe', 'pipe', 'inherit'] });
    const closed = once(child, 'close');
    const lines = createInterface({ input: child.stdout });
    const send = message => child.stdin.write(JSON.stringify(message) + '\n');
    let bytes = 0;
    let report;
    try {
        send({ ...config, chunkSize });
        for await (const line of lines) {
            const message = JSON.parse(line);
            if (message.error) throw new Error(message.error);
            if (message.report) {
                report = message.report;
                continue;
            }
            // Count the schema and work frames, including the worker's LF delimiters.
            bytes += Buffer.byteLength(line) + 1;
            if (message.positionalV1) continue;
            const { chunkId, items, rows } = message.work;
            send({ chunkId, started: true, succeeded: true, affectedRows: (positional ? rows : items).length });
        }
        assert.equal((await closed)[0], 0);
        assert.equal(report.status, 'COMPLETED');
        assert.equal(report.metrics.insertedCount, rows);
        return bytes;
    } finally {
        child.stdin.end();
        if (child.exitCode === null) child.kill();
    }
}

const dir = await mkdtemp(join(tmpdir(), 'ferron-wire-'));
try {
    const csv = join(dir, 'input.csv');
    console.log('rows,noteBytes,chunkSize,objectBytes,positionalBytes,reductionPercent');
    for (const width of [8, 128]) {
        const suffix = ',Customer,' + 'x'.repeat(width) + '\n';
        await writeFile(csv, 'id,name,note\n' + Array.from({ length: rows }, (_, i) => (i + 1) + suffix).join(''));
        for (const size of [100, 1000]) {
            const objects = await measure(csv, size, false);
            const positional = await measure(csv, size, true);
            console.log([rows, width, size, objects, positional, (100 * (1 - positional / objects)).toFixed(2)].join(','));
        }
    }
} finally {
    await rm(dir, { recursive: true, force: true });
}
