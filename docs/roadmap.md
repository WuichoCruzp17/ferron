# Ferron en distintos lenguajes

Esta hoja de ruta propone cómo integrar Ferron en otros proyectos sin exigir un lenguaje, framework o herramienta de destino. La primera fase establece la referencia para evaluar las propuestas posteriores. Cada optimización depende de las mediciones de la fase anterior.

## Punto de partida

El motor Rust lee CSV, valida filas, aplica reglas y coordina lotes. Cada aplicación decide cómo ejecutar las acciones y devuelve el resultado al motor.

| Cliente actual | Cómo accede al motor | Qué recibe la aplicación |
| --- | --- | --- |
| TypeScript en Node.js 24+ | Node-API dentro del proceso | Solicitudes tipadas para los despachadores de base de datos y API |
| Java 8+ | Proceso local `ferron-worker` con JSON Lines en UTF-8 | Un `Ferron.Chunk` por vez, con la acción y los elementos clasificados |

El [contrato del proceso local](protocol.md) documenta el intercambio actual. Java trabaja con concurrencia 1 y aún carece de cancelación cooperativa. TypeScript mantiene su propia coordinación de concurrencia y cancelación.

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

Si la serialización sigue limitando el rendimiento, probar MessagePack sobre el mismo proceso local. Especificar cómo se delimitan los mensajes binarios, el tamaño máximo y cómo se selecciona una versión compatible antes de despachar el primer lote. Mantener JSON Lines para los clientes existentes.

**Criterio de cierre.** Publicar resultados comparables con la misma máquina, datos y configuración. Adoptar el formato opcional solo si la mejora justifica las dependencias y el mantenimiento adicional.

## Fase 4. Validar la integración desde otro entorno

Implementar un cliente mínimo en un tercer lenguaje usando la especificación y los casos compartidos. Documentar cómo iniciar y cerrar una sesión, procesar lotes y gestionar fallos sin depender de los clientes existentes.

Un futuro plugin de Pentaho Data Integration podría convertir las filas al formato de sus pasos dentro del propio plugin. Las conversiones de tipos, conexiones y transacciones específicas de cada herramienta pertenecen al adaptador. Cada integración tendrá su propio paquete y ciclo de publicación.

**Criterio de cierre.** El cliente nuevo procesa los casos de referencia sin añadir dependencias de su entorno al motor ni al paquete npm.

## Fase 5. Evaluar acceso nativo cuando las mediciones lo justifiquen

Si el costo de copiar datos entre procesos sigue siendo relevante, comparar el proceso local con una interfaz nativa opcional. Para Java se podría evaluar JNI con buffers directos. Definir quién administra la memoria, cuánto tiempo es válido cada lote y cómo se liberan los recursos ante errores.

**Criterio de cierre.** Verificar rendimiento, estabilidad y liberación de memoria en ejecuciones prolongadas. Conservar la opción portable para proyectos que prefieran aislar el motor en otro proceso.
