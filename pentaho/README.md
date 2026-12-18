# Ferron CSV Input para Pentaho Data Integration

Paso de entrada para Spoon y Pan, probado con PDI Community Edition 8.3.0.0-371,
Windows x64 y Java 8. El motor Rust lee el CSV local, convierte los valores, valida
el esquema y aplica las reglas. Las filas válidas se entregan al flujo de Pentaho.

## Cómo funciona Ferron CSV Input

Ferron se encarga de leer y validar el archivo. Pentaho recibe filas listas para
transformar y decide a qué destino enviarlas. El diagrama muestra tres posibles
destinos. En el ejemplo incluido, el único destino es el paso de prueba **Valid rows**.

```mermaid
flowchart TD
    CSV[("Archivo CSV local")] --> R
    subgraph Rust["Motor Rust · ferron-worker"]
        R["Leer y convertir tipos"] --> V{"¿Cumple el esquema y las reglas?"}
        V -->|Sí| L["Agrupar por acción y tamaño de lote"]
        V -->|No| E["Contabilizar el rechazo y registrar el motivo"]
    end
    subgraph PDI["Pentaho Data Integration"]
        F["Ferron CSV Input"] -->|"Una fila tipada por registro"| T["Transformar o enrutar"]
        T --> DB["Table Output"]
        T --> REST["REST Client"]
        T --> OUT["Otros pasos"]
        LOG["Contadores y registro de ejecución"]
    end
    L -->|"Lotes JSON o FTB1"| F
    F -.->|"Confirmación del lote"| L
    E -->|"Reporte final"| LOG
```

1. **Lectura.** El paso inicia `ferron-worker` y le pasa la ruta del CSV y la configuración
   guardada en Spoon. Rust lee el archivo en el equipo donde se ejecuta la transformación.
2. **Validación.** El motor convierte los tipos, revisa los campos obligatorios y evalúa
   las reglas en orden. La primera coincidencia determina la acción. Si ninguna regla
   coincide, se usa `defaultAction`.
3. **Entrega.** Ferron agrupa los registros válidos según su acción y `chunkSize`.
   El paso convierte cada registro a una fila de Pentaho. Las filas de un mismo lote
   comparten el valor de `_ferron_chunk_id`.
4. **Confirmación.** El paso confirma el lote cuando ha entregado todas sus filas al flujo.
   La confirmación permite al motor continuar. Para saber si el destino guardó los datos,
   consulta el resultado del paso de salida correspondiente.
5. **Reporte.** Al finalizar, revisa el registro de ejecución. `totalRead` indica cuántos
   registros se leyeron, `rejectedCount` cuántos se descartaron y `chunksSucceeded`
   cuántos lotes confirmó el paso.

**Ejemplo de una fila.** En [customers.csv](example/customers.csv), la línea 2 contiene
`1,José,90.25,true`. Con la [configuración de la demo](example/customers.json), el paso
entrega estos valores al siguiente componente.

| id | name | balance | active | _ferron_chunk_id | _ferron_sequence | _ferron_action | _ferron_source_line | _ferron_rule_id |
| ---: | --- | ---: | --- | --- | ---: | --- | ---: | --- |
| 1 | José | 90.25 | true | chunk-1 | 1 | API | 2 | null |

Aquí `API` es la acción predeterminada y `null` indica que ninguna regla coincidió.
Para hacer una petición HTTP, configura un paso **REST Client** después de Ferron.


## Primera prueba en Spoon

1. Reinicia Spoon si estaba abierto al instalar el plugin.
2. Abre [FerronDemo.ktr](example/FerronDemo.ktr). Conserva [customers.csv](example/customers.csv) junto al archivo KTR.
3. Abre **Ferron CSV Input** para ver la ruta y el esquema. La variable
   `${Internal.Transformation.Filename.Directory}` apunta al directorio de la transformación.
4. Ejecuta la transformación o usa la vista previa del paso **Valid rows**. El paso de ejemplo
   es un Dummy y no guarda los registros en ningún destino.
5. En el registro busca `Ferron PARTIAL_SUCCESS`. Se leen 7 registros, se entregan 5 y se rechazan 2.
   La línea 7 tiene el nombre vacío y la 8 coincide con la regla `inactive`.

