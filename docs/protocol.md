# Contrato de ejecución de Ferron

Esta guía describe la configuración versión 1 y los formatos de `ferron-worker` para objetos y filas posicionales. El número identifica la configuración. El transporte aún no negocia versiones. Un cliente nuevo debe probarse con el ejecutable que distribuya.

El motor recibe un origen CSV y una configuración. Clasifica las filas, agrupa por acción, delega los efectos externos al cliente y reúne las confirmaciones en un reporte. Cada aplicación controla sus conexiones y transacciones. TypeScript implementa este ciclo mediante Node-API y conserva sus propios tipos y concurrencia. Los mensajes siguientes corresponden al proceso local.

## Conversación con el proceso local

1. Iniciar `ferron-worker <ruta-del-csv>` con la ruta como un único argumento. Las rutas relativas se resuelven desde el directorio del proceso. Usar un proceso por ejecución.
2. Escribir por stdin un objeto JSON compacto por línea, en UTF-8 sin BOM, terminado en LF. Vaciar el búfer tras cada envío. El primer mensaje es la configuración. Leer stdout con la misma delimitación. Reservar stderr para diagnósticos. Los saltos de línea dentro de una cadena JSON deben ir escapados.
3. Interpretar cada respuesta por su propiedad superior. Para `work`, procesar el lote y enviar una confirmación con el mismo `chunkId`. Esperar la siguiente respuesta. El ejecutable espera una confirmación por lote y trabaja en serie.
4. Ante `report`, conservar el reporte y verificar salida 0. Ante `error`, conservar el mensaje y esperar una salida fallida. Si falta un mensaje terminal, hay JSON inválido o la salida es inesperada, considerar incompleta la sesión. Cerrar los canales y liberar el proceso en todos los casos.

## Formato opcional de filas posicionales

La invocación sin opciones conserva los objetos de la primera versión. Para recibir filas posicionales, iniciar `ferron-worker <ruta-del-csv> --positional-v1`. La selección se hace al crear el proceso. La configuración sigue siendo versión 1. El cliente Java permite elegir `Ferron.Format.POSITIONAL_V1` en la sobrecarga de `executeBatch`. La firma original usa `Ferron.Format.OBJECTS`.

Tras abrir el origen, el proceso emite una cabecera por sesión, incluso si no hay lotes. Cada entrada es un par de nombre de propiedad y tipo en el orden de `schema.columns`. Validar la cabecera contra la configuración antes de despachar. Si el proceso devuelve un error inicial o un ejecutable anterior omite la cabecera, terminar la sesión sin ejecutar la acción. La cabecera no requiere respuesta.

Ejemplo con [config.json](../tests/contract/config.json), [input.csv](../tests/contract/input.csv), finales LF y `chunkSize` ajustado a 1:

```json
{"positionalV1":[["id","integer"],["name","string"],["note","string"]]}
{"work":{"chunkId":"chunk-1","sequence":1,"action":"INSERT","rows":[[1,2,{"recordNumber":"1","lineStart":"2","lineEnd":"2","byteOffset":"13"},{"id":1},null,[1,"José",""],[]]]}}
```

Cada entrada de `work.rows` contiene siete posiciones. La acción es común al lote.

| Índice | Contenido |
| ---: | --- |
| 0 | `recordIndex` |
| 1 | `sourceLine` |
| 2 | `sourcePosition` con sus cuatro cadenas decimales |
| 3 | `recordIdentifier` o `null` |
| 4 | `ruleId` o `null` |
| 5 | Valores de `payload`, uno por columna de la cabecera |
| 6 | Índices de columnas ausentes, desde cero, en orden creciente y sin duplicados |

Una propiedad ausente ocupa un espacio `null` en los valores y su índice figura en la última lista. Un nulo explícito de una columna JSON conserva `null` y su índice queda fuera de la lista. Con columnas `id`, `note` y `extra`, los valores `[1,null,null]` y ausencias `[1]` reconstruyen `{"id":1,"extra":null}`. Una cadena vacía conserva `""`.

Los mensajes de confirmación, error y reporte son idénticos en ambos formatos. Para repetir la comparación consultar las [mediciones de la fase 2](positional.md).

## Configuración

Partir de [config.json](../tests/contract/config.json). Leerlo como JSON y serializarlo en una sola línea. Enviar las claves en camelCase y evitar campos desconocidos. La ruta se pasa aparte. Los valores por defecto que aplica cada SDK pueden diferir de los que acepta el ejecutable.

| Campo | Valor en el proceso local |
| --- | --- |
| `version` | Entero 1. Otra versión produce error antes del primer lote. |
| `schema` | Objeto con `entityName`, `columns` y `primaryKeys`. Opcionales `tableName` y `schema`. |
| `rules` | Lista ordenada. Cada regla tiene `id` único, `condition` y `action`. La primera coincidencia gana. Usar `[]` si no hay reglas. |
| `defaultAction` | `INSERT`, `UPDATE`, `UPSERT`, `API` o `REJECT`. Los rechazos se contabilizan sin despacharse. |
| `chunkSize`, `concurrency` | Enteros positivos. Usar concurrencia 1 con el proceso local. El tamaño es un límite, pueden llegar menos filas. |
| `errorPolicy` | `FAIL_FAST` deja de programar trabajo al fallar un lote. `CONTINUE_ON_ERROR` permite continuar. |
| `reportMode` | Opcional. `full` por defecto o `metrics` para conservar contadores y hasta 100 diagnósticos por colección. |
| `csvOptions` | Opcional. [Opciones del lector](../typescript/contracts/csv-reader-options.ts), con política de errores de lectura independiente. |

