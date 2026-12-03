import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { copyFile, mkdtemp, readdir, rm, writeFile } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';

const input = process.argv[2];
if (!input || process.argv.length !== 3) {
    throw new Error('Usage: node scripts/test-packed-consumer.mjs <ferron.tgz>');
}

const tarball = resolve(input);
const directory = await mkdtemp(join(tmpdir(), 'ferron-packed-'));
const require = createRequire(import.meta.url);

function run(command, args) {
    const result = spawnSync(command, args, {
        cwd: directory,
        stdio: 'inherit',
    });
    if (result.error) throw result.error;
    assert.equal(result.status, 0, `${command} exited with ${result.status ?? result.signal}`);
}

try {
    await copyFile(tarball, join(directory, 'ferron.tgz'));
    await writeFile(join(directory, 'package.json'), '{"private":true,"type":"module"}\n');
    await writeFile(join(directory, 'input.csv'), 'id;name\n1; Ana \n2; Luis \n');
    const npmArgs = ['install', '--offline', '--ignore-scripts', '--no-audit', '--no-package-lock', './ferron.tgz'];
    if (process.platform === 'win32') {
        const npmCli = join(dirname(process.execPath), 'node_modules', 'npm', 'bin', 'npm-cli.js');
        run(process.execPath, [npmCli, ...npmArgs]);
    } else {
        run('npm', npmArgs);
    }

    assert.deepEqual((await readdir(join(directory, 'node_modules'))).filter(name => !name.startsWith('.')), ['@ferron-engine']);
    assert.deepEqual(await readdir(join(directory, 'node_modules', '@ferron-engine')), ['batch']);
    const files = await readdir(join(directory, 'node_modules', '@ferron-engine', 'batch'));
    for (const name of ['crates', 'src', 'target', 'tests', 'typescript']) {
        assert(!files.includes(name), `Unexpected package directory: ${name}`);
    }

    await writeFile(join(directory, 'consumer.mts'), `
import { executeBatch, CsvTrim, type BatchEntitySchema } from '@ferron-engine/batch';

const schema: BatchEntitySchema = {
    entityName: 'Customer',
    primaryKeys: ['id'],
    columns: [
        { propertyName: 'id', dataType: 'integer', nullable: false, isPrimaryKey: true, isGenerated: false, updatable: false },
        { propertyName: 'name', dataType: 'string', nullable: false, isPrimaryKey: false, isGenerated: false, updatable: true },
    ],
};
const names: unknown[] = [];
const result = await executeBatch({
    source: { type: 'csv', path: 'input.csv', csvOptions: { delimiter: ';', trim: CsvTrim.Fields } },
    schema, rules: [], defaultAction: 'INSERT', reportMode: 'metrics',
    dispatchers: { database: {
        async executeBatchMutation({ records }) {
            for (const record of records) {
                if (typeof record.values !== 'object' || record.values === null || !('name' in record.values)) {
                    throw new Error('Missing customer name');
                }
                names.push(record.values.name);
            }
            return { affectedRows: records.length };
        },
    } },
});
if (result.status !== 'COMPLETED' || result.metrics.insertedCount !== 2
    || result.items.length !== 0 || names.join(',') !== 'Ana,Luis') {
    throw new Error('Unexpected packed Ferron behavior');
}
console.log('Packed Ferron processed two rows successfully.');
`);
    run(process.execPath, [require.resolve('typescript/bin/tsc'), '--strict', '--noEmit',
        '--target', 'ES2022', '--module', 'NodeNext', 'consumer.mts']);
    run(process.execPath, ['consumer.mts']);
} finally {
    await rm(directory, { recursive: true, force: true });
}