| Lote | ID de clientes entregados | Filas |
| --- | --- | ---: |
| chunk-1 | 1, 2 | 2 |
| chunk-2 | 3, 4 | 2 |
| chunk-3 | 5 | 1 |

## Configurar un archivo propio

Busca **Ferron CSV Input** en la categoría **Input** de Spoon. Coloca una sola copia
del paso al inicio de la transformación. Selecciona un archivo local.
Puedes usar variables de Pentaho en la ruta. Cada equipo que ejecute la transformación
debe tener instalado el plugin y acceso al archivo.

### Cargar columnas desde el CSV

1. Pulsa **Examinar** y selecciona el CSV. Elige **Separador** y ajusta
   **Con encabezados**. Puedes elegir coma, punto y coma, tabulador o barra
   vertical. Para otro separador ASCII usa `csvOptions.delimiter` en **JSON avanzado**.
2. Pulsa **Cargar columnas**. El mismo lector de Rust que usa la transformación
   lee una muestra de hasta 200 registros, limitada también por los bytes de
   un bloque. La muestra se lee en segundo plano sin ejecutar los pasos de salida.
3. Revisa **Columnas**. Haz clic en la celda `Tipo` o en `Formato`
   y elige un valor de la lista. Usa los controles inferiores para editar
   `Admite nulos` y `Clave primaria`. Para el archivo de clientes marca `Customer Id` como clave y revisa que
   `Subscription Date` tenga tipo `date` y formato `yyyy-MM-dd`.
4. **Vista previa** muestra hasta 20 registros originales, con un máximo de
   200 caracteres visibles por celda. El KTR guarda el esquema, sin los registros
   de la muestra. Pulsa **Aceptar** y guarda la transformación.

En un paso nuevo elige al menos una clave primaria. Puedes marcar varias
para una clave compuesta. Los nombres vienen del encabezado y son de solo
lectura en la tabla. Si el CSV no tiene encabezados se reutilizan los nombres
por posición o se proponen `column_1`, `column_2` y así sucesivamente.

**Long. máx.** muestra la mayor longitud observada en la muestra. No limita
el tamaño de los valores ni define la longitud de una columna de base de datos.
Revisa los tipos antes de ejecutar todo el archivo. Los teléfonos y los
enteros con ceros iniciales se conservan como texto. Las fechas con barras
pueden ser ambiguas. Selecciona el formato adecuado manualmente.
Para entregar un campo Date en Pentaho, el tipo `date` necesita un formato.

Al recargar, el paso conserva las propiedades de las columnas del mismo
nombre y las reglas. Solicita confirmación para quitar columnas ausentes
y cancela la actualización si falta un campo requerido por una regla.
**Cancelar** cierra el diálogo sin guardar cambios. Instala juntos el JAR
y el ejecutable de esta versión para habilitar la lectura de muestras.

### JSON avanzado

Edita el JSON o pulsa **Importar JSON** y elige un archivo como
[customers.json](example/customers.json). La configuración queda guardada en el KTR o
repositorio. Modificar después el archivo JSON externo no cambia la transformación.

- Usa `schema.columns` para declarar las columnas y `primaryKeys` para identificar los registros.
  Los nombres de salida siguen el orden de `propertyName`. Se requiere al menos una clave primaria.
- `chunkSize` admite un entero positivo y toma 800 por defecto. Un lote puede ser más pequeño
  por los límites de lectura, las acciones o los rechazos. Ferron agrupa las filas por acción.
  Usa `_ferron_source_line` para consultar la posición original.
- `csvOptions` controla la lectura. Para archivos delimitados por punto y coma usa
  `"csvOptions": {"delimiter": ";"}`. Las reglas se evalúan en orden.
- `REJECT` excluye la fila. `API` es la acción predeterminada. Las acciones `API`, `INSERT`,
  `UPDATE` y `UPSERT` son etiquetas para el flujo. El plugin no abre conexiones ni ejecuta
  mutaciones. Utiliza **Switch / case** sobre `_ferron_action` para elegir el destino.
- El paso procesa un lote a la vez y fuerza `concurrency` 1, `reportMode` metrics y
  `errorPolicy` FAIL_FAST. El [contrato de Ferron](../docs/protocol.md) describe los campos.

