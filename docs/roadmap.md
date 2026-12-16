# Ferron en distintos lenguajes

Esta hoja de ruta propone cómo integrar Ferron en otros proyectos sin exigir un lenguaje, framework o herramienta de destino. La primera fase establece la referencia para evaluar las propuestas posteriores. Cada optimización depende de las mediciones de la fase anterior.

## Punto de partida

El motor Rust lee CSV, valida filas, aplica reglas y coordina lotes. Cada aplicación decide cómo ejecutar las acciones y devuelve el resultado al motor.

| Cliente actual | Cómo accede al motor | Qué recibe la aplicación |
| --- | --- | --- |
| TypeScript en Node.js 24+ | Node-API dentro del proceso | Solicitudes tipadas para los despachadores de base de datos y API |
| Java 8+ | Proceso local `ferron-worker` con JSON Lines en UTF-8 | Un `Ferron.Chunk` por vez, con la acción y los elementos clasificados |
| Python 3.10+ | Proceso local `ferron-worker` con JSON de objetos o posicional | Un `Chunk` con registros y metadatos de origen |

El [contrato del proceso local](protocol.md) documenta el intercambio actual. Java y Python trabajan con concurrencia 1 y aún carecen de cancelación cooperativa. TypeScript mantiene su propia coordinación de concurrencia y cancelación.

## Compromiso de compatibilidad con TypeScript

En todas las fases se conserva la ruta directa de Node-API. Las aplicaciones existentes seguirán usando `@ferron-engine/batch` y `executeBatch` sin migración, procesos auxiliares ni dependencias de Java. Se mantienen las exportaciones ESM, tipos, opciones, valores predeterminados, despachadores, errores, reportes y comportamiento de `AbortSignal`.

Para verificar cada cambio de implementación que pueda afectar al motor o al paquete npm:

1. Ejecutar `pnpm build`, `pnpm typecheck` y `pnpm test`. Comparar las declaraciones públicas con las de la versión anterior.
2. Probar los mismos CSV y configuraciones antes y después. Comparar acciones, datos entregados, errores y contadores en los modos `full` y `metrics`. Incluir concurrencia, cancelación y `FAIL_FAST`.
3. Ejecutar `pnpm pack`, instalar el paquete en un proyecto limpio y ejecutar el [ejemplo de TypeScript](../README.md#usage) sin Java ni el ejecutable auxiliar. Verificar las plataformas de la [guía de publicación](release.md).

Si un cambio altera el contrato observable de TypeScript, corregirlo antes de integrar la fase.

## Fase 1. Documentar el contrato común y medir el rendimiento actual

Ya están disponibles el [contrato con ejemplos](protocol.md), los [casos compartidos](../tests/contract/expected.json) y las [doce mediciones de referencia](baseline.md). Los resultados corresponden a Windows x64. La validación en Linux y macOS queda pendiente.

Describir el ciclo de una ejecución con ejemplos reproducibles. El cliente indica el origen y la configuración, recibe un lote identificado, confirma el resultado o comunica un error y finalmente obtiene el reporte. Especificar tipos, nulos, precisión numérica, campos opcionales, versiones admitidas y qué ocurre si se interrumpe la comunicación después de ejecutar una acción.

Crear casos compartidos con CSV, configuración y resultados esperados. Incluir caracteres Unicode, campos vacíos, rechazos, errores del despachador y archivos ausentes. Comparar los datos equivalentes entre clientes, respetando las capacidades de cada uno.

Medir JSON Lines con 100 mil, 1 millón y 10 millones de filas, variando el ancho de fila y el tamaño de lote. Registrar filas por segundo, CPU, memoria máxima y pausas de recolección de basura cuando corresponda. Separar el costo del transporte del tiempo de escritura en el destino mediante un despachador que solo cuente filas.

**Criterio de cierre.** Otro cliente puede reproducir los ejemplos con la especificación y existe una medición de referencia repetible.

## Fase 2. Evaluar filas posicionales en JSON

El proceso local admite [filas posicionales](protocol.md) de forma opcional. Los nombres y tipos se envían una vez por sesión. Los objetos siguen siendo el formato predeterminado. Las [mediciones en Windows x64](positional.md) muestran un ahorro de bytes y resultados de velocidad variables.

El orden sigue el esquema. Los índices de ausencia distinguen propiedades omitidas de nulos explícitos. Las pruebas comparan identificadores, acción, regla, posición de origen y reporte entre formatos. TypeScript conserva la ruta directa de Node-API.

**Criterio de cierre.** Reconstruir los mismos registros y reportes de la fase 1 y medir el ahorro de bytes, CPU y memoria. Si la mejora es insignificante, conservar el formato actual.

## Fase 3. Comparar MessagePack con JSON Lines

Se compararon los tres formatos en Windows x64. El [experimento de MessagePack](msgpack.md) reduce los bytes transferidos, con resultados de tiempo variables. Se conserva como prototipo aislado. La distribución actual mantiene ambos modos JSON y TypeScript sigue usando Node-API.

**Criterio de cierre.** Publicar resultados comparables con la misma máquina, datos y configuración. Adoptar el formato opcional solo si la mejora justifica las dependencias y el mantenimiento adicional.

## Fase 4. Validar la integración desde otro entorno

El [cliente Python](../python/README.md) implementa ambos formatos JSON usando únicamente la biblioteca estándar y el ejecutable Rust. Se verificaron los casos compartidos en Python 3.12, Java 8 y 21 y TypeScript. La [comparación de clientes](clients.md) documenta las pruebas de arranque y procesamiento en Windows x64.

El plugin independiente [Ferron CSV Input](../pentaho/README.md) convierte los lotes en filas tipadas de Pentaho Data Integration. Las conversiones de tipos, conexiones y transacciones específicas de cada herramienta pertenecen al adaptador. Cada integración tendrá su propio paquete y ciclo de publicación.

**Criterio de cierre.** El cliente nuevo procesa los casos de referencia sin añadir dependencias de su entorno al motor ni al paquete npm.

## Fase 5. Evaluar acceso nativo

Se evaluaron JNI con un búfer directo gestionado por Java y PyO3 con lotes de bytes propiedad de Python. Los [resultados de Windows x64](native.md) incluyen 24 mediciones, el ciclo de vida de la memoria, pruebas de interrupción y los pasos para reproducir el experimento. Cada adaptador completó 2,000 sesiones cortas y una ejecución de 100,000 lotes.

**Decisión.** Mantener los adaptadores en `scripts/native` como prototipos independientes. El ahorro relativo fue mayor con archivos pequeños. Java y Python conservan el proceso local por defecto. TypeScript mantiene Node-API. Antes de distribuir binarios nativos conviene validar las plataformas restantes y medir cargas reales de los proyectos consumidores.
