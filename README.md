# Ferron

Ferron procesa archivos CSV por bloques. El motor Rust valida las filas, aplica reglas en orden y entrega bloques a ejecutores TypeScript que proporciona la aplicación. Esta primera versión expone una API ESM para Node.js 24 o posterior.

## Estructura

| Ruta | Responsabilidad |
| --- | --- |
| `crates/csv` | Lectura, decodificación y validación estructural del CSV |
| `crates/engine` | Esquemas, reglas, planificación, cancelación y reportes |
| `src` | Binding NAPI y medición de asignaciones del addon |
| `typescript` | API pública y coordinación de ejecutores TypeScript |
| `tests` | Pruebas de integración del binding con la API TypeScript |

Los crates de lectura y motor se pueden compilar y probar con Rust. Para compilar el paquete Node.js también necesitas pnpm 10.0.0 y las herramientas nativas de compilación de tu plataforma.

```sh
pnpm install --frozen-lockfile
cargo test --locked -p ferron-engine -p ferron-csv
pnpm build
pnpm typecheck
pnpm test
pnpm pack
```

## Uso

El ejemplo espera un archivo `customers.csv` con el encabezado `id` y al menos una fila con un entero. El ejecutor inyectado recibe cada bloque de registros y devuelve su número de filas afectadas.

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

El ejecutor de ejemplo escribe en consola. Una aplicación puede inyectar un repositorio, una transacción o un cliente HTTP. Las reglas admiten igualdad, pertenencia, presencia, vacío, prefijo, sufijo y subcadena. La primera coincidencia elige la acción. Los patrones distinguen mayúsculas de minúsculas.

El modo `full` conserva los resultados individuales. El modo `metrics` conserva todos los contadores y hasta 100 incidencias por colección. `FAIL_FAST` detiene nuevas admisiones ante un fallo de despacho. `AbortSignal` detiene la admisión de forma cooperativa y permite que terminen las operaciones ya iniciadas.

## Distribución y migración

Instala el tarball generado con `npm install /ruta/al/ferron-engine-batch-0.1.0.tgz`. Compila y empaqueta en la plataforma del consumidor para incluir su binario nativo. El paquete npm se llama `@ferron-engine/batch`. El procedimiento para preparar un tarball multiplataforma y publicar la primera versión está en [la guía de publicación](docs/release.md).

Ferron deriva del módulo Batch y del lector CSV de TyORM. El consumidor TyORM puede seguir usando sus metadatos, transacciones y `Repository.saveMany` mediante un ejecutor inyectado. La migración del ejemplo PostgreSQL al paquete Ferron se realiza en TyORM.