## Entrega de lotes

Cada llamada a `putRow` entrega una fila tipada al flujo normal de PDI. El cliente confirma el lote
al motor cuando todas sus filas han pasado por `putRow`. El identificador de lote se repite en las
filas del mismo grupo. Esto permite reconstruirlo con pasos posteriores, pero no garantiza
que Pentaho mantenga unido el grupo al distribuir filas entre copias. El tamaño de transacción
y las confirmaciones de la base de datos corresponden al paso de salida.

| Tipo en Ferron | Tipo en Pentaho |
| --- | --- |
| integer | Integer (Long) |
| float, Number | Number (Double) |
| BigNumber | BigNumber (BigDecimal) |
| boolean | Boolean |
| string | String |
| date sin `format` | String, como en las transformaciones anteriores |
| date con `format` | Date de Pentaho (`java.util.Date`) |
| json, vector | String con JSON serializado |

Los campos ausentes y los nulos JSON se entregan como valores nulos de PDI.
El paso añade cinco columnas reservadas al final del esquema.

| Campo | Uso |
| --- | --- |
| `_ferron_chunk_id` | Identificador dentro de la ejecución. Puede repetirse en otra ejecución. |
| `_ferron_sequence` | Número de lote, desde 1. |
| `_ferron_action` | Acción clasificada por Ferron. |
| `_ferron_source_line` | Primera línea del registro en el CSV, incluida la cabecera en la numeración. |
| `_ferron_rule_id` | Regla aplicada o nulo si se utilizó la acción predeterminada. |

## Integer y String

En **Columnas**, elige `integer` o `string` y abre la celda **Formato**.
Sin máscara se conserva el comportamiento anterior. Las reglas del motor
se aplican antes de estas conversiones, sobre el texto de entrada.

| Tipo | Máscara | Entrada | Salida |
| --- | --- | --- | --- |
| integer | `#,##0` | `1,234` | 1234 |
| integer | `0` | `42` | 42 |
| integer | `0000000000000` | `0000000000042` | 42 |
| integer | `#` | `-42` | -42 |
| integer | `###,###,###` | `1,234,567` | 1234567 |
| integer | `#######` | `1234567` | 1234567 |
| integer | `#####%` | `200%` | 2 |
| string | `0000000000000` | `42` | `0000000000042` |
| string | `#############` | `0012` | `0012` |
| string | `UPPER` | `Niño` | `NIÑO` |
| string | `LOWER` | `Niño` | `niño` |

Integer entrega un Long de 64 bits. Se rechazan los decimales, los desbordamientos
y los porcentajes con resultado fraccionario, como `25%`. Para estos últimos usa
Number o BigNumber. Si el CSV está separado por comas, escribe `"1,234"` con comillas.

En String los ceros rellenan por la izquierda hasta 13 caracteres. Los signos
`#` representan posiciones opcionales y conservan el texto original. Ninguna
de estas dos máscaras recorta valores largos ni rellena cadenas vacías.
UPPER y LOWER usan Locale.ROOT. La vista previa muestra la muestra original.

## Number y BigNumber

En **Columnas**, selecciona `Number` (Double) o `BigNumber` (BigDecimal) y elige
una máscara en **Formato**. El tipo anterior `float` sigue disponible como Number.
Usa BigNumber para importes que deban conservar la precisión decimal del CSV.

| Formato | Entrada | Valor numérico |
| --- | --- | --- |
| `#,##0.###` | `1,234.567` | 1234.567 |
| `0.00` | `12.30` | 12.30 |
| `0000000000000` | `0000000000042` | 42 |
| `#.#` | `1.2` | 1.2 |
| `#` | `42` | 42 |
| `###,###,###.#` | `123,456.7` | 123456.7 |
| `#######.###` | `123.456` | 123.456 |
| `#####.###%` | `12.5%` | 0.125 |
| `$#,##0.00;($#,##0.00)` | `($1,234.50)` | -1234.50 |

Si el CSV usa coma como separador, encierra los importes con comas entre comillas
dobles, por ejemplo `"($1,234.50)"`. La máscara de moneda se selecciona sin comillas.
En JSON avanzado usa `"dataType": "BigNumber", "format": "$#,##0.00;($#,##0.00)"`
dentro de la columna. Sin máscara, BigNumber acepta decimales simples con punto.