Cada columna requiere `propertyName` único, `dataType` y los booleanos `nullable`, `isPrimaryKey`, `isGenerated` y `updatable`. Se admite `columnName` opcional. La lista no vacía de claves primarias debe coincidir con las propiedades marcadas.

Ejemplo de regla con comparación sensible a mayúsculas:

```json
{"id":"skip","condition":{"field":"name","operator":"equals","value":"Omitir"},"action":"REJECT"}
```

También admiten `value` los operadores `notEquals`, `startsWith`, `endsWith` y `contains`. Para `in` y `notIn` usar `values` con una lista de cadenas. Para `exists`, `notExists`, `isEmpty` e `isNotEmpty` basta el campo y el operador.

## Valores y posiciones

| Tipo de columna | Representación en payload |
| --- | --- |
| `integer` | Entero decimal entre −9007199254740991 y 9007199254740991. El motor rechaza valores fuera del intervalo. |
| `float` | Número finito de doble precisión. Para conservar dígitos decimales exactos usar texto. |
| `boolean` | Booleano JSON. El lector acepta exactamente `true` o `false`. |
| `string`, `date` | Texto sin conversión automática de zona horaria. |
| `json` | Valor JSON, incluido `null`. La validación de entero seguro de una columna `integer` no se aplica recursivamente aquí. |
| `vector` | Arreglo JSON de números finitos. |

Una propiedad ausente y opcional queda fuera de `payload`. Una celda vacía presente en una columna de texto nullable conserva `""`. Un entero vacío falla la conversión aunque sea nullable. Una columna obligatoria no generada vacía o ausente produce `MISSING_REQUIRED_FIELD`.

## Lotes y confirmaciones

Ejemplo de respuesta para la primera fila de [input.csv](../tests/contract/input.csv) con `chunkSize` 1 y finales de línea LF:

```json
{"work":{"chunkId":"chunk-1","sequence":1,"action":"INSERT","items":[{"recordIndex":1,"sourceLine":2,"sourcePosition":{"recordNumber":"1","lineStart":"2","lineEnd":"2","byteOffset":"13"},"recordIdentifier":{"id":1},"action":"INSERT","payload":{"id":1,"name":"José","note":""},"ruleId":null}]}}
```

Tratar `chunkId` como identificador opaco de la sesión. `sequence`, `recordIndex` y `sourceLine` son números que comienzan en 1. Las posiciones detalladas son cadenas decimales para preservar precisión. El desplazamiento en bytes parte de cero y depende de los finales de línea. `recordIdentifier` y `ruleId` pueden ser nulos. El orden de las propiedades de los objetos carece de significado.

Enviar exactamente una de estas confirmaciones según el resultado. Usar el identificador recibido y conteos enteros no negativos. Las líneas muestran alternativas independientes para una mutación, una llamada API y un fallo después de iniciar la operación.

```json
{"chunkId":"chunk-1","started":true,"succeeded":true,"affectedRows":1}
{"chunkId":"chunk-1","started":true,"succeeded":true,"resultCount":1}
{"chunkId":"chunk-1","started":true,"succeeded":false,"error":{"code":"DB_DOWN","message":"Destino no disponible"}}
```

Si se sabe que la operación nunca empezó, enviar `started:false` y `succeeded:false`. El motor contabiliza las filas como `UNDISPATCHED`. Evitar enviar cuerpos de respuesta de servicios externos.

## Reporte, errores y recuperación

El mensaje final de ejecución contiene `report` con `status`, `durationMs`, `metrics`, `items`, `errors` y `chunks`. Los estados del motor son `COMPLETED`, `PARTIAL_SUCCESS`, `FAILED` y `CANCELLED`. El proceso actual carece de mensaje de cancelación cooperativa. Una salida 0 indica que se entregó el reporte. Consultar siempre su estado y contadores para saber qué se procesó.

Una configuración inválida, un archivo que no se puede abrir o una confirmación con identificador incorrecto pueden terminar con `{"error":"..."}` y código 1. El texto de error depende del sistema. Un fallo informado por el despachador tras iniciar el lote puede producir un reporte parcial con filas `UNKNOWN` y un error de lote.

Si se corta la conexión después de escribir en el destino, la operación podría haberse confirmado allí aunque Ferron no haya recibido la respuesta. El ejecutable no persiste las confirmaciones entre sesiones. Conciliar con el destino o usar claves de idempotencia propias antes de reintentar. Un `chunkId` puede repetirse en otra ejecución.

## Comprobación independiente

Con la configuración original y el CSV compartido se recibe un lote de dos elementos. Confirmarlo con `affectedRows` 2. La tercera fila se rechaza y el reporte parcial debe coincidir con el caso `validation` de [expected.json](../tests/contract/expected.json). Repetir con la confirmación de error para el caso `dispatcher`. El caso `missing` usa una ruta inexistente y debe fallar antes de entregar datos. Comparar los campos indicados en ambos modos de reporte. Los tiempos y textos locales pueden variar.

Las [pruebas del proceso](../crates/engine/tests/worker_protocol.rs) cubren además la acción API, versiones incompatibles y confirmaciones ausentes o incorrectas. Ver [instrucciones y mediciones](baseline.md).
