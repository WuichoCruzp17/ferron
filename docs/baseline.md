# Referencia de rendimiento de JSON Lines

Se midió el cliente Java con el ejecutable Rust de la revisión `25384ef` en Windows x64, AMD Ryzen 5 2600, JDK 21.0.12, Gson 2.13.2 y compilación Rust release. [Resultados completos en CSV](baseline.csv).

| Filas | Bytes de note | Filas/s con lotes de 100 | Filas/s con lotes de 1 000 |
| ---: | ---: | ---: | ---: |
| 100 000 | 8 | 97 442 | 110 379 |
| 100 000 | 128 | 92 267 | 96 363 |
| 1 000 000 | 8 | 133 944 | 136 216 |
| 1 000 000 | 128 | 113 818 | 113 651 |
| 10 000 000 | 8 | 136 755 | 143 032 |
| 10 000 000 | 128 | 110 117 | 115 020 |

En esta corrida, aumentar el lote de 100 a 1 000 redujo el tiempo de 73,124 a 69,914 segundos con diez millones de filas y notas cortas. Con un millón de filas y notas largas el cambio fue mínimo. Es una pasada por combinación, sin calentamiento separado. El orden, la caché del sistema, la compilación JIT y otras tareas pueden influir. Repetir varias veces y comparar medianas antes de elegir un formato.

## Qué se midió

El [programa de medición](../scripts/JsonlBenchmark.java) genera un CSV UTF-8 por combinación de filas y ancho. Cada fila tiene un identificador incremental, el nombre fijo Customer y una nota de 8 o 128 caracteres ASCII. Reserva hasta 1,5 GB temporales y elimina cada archivo al terminar su serie.

Se usa la [configuración compartida](../tests/contract/config.json) con concurrencia 1 y reporte `metrics`. El despachador cuenta los elementos y el programa comprueba el estado y el total insertado. No se escribe en una base de datos.

- `seconds` y `rowsPerSecond` cubren el arranque del ejecutable, lectura, validación, clasificación, intercambio JSONL, procesamiento Java y reporte. Excluyen generación del CSV y arranque de la JVM. Esta prueba por sí sola no aísla el costo de serialización.
- `jvmCpuSeconds` mide tiempo de CPU acumulado del proceso Java durante la ejecución.
- `peakHeapPoolMiB` suma los máximos de uso de las regiones del heap reiniciados para cada caso. Es una cota aproximada porque los picos pueden ocurrir en instantes distintos.
- `jvmGcMs` suma el tiempo de recolección registrado por la JVM. Puede incluir trabajo concurrente. Para estudiar pausas individuales en JDK 21, añadir `-Xlog:gc*:file=target/gc.log` al comando Java y revisar las entradas de pausa.

Las tres últimas métricas excluyen el proceso Rust. Esta serie no mide memoria residente total ni CPU combinada. Se debe mantener el mismo entorno y alcance al comparar transportes.

## Repetir desde la raíz

Ejemplo para PowerShell con JDK 21, Maven, Rust y pnpm. El cliente y las pruebas de contrato también se ejecutaron con Java 8. En otros sistemas ajustar el separador de classpath y la extensión del ejecutable.

```powershell
cargo build --release --locked -p ferron-engine --bin ferron-worker
cargo test --locked -p ferron-engine --test worker_protocol
pnpm install --frozen-lockfile
pnpm build
pnpm typecheck
pnpm test
mvn -f java/pom.xml clean package dependency:copy-dependencies
New-Item -ItemType Directory -Force target/phase1 | Out-Null
$worker = 'target/release/ferron-worker.exe'
$cp = 'target/phase1;java/target/classes;java/target/dependency/*'
javac --release 8 -cp $cp -d target/phase1 java/ContractTest.java scripts/JsonlBenchmark.java
java -cp $cp ContractTest $worker
java -Xms128m -Xmx512m -cp $cp JsonlBenchmark $worker
```

Solo la última línea ejecuta las doce mediciones. Para compilar directamente con JDK 8, omitir `--release 8`. Los casos de [Java](../java/ContractTest.java) y [TypeScript](../tests/contract.integration.test.ts) usan las mismas entradas y resultados esperados. TypeScript accede al motor por Node-API sin ejecutar el programa auxiliar. Consultar el [contrato](protocol.md) para implementar un cliente independiente.
