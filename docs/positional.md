# Fase 2. Objetos y filas posicionales

**Decisión.** Conservar los objetos por defecto. La opción `--positional-v1` reduce el volumen enviado por el proceso local. El cliente Java reconstruye los objetos antes de llamar al despachador, lo que también requiere trabajo. No hay una mejora uniforme del tiempo total.

## Bytes en el canal de salida

Con 100 000 registros se contaron los bytes UTF-8 de la cabecera y los lotes, incluidos sus saltos de línea. La configuración y las confirmaciones van por el canal de entrada. Se excluyó el reporte final porque usa el mismo formato y su duración varía.

| Bytes de note | Lote | Objetos (bytes) | Filas (bytes) | Reducción |
| ---: | ---: | ---: | ---: | ---: |
| 8 | 100 | 26 651 029 | 15 050 101 | 43,53 % |
| 8 | 1 000 | 26 582 627 | 14 982 599 | 43,64 % |
| 128 | 100 | 38 720 758 | 27 119 830 | 29,96 % |
| 128 | 1 000 | 38 652 356 | 27 052 328 | 30,01 % |

En lotes pequeños la cabecera inicial puede llegar a compensar el ahorro. El resultado depende del tamaño de los valores y del número y longitud de los nombres de propiedad.

## Tiempo y recursos

Se repitieron los doce escenarios de la [fase 1](baseline.md) en Windows x64 con el mismo equipo, configuración y JDK 21. Se comparan [objetos](baseline.csv) y [filas](positional.csv). Las cifras siguientes corresponden a diez millones de filas.

| Bytes de note | Lote | Segundos totales, objetos → filas | CPU JVM (s), objetos → filas | Heap JVM (MiB), objetos → filas |
| ---: | ---: | ---: | ---: | ---: |
| 8 | 100 | 73,124 → 79,215 | 30,750 → 27,094 | 77,9 → 77,8 |
| 8 | 1 000 | 69,914 → 71,601 | 30,016 → 25,547 | 102,5 → 78,4 |
| 128 | 100 | 90,813 → 88,176 | 36,031 → 29,859 | 77,9 → 77,9 |
| 128 | 1 000 | 86,942 → 83,690 | 34,813 → 30,125 | 100,5 → 102,3 |

Los tiempos totales incluyen Rust y Java. La CPU y la suma de picos de regiones del heap corresponden solo a la JVM. Se ejecutó una pasada por escenario en sesiones distintas, con otras comprobaciones en el equipo. Las variaciones de tiempo son orientativas. Para decidir sobre otro transporte, repetir las series alternando el orden en un equipo sin carga y comparar las medianas.

## Reproducción

Seguir los pasos de [compilación y pruebas](baseline.md) hasta ejecutar `ContractTest`. En la misma sesión PowerShell ejecutar:

```powershell
node scripts/measure-jsonl-bytes.mjs $worker
java -Xms128m -Xmx512m -cp $cp JsonlBenchmark $worker OBJECTS
java -Xms128m -Xmx512m -cp $cp JsonlBenchmark $worker POSITIONAL_V1
```

El [medidor de bytes](../scripts/measure-jsonl-bytes.mjs) utiliza Node como cliente de prueba independiente del paquete npm. El [programa Java](../scripts/JsonlBenchmark.java) incluye la reconstrucción del objeto entregado al despachador. [ContractTest](../java/ContractTest.java) compara las filas completas y el reporte salvo `durationMs`, con dos lotes, una regla, una columna ausente, un nulo JSON y un arreglo. También ejecuta los casos compartidos de validación, error del despachador y archivo ausente en ambos formatos y modos de reporte.