Las máscaras usan DecimalFormat con punto decimal, coma de miles y dólar.
Los dígitos de la máscara controlan la presentación. Al leer, Ferron conserva
los decimales adicionales y admite menos dígitos. Para conservar ceros iniciales
en identificadores usa `string`. Los valores incompletos, con texto sobrante
o miles mal agrupados generan `INVALID_NUMBER`. Las celdas vacías admiten
nulos según `nullable`. Las reglas del motor ven el texto del CSV antes de
la conversión de BigNumber y de los números con máscara.

## Fechas para Table Output

Para guardar una columna como fecha, añade `format` a su definición en **Ferron CSV Input**.
El formato debe coincidir con el texto del CSV. Por ejemplo, para `2022-03-22`:

```json
{
  "propertyName": "Subscription Date",
  "dataType": "date",
  "format": "yyyy-MM-dd",
  "nullable": false,
  "isPrimaryKey": false,
  "isGenerated": false,
  "updatable": true
}
```

En una transformación existente, edita únicamente esa columna en el JSON del paso.
Para el archivo de clientes de prueba también puedes importar [customers-date.json](../docs/customers-date.json).
Importar reemplaza la configuración completa. Si personalizaste otras columnas o reglas,
conserva tu JSON y agrega solo la propiedad `format`.

1. En **Select Values → Meta-data**, elimina la conversión de texto a fecha para esa columna.
   Si la misma fila cambiaba el nombre, conserva el renombrado en **Select & Alter**.
2. Comprueba en la vista previa que el campo llega como `Date`. En **Table Output** verifica
   el mapeo a una columna de fecha o de fecha y hora según corresponda.
3. Para conservar el comportamiento anterior, omite `format` y deja la conversión en Select Values.

| Formato admitido | Valor de entrada |
| --- | --- |
| `yyyy/MM/dd HH:mm:ss.SSS` | `2022/03/22 14:05:09.123` |
| `yyyy/MM/dd HH:mm:ss.SSS XXX` | `2022/03/22 14:05:09.123 -06:00` |
| `yyyy/MM/dd HH:mm:ss` | `2022/03/22 14:05:09` |
| `yyyy/MM/dd HH:mm:ss XXX` | `2022/03/22 14:05:09 -06:00` |
| `yyyyMMddHHmmss` | `20220322140509` |
| `yyyy/MM/dd` | `2022/03/22` |
| `yyyy-MM-dd` | `2022-03-22` |
| `yyyy-MM-dd HH:mm:ss` | `2022-03-22 14:05:09` |
| `yyyy-MM-dd HH:mm:ss XXX` | `2022-03-22 14:05:09 -06:00` |
| `yyyyMMdd` | `20220322` |
| `MM/dd/yyyy` | `03/22/2022` |
| `MM/dd/yyyy HH:mm:ss` | `03/22/2022 14:05:09` |
| `MM-dd-yyyy` | `03-22-2022` |
| `MM-dd-yyyy HH:mm:ss` | `03-22-2022 14:05:09` |
| `MM/dd/yy` | `03/22/22` |
| `MM-dd-yy` | `03-22-22` |
| `dd/MM/yyyy` | `22/03/2022` |
| `dd-MM-yyyy` | `22-03-2022` |
| `yyyy-MM-dd'T'HH:mm:ss.SSSXXX` | `2022-03-22T14:05:09.123-06:00` |
| `yyyy-MM-dd'T'HH:mm:ss.SSS'Z'` | `2022-03-22T14:05:09.123Z` |
| `yyyy-MM-dd'T'HH:mm:ss` | `2022-03-22T14:05:09` |

Selecciona el tipo `date` y el formato en la tabla. Para fechas compactas o ambiguas,
elige la máscara manualmente. `MM` indica mes, `mm` minutos y `SSS` milisegundos.
Los años con `yy` se interpretan entre 2000 y 2099. Sin zona se usa la zona de la JVM
y, si falta la hora, el inicio del día. `XXX` admite `Z` o un desplazamiento como
`-06:00`. El formato terminado en `'Z'` exige esa letra y Ferron lo interpreta como UTC.
Pentaho recibe el instante como `Date` y puede mostrarlo en su zona local.
Un formato desconocido o aplicado a otro tipo impide guardar la configuración en el diálogo.

El plugin convierte los valores después de que Rust clasifica las filas. Las reglas de Ferron
siguen comparando el texto original. Una celda vacía con `nullable: true` produce un nulo.
Una fecha imposible, una hora inválida o un separador incorrecto causan el rechazo de la fila
antes de entregarla. El registro muestra `INVALID_DATE`, línea, columna y formato para los primeros
100 rechazos de fecha. El contador de rechazos del paso suma los de Rust y los de fechas.
Si activas el modo estricto, cualquiera de estos rechazos hace fallar la transformación al final.

## Escritura en PostgreSQL

Los [ejemplos de carga](example/postgres/README.md) usan una tabla de
prueba, sin truncado, y el mismo esquema de clientes. Para usar pasos
estándar, abre [CustomersBatch.ktr](example/postgres/CustomersBatch.ktr).
Si necesitas una transacción por archivo, revisa
[CustomersBufferedCopy.ktr](example/postgres/CustomersBufferedCopy.ktr).
El [comparativo de escritura](PERFORMANCE.md#phase-16--postgresql-writes)
incluye Table Output, PostgreSQL Bulk Loader y COPY con búfer.

## Rechazos, errores y cancelación

El registro de ejecución incluye los totales y una muestra de diagnósticos con línea y motivo.
El modo metrics conserva hasta 100 entradas por colección. Los registros rechazados no se envían
al flujo normal. Esta primera versión no incluye una salida separada con las filas rechazadas.

Con la opción **Marcar la transformación como fallida si se rechazan filas** desactivada,
los rechazos de validación permiten terminar con las filas válidas. Si la activas, el paso falla
al recibir el reporte final. Un error fatal de lectura o de entrega falla la transformación
en ambos modos. Detener la transformación interrumpe el proceso local. Ninguno de estos
casos revierte filas ya entregadas. Antes de repetir una ejecución comprueba el destino.

## Si Spoon muestra «Unable to find class loader for plugin»

En PDI 8.3, que el paso aparezca en **Input** no garantiza que Spoon pueda abrir
el diálogo. La versión corregida usa el cargador que Pentaho registra para la
carpeta del plugin. La prueba `-TestDialog` solicita la clase mediante
`PluginRegistry.getClass`, como hace Spoon.

Si actualizas una instalación anterior, guarda tus transformaciones, cierra Spoon
y comprueba que solo haya una copia del plugin en `plugins/ferron-input`.
Respalda el JAR anterior fuera de `plugins` y usa el JAR del ZIP corregido.
Al volver a abrir Spoon, haz doble clic en **Ferron CSV Input**. Deben aparecer
la ruta del CSV y el editor de configuración. Las transformaciones existentes
conservan el mismo identificador de paso, `FerronInput`.

## Compilar e instalar en Windows x64

Desde la raíz del repositorio, con Rust, Maven, JDK 8 y una instalación de PDI 8.3:

```powershell
mvn -f java/pom.xml package
.\pentaho\build.ps1 -PdiHome 'C:\data-integration' -JdkHome 'C:\Program Files\Java\jdk1.8.0_202' -Test -TestDialog
```

El script busca Gson 2.13.2 en el repositorio Maven local. Puedes pasar otra ubicación
del mismo JAR con `-Gson`. La opción `-Test` ejecuta transformaciones aisladas, incluidas
pruebas negativas que producen errores esperados en el registro. `-TestDialog` también
prueba el diálogo SWT en una sesión gráfica. El script únicamente genera el paquete.

Extrae `target/pentaho/ferron-input.zip` dentro de `plugins` de PDI conservando la carpeta
`ferron-input`. El directorio debe contener `ferron-input.jar`, `ferron-worker.exe`,
`lib/gson.jar` y `LICENSE`. Reinicia Spoon. No copies dependencias a la carpeta global
`lib`. No se requiere Node.js, Python, JNI ni una instalación de Rust en el equipo de ejecución.

## Rendimiento

Consulta las [mediciones y los pasos para activar el perfil de tiempos](PERFORMANCE.md) del plugin y del motor Rust.

### Modo de transferencia

En **Ferron CSV Input → Rendimiento → Modo de transferencia** elige
una de las dos opciones. Pulsa **Aceptar** y guarda la transformación.

| Modo | Uso |
| --- | --- |
| Compatible (JSON) | Predeterminado para pasos nuevos y transformaciones anteriores. Recibe lotes JSON en el orden del esquema. |
| Alto rendimiento (FTB1) | Recibe lotes binarios y crea directamente las filas de Java. Conserva las fechas, reglas, rechazos y cinco campos de metadatos. |

El modo se guarda por paso en el KTR o repositorio. Si falta la etiqueta
`binary`, el paso usa JSON. Para volver a JSON selecciona **Compatible (JSON)**.
No es necesario editar el esquema ni volver a crear los enlaces. El JSON de
configuración y las confirmaciones de lote se usan en ambos modos.

Para probar con clientes, selecciona **Alto rendimiento (FTB1)**, usa 500 filas
por lote y activa **Lectura anticipada**. El registro muestra
`Ferron transport=FTB1 prefetch=true`. Para comprobar los datos antes de
escribir en la base de datos, conecta el paso a **Dummy** en una copia de la
transformación. La [comparación de la fase 14](PERFORMANCE.md#phase-14--packaged-plugin-and-native-csv-input)
incluye tiempos y memoria con los dos modos y CSV File Input.

FTB1 admite mensajes de hasta 64 MiB. Si aparece `Frame exceeds 64 MiB`,
reduce el lote. Si una sola fila supera el límite, usa JSON. Un error de
transporte detiene el paso sin reintentar en otro modo. Antes de repetir
una carga, revisa las filas que el destino ya haya confirmado.

### Rendimiento por paso

Instala juntos el JAR y el ejecutable del mismo ZIP. Reinicia Spoon después
de actualizar el plugin. Para configurar una transformación existente, abre
**Ferron CSV Input**, ajusta **Rendimiento**, pulsa **Aceptar** y guarda
la transformación. No hace falta modificar `Spoon.bat` ni `spoon.sh`.

| Control | Uso |
| --- | --- |
| Tamaño del lote (filas) | Entero positivo. El valor predeterminado es 800. |
| Activar lectura anticipada (Prefetch) | Usa un hilo adicional para leer el siguiente bloque mientras se procesa el actual. Conserva el orden habitual de entrega por acción y confirma un lote a la vez. |
| Activar estadísticas de rendimiento | Escribe una línea `Ferron profile` en el registro básico con filas, modo de lectura y tiempos en milisegundos. Actívalo al diagnosticar y desactívalo para medir velocidad sin instrumentación. |

Las casillas se guardan para cada paso en el KTR o repositorio. Al pulsar
**Aceptar** se guardan ambas selecciones, incluso si están desmarcadas.
**Cancelar** descarta los cambios. Una transformación anterior que aún no
tenga estas opciones conserva los valores globales de `FERRON_PREFETCH`
y `FERRON_PROFILE`. Sin configuración global, ambas opciones empiezan
desactivadas. Los valores guardados en el paso tienen prioridad.

El tamaño del lote se guarda en `chunkSize` del JSON. Al editar o importar
JSON, el campo muestra ese valor. Al salir del campo o aceptar un tamaño
nuevo, el diálogo actualiza el JSON y eleva `csvOptions.chunkSize` si el
límite de lectura resulta menor. Si editas el JSON directamente, se respeta
el menor de ambos límites. El lote de Ferron usa 800 filas por defecto y el lector CSV conserva su límite predeterminado de 1,000. Los valores explícitos se respetan.
Los límites de bytes, las acciones y los rechazos pueden reducir el lote real.

Cambiar el tamaño afecta a `_ferron_chunk_id` y `_ferron_sequence`. El
tamaño de commit de Table output se configura por separado. Las pruebas
de [tamaño de lote](PERFORMANCE.md#phase-6--batch-size-and-rust-ownership)
y [lectura anticipada](PERFORMANCE.md#phase-7--bounded-csv-prefetch) usaron
Dummy como destino.

### Memoria y recolección de basura

La [fase 15](PERFORMANCE.md#phase-15--memory-and-garbage-collection)
reduce las conversiones repetidas de fechas en ambos modos. FTB1 libera
las referencias a las filas entregadas y ajusta el búfer después de lotes
grandes. Estas mejoras se aplican al actualizar el plugin.

Para el archivo de clientes, empieza con 500 filas y lectura anticipada.
El script de pruebas acepta `-Memory` para medir asignaciones y recolecciones,
`-HeapMiB` para limitar la memoria del montículo de la JVM de prueba y
`-Binary` para medir FTB1 por separado. Los límites de 256 y 512 MiB
se probaron con salida Dummy. Conserva la configuración de Spoon y
dimensiona cada carga según sus pasos y datos.

### Diagnóstico detallado de Rust y Java

Instala el JAR y el ejecutable del mismo ZIP. En **Ferron CSV Input →
Rendimiento**, marca **Activar estadísticas de rendimiento** y ejecuta
la transformación con el nivel de registro básico. En **Logging** busca
las dos líneas al finalizar el paso.

- `Ferron profile` desglosa el tiempo de Java. `pipeReadMs` incluye la
  espera de los mensajes. `decodeMs` mide el resto de la recepción,
  incluida la decodificación de JSON o FTB1. Con FTB1 también incluye
  la construcción de las filas de Java.
- `Ferron Rust profile` muestra los tiempos del lector CSV y del motor.
  `nextWorkMs` incluye la obtención y preparación del lote.
  `releaseMs` mide cuánto tarda Rust en liberar el lote confirmado.

La lectura anticipada puede ejecutarse a la vez que el procesamiento
del lote anterior. Java también puede estar esperando mientras Rust
trabaja. Evita sumar los tiempos de ambos procesos. Consulta la
[guía de contadores y resultados](PERFORMANCE.md#phase-8--detailed-rust-and-java-timings).
Desmarca la casilla para desactivar ambos informes de diagnóstico.

### Optimización de memoria en la fase 9

El motor prepara los valores en el orden del esquema y evita copiar los
nombres de las columnas en cada fila del formato posicional. Instala el JAR
y el ejecutable del mismo ZIP. Se conserva la configuración de cada paso.
La [comparación de la fase 9](PERFORMANCE.md#phase-9--reducing-per-row-allocations)
incluye los tiempos y la memoria de Rust y Java con salida Dummy.

### Fase 10 de rendimiento

En la [prueba de MessagePack con lectura anticipada](PERFORMANCE.md#phase-10--messagepack-with-prefetch),
el prototipo que lee solo los campos necesarios para Pentaho alcanzó
202 102 filas/s de mediana con lotes de 500 y salida Dummy. El plugin
distribuido no usa MessagePack. La casilla de lectura anticipada conserva
su función y las transformaciones existentes no requieren cambios.

### Fase 11 de rendimiento

El [prototipo binario tipado](PERFORMANCE.md#phase-11--typed-binary-transport)
alcanzó una mediana de 212 157 filas/s con lotes de 500 y salida Dummy.
Rust envía los valores en el orden del esquema y omite los metadatos
que el paso descarta. La opción `-Typed` pertenece al script de pruebas.
Desde la fase 14 puedes seleccionar FTB1 en el paso de Spoon.

### Fase 12 de validación paralela

La [comparación con uno, dos y cuatro hilos](PERFORMANCE.md#phase-12--parallel-validation)
mantuvo la lectura anticipada y el transporte binario experimental.
Con lotes de 500 clientes y salida Dummy, un hilo obtuvo la mejor mediana
(235 349 filas/s). El motor conserva un hilo de validación por defecto.
La opción `-ValidationThreads` pertenece al script de pruebas. No requiere
cambios en Spoon, en el JSON ni en los archivos KTR.

### Fase 13 de entrega directa de filas

El [prototipo de filas directas](PERFORMANCE.md#phase-13--direct-java-rows)
convierte los valores simples del transporte binario a `Object[]` sin crear
objetos Gson para cada celda. En cuatro rondas con salida Dummy, la mediana
fue de 249 703 filas/s frente a 244 379 con Gson. La opción `-DirectRows`
solo se aplica al banco de pruebas. En Spoon usa el selector del paso.
