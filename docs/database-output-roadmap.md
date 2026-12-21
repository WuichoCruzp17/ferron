# Ferron Database Output · Fases 22 a 24

**Estado** - Fases 22.1 a 22.13 completadas. 22.14 en pruebas locales. 22.15 y 22.16 validadas con H2. 22.17 parcial (Windows y Pan en Ubuntu WSL). 22.18, 23.1, 23.2, 23.2.1, 23.2.2, 23.2.3, 23.2.4, 23.3, 23.4, 23.5, 23.6, 23.7, 23.8, 23.9 y 23.10 probadas en Windows con H2. 23.11, 23.12 y 23.13 probadas en Windows con PostgreSQL 17. 23.14 probada en Windows con H2. 23.15, 23.16, 23.17 y 23.18 probadas en Windows con PostgreSQL 17. 23.19 probada en Windows con H2. 23.20, 23.21 y 23.22 probadas en Windows con PostgreSQL 17.

El objetivo es escribir filas de cualquier paso de Pentaho Data Integration (PDI) mediante una conexión configurada en Kettle. Una aplicación Java también podrá usar el motor de escritura sin instalar Pentaho. El primer caso será INSERT por lotes con JDBC. La compatibilidad con cada combinación de controlador, motor y plataforma se publicará después de probarla.

## Fase 22.1 completada · Núcleo Java

El [proyecto Maven](../java/database/pom.xml) compila el módulo [core](../java/database/core/pom.xml) de forma independiente. Desde la raíz del repositorio, con Maven 3.9 y JDK 8 o posterior, ejecutar `mvn -f java/database/pom.xml verify`. Después de descargar las dependencias de prueba y los complementos de Maven, se puede repetir con `mvn -o -f java/database/pom.xml verify`.

El contrato inicial procesa un lote de INSERT por llamada. El llamador decide el tamaño del lote y entrega una lista de filas `Object[]`. Cada columna mapea un índice de origen desde cero a un nombre de destino. El ejecutor proyecta las filas en el orden del mapeo y conserva los valores nulos. Las referencias de las celdas se comparten en modo de solo lectura durante la llamada.

```java
// Dentro de un método que recibe la estrategia, las filas y la señal de cancelación.
WritePlan plan = new WritePlan("public", "customers", Arrays.asList(
    new WritePlan.Column(0, "source_index"),
    new WritePlan.Column(1, "customer_id")
), WritePlan.Transaction.WRITER_MANAGED);
WriteResult result = new WriteExecutor(strategy).execute(plan, rows, cancelled);
```

La estrategia declara su compatibilidad mediante `supports(plan)`. Si una fila carece de una columna requerida, el ejecutor rechaza todo el lote antes de llamar a `write`. Las estrategias deben comprobar la cancelación durante el envío y antes del commit.

| Estado en WriteResult | Significado |
| --- | --- |
| `committed` | La escritura quedó confirmada. En un lote exitoso con WRITER_MANAGED incluye todas las filas. |
| `pending` | La transacción sigue abierta. En un lote exitoso con CALLER_MANAGED el llamador decide si confirma o revierte. |
| `rolledBack` | Se confirmó la reversión. |
| `unknown` | El adaptador no pudo determinar el resultado. Conciliar con el destino antes de reintentar. |
| `unsent` | La fila nunca se envió al destino. |

Cada fila se cuenta una sola vez. `WriteFailure` expone la causa, el motivo y los conteos parciales. Ante conteos inconsistentes, el ejecutor marca todo el lote como desconocido y evita reenviarlo.

La [suite de contrato](../java/database/core/src/test/java/ferron/database/core/WriteExecutorTest.java) usa una estrategia simulada. Se verificaron 10 casos en Windows con Java 8. La integración con PDI y la validación en Linux y macOS siguen pendientes.

## Fase 22.2 completada · INSERT por lotes JDBC

El [adaptador JDBC](../java/database/jdbc/src/main/java/ferron/database/jdbc/JdbcBatchWriter.java) recibe una conexión abierta de uso exclusivo durante la llamada. La aplicación conserva la responsabilidad de cerrarla o devolverla al pool. Los tipos de `java.sql.Types` siguen el orden de las columnas de destino. El controlador proporciona los delimitadores de identificadores. Usar los nombres reales de esquema, tabla y columnas respetando mayúsculas y minúsculas. Los valores se envían como parámetros.

```java
// Dentro de un método que recibe Connection connection y List<Object[]> rows.
WritePlan plan = new WritePlan("public", "customers", Arrays.asList(
    new WritePlan.Column(0, "source_index"),
    new WritePlan.Column(1, "customer_id"),
    new WritePlan.Column(2, "subscription_date")
), WritePlan.Transaction.WRITER_MANAGED);
JdbcBatchWriter writer = new JdbcBatchWriter(
    connection, 500, Types.BIGINT, Types.VARCHAR, Types.DATE);
AtomicBoolean stop = new AtomicBoolean();
WriteResult result = new WriteExecutor(writer).execute(plan, rows, stop::get);
```

En este ejemplo, 1.200 filas producen tres envíos JDBC de 500, 500 y 200 filas y un único commit. El tamaño del envío es independiente del lote del lector. El ejecutor proyecta en memoria todas las filas de la llamada. Para archivos grandes, entregar listas acotadas. Las llamadas anteriores ya confirmadas no participan en un rollback posterior.

| Modo | autoCommit al entrar | Al terminar |
| --- | --- | --- |
| WRITER_MANAGED | true | Ferron abre una transacción, confirma o intenta revertir y restaura el estado después de una confirmación o reversión exitosa. |
| CALLER_MANAGED | false | El llamador decide el commit o rollback. Los envíos aceptados permanecen pendientes. |

Si falta soporte JDBC para lotes o transacciones, o el modo de conexión es incompatible, se rechaza la escritura antes del envío. El indicador de cancelación se consulta entre filas, antes de cada envío y antes de confirmar. Una llamada JDBC bloqueada debe regresar antes de que se pueda observar la cancelación.

Ante un error, consultar `WriteFailure.result`. Un fallo al confirmar deja resultados desconocidos aunque después se intente revertir. Si la restauración falla después del commit, las filas siguen confirmadas. Descartar conexiones con estado incierto y reconciliar el destino antes de reintentar. La atomicidad requiere tablas transaccionales.

La [suite JDBC](../java/database/jdbc/src/test/java/ferron/database/jdbc/JdbcBatchWriterTest.java) usa H2 en memoria y fallos simulados del controlador. Se verificaron 13 casos JDBC y 10 del núcleo en Windows con Java 8. H2 y JUnit se usan solo en pruebas. Queda pendiente validar otros controladores.

## Fase 22.3 completada · Conexiones de Pentaho

`ConnectionResolver` expande las variables del nombre y busca la conexión primero en la transformación y después en el repositorio. Para una conexión de archivo se usa el nombre registrado en Kettle. Pentaho proporciona las opciones de conexión y el controlador JDBC. El adaptador no almacena credenciales.

`PdiWriteSession` se usa con `try-with-resources`. En una conexión individual, Ferron gestiona la transacción y libera la conexión al cerrar la sesión. En una transformación con conexiones únicas compartidas, Pentaho conserva la conexión y decide si confirma o revierte. Después de un fallo de escritura se debe descartar la sesión.

### Reproducir la verificación

Configurar `JAVA_HOME` con el JDK y `PDI_HOME` con la carpeta de Pentaho que contiene `lib`. Desde la raíz del proyecto ejecutar

```sh
mvn -f java/database/pom.xml verify
python scripts/pdi/test_output.py
```

La [prueba de integración](../pentaho/ferron-output/src/test/java/ferron/pentaho/output/PdiWriteSessionTest.java) se ejecutó en Windows con Java 8, Pentaho 8.3, H2 en memoria y un repositorio temporal de archivos. Cubre variables, conexiones de transformación y repositorio, controlador ausente, escritura fallida, cierre de recursos y confirmación y reversión por Pentaho. Queda pendiente verificar Linux, macOS, JNDI, pools y SSL.

## Fase 22.4 completada · Ferron Database Output

El paso de salida acepta filas de CSV File Input, Ferron CSV Input y otros pasos de PDI. Ejecuta INSERT por lotes. Utiliza el controlador JDBC de Pentaho. El plugin de entrada solo es necesario si la transformación lo utiliza.

### Compilación e instalación

Con el JDK, PDI y los módulos Maven de la fase anterior, ejecutar `python scripts/pdi/test_output.py`. Si SWT está en otra ruta, definir `SWT_JAR` con la ubicación de `swt.jar`. El script genera `target/pdi-output/ferron-output.zip`. Con Spoon cerrado, extraer el ZIP en `plugins` de PDI de modo que exista `plugins/ferron-output/ferron-output.jar` junto a su carpeta `lib`. Reiniciar Spoon.

### Configurar el paso

1. Conectar la entrada a **Output → Ferron Database Output**. Es un destino final.
2. Seleccionar una conexión, crearla o editarla con los controles de Spoon. **Test** comprueba la conexión. La cuenta necesita permisos SELECT e INSERT porque Ferron consulta los tipos JDBC con una consulta de cero filas.
3. Escribir los nombres exactos de esquema y tabla o usar **Schemas** y **Tables**. El esquema vacío usa el predeterminado de la conexión.
4. Elegir **Get fields** para reconstruir el mapeo. Esta acción reemplaza las asignaciones anteriores. Revisar las coincidencias por nombre, seleccionar un campo de entrada para cada columna y dejar en blanco las columnas que deba generar la base.
5. Ajustar **Batch size** (800 por defecto, independiente del lote de entrada), pulsar **OK** y guardar el KTR. Al cambiar de tabla, volver a obtener los campos.

Cada lote confirmado en una conexión individual permanece guardado si falla un lote posterior. Revisar el destino antes de reintentar para evitar duplicados. En conexiones compartidas decide Pentaho. El contador Output mide filas entregadas al controlador y puede preceder a la confirmación compartida.

### Verificación

Ejecutar `python scripts/pdi/test_output.py --integration --ui` con Ferron Input instalado y un escritorio disponible. Omitir `--ui` para ejecutar sin interfaz. El script copia los plugins a un directorio temporal y usa H2 en memoria. En Windows, Java 8 y PDI 8.3 se verificaron la carga del diálogo SWT, la obtención y edición de campos y la reapertura de la transformación con ambos lectores. Cada lector produjo tres filas con lotes de dos, incluida una cadena con una coma. Quedan pendientes la validación en Linux y macOS y las pruebas con controladores externos.

### Truncate table

La casilla **Truncate table** viene desactivada. Al guardarla marcada, cada ejecución con datos vacía toda la tabla antes de escribir el primer lote. No elimina duplicados dentro del archivo. Con entrada vacía no se ejecuta TRUNCATE. Se requiere una sola copia local sin particiones y fuera de la vista previa.

En PostgreSQL se requiere permiso TRUNCATE. No se solicita CASCADE ni reinicio de secuencias. El vaciado comparte la primera transacción de escritura. Con COPY continuo e intervalo 0, un fallo antes de confirmar revierte también el vaciado. Con confirmaciones parciales, los cambios ya confirmados permanecen. Otros motores pueden confirmar TRUNCATE inmediatamente o no admitirlo.

## Fase 22.5 completada · Detección de capacidades

En **Ferron Database Output → Write mode**, elegir el método de INSERT. Los pasos nuevos usan AUTO. Las transformaciones y entradas de repositorio sin `ferron_write_mode` conservan BATCH. El registro indica el método solicitado y el elegido, por ejemplo `Ferron INSERT requested=AUTO selected=BATCH`.

| Modo | Comportamiento |
|---|---|
| AUTO | Busca un adaptador BULK compatible, después BATCH si el controlador declara soporte y finalmente JDBC individual. |
| JDBC | Ejecuta un INSERT preparado por fila. El tamaño del lote sigue delimitando la transacción individual de Ferron. |
| BATCH | Exige soporte de lotes JDBC y utiliza executeBatch. |
| BULK | Exige un adaptador compatible. El paquete de la fase 22.5 aún no incluye adaptadores nativos. |

Cada copia del paso decide al recibir la primera fila, antes del primer INSERT. Todos los modos requieren soporte transaccional y un estado de autoCommit compatible. Un error durante el envío o la confirmación detiene la escritura. No hay reintento automático ni cambio de método. Ante un resultado incierto, reconciliar el destino antes de repetir la carga.

Los adaptadores implementan `WriteSelection.BulkProvider` y se registran mediante `ServiceLoader` en `META-INF/services/ferron.database.jdbc.WriteSelection$BulkProvider`. La selección comprueba la API directamente o mediante `isWrapperFor` y `unwrap`. El proveedor debe evaluar el mapeo, tipos y transacción sin enviar datos ni cerrar la conexión. Una incompatibilidad debe devolver null. Un error de conexión interrumpe la selección.

### Evidencia

Pasaron 28 pruebas Maven (10 del núcleo, 13 del escritor y 5 de selección). Las [pruebas de selección](../java/database/jdbc/src/test/java/ferron/database/jdbc/WriteSelectionTest.java) simulan el pool y la API nativa. Tras perder la confirmación de un commit real en H2 se verificaron un intento y una fila. En Windows con Java 8, PDI 8.3 y H2, CSV nativo usó AUTO → BATCH y Ferron Input usó JDBC seleccionado en SWT. Ambos escribieron tres filas. Para repetir, usar los comandos de la fase 22.4 tras reconstruir los módulos Maven. Quedan pendientes los proveedores y pools reales.

## Fase 22.5.1 completada · Java y Rust para preparar CSV

Para la fase 22.6 se recomienda empezar con Java directo. El paso recibe valores en la JVM y JDBC consumirá el resultado en esa misma JVM. En esta prueba, preparar y transferir los lotes a un proceso Rust persistente costó más que serializarlos en Java. La decisión se limita a este diseño de salida.

### Resultados

Medianas en milisegundos por 240 000 filas. Cada perfil utiliza 12 columnas y 300 lotes de 800. [Mediciones individuales en nanosegundos](benchmark/output-java-rust-22-5-1.csv).

| Ruta | Texto simple | Texto complejo | Entrada y trabajo medido |
|---|---:|---:|---|
| java_direct | 90.80 | 245.11 | Cadenas Java a CSV UTF-8 en la JVM |
| rust_full | 371.83 | 338.59 | Cadenas Java, empaquetado, envío, CSV en Rust y retorno a Java |
| java_encoded | 26.70 | 42.48 | Trama UTF-8 ya disponible a CSV en Java |
| rust_pipe | 64.21 | 90.54 | Misma trama ya disponible, ida y vuelta con CSV en Rust |
| Solo serialización en Rust dentro de rust_pipe | 34.80 | 60.65 | Cronómetro interno del proceso, excluye lectura y devolución |

En las dos primeras rutas, Java directo procesó 2 643 060 y 979 141 filas/s frente a 645 453 y 708 812 con el proceso externo. La tasa se calcula como filas × 1 000 000 000 / mediana de total_ns. El tiempo fuera del serializador de rust_pipe fue 29.42 y 29.81 ms, calculado como mediana de total_ns menos rust_ns por repetición. Incluye coordinación, copias y E/S. Con empaquetado incluido, rust_full varió de 260.8 a 381.8 ms para texto simple. Los resultados dependen de las implementaciones, especialmente del empaquetado y del escape de comillas.

### Reproducción y alcance

Ejecutar `python scripts/pdi/output-bench/run.py` con JAVA_HOME apuntando al JDK y rustc en PATH. El resultado queda en `target/output-bench/results.csv`. Se usó Windows, Java 8u202 con heap fijo de 512 MiB y Rust 1.100.0 con optimización -O. Por perfil se descartaron dos rondas de calentamiento y se midieron ocho rotando el orden. Se reutilizan 16 lotes sintéticos por perfil. La generación y el arranque quedan fuera del cronómetro. El perfil complejo incluye Unicode, comillas, comas, saltos de línea, nulos y cadenas vacías. Antes de medir, se compara byte a byte la salida de los 16 lotes por perfil.

La trama experimental usa longitudes de 32 bits en orden de red y -1 para nulos. Se encierra entre comillas cada campo no nulo y se duplican las comillas internas. Java directo recorre las comillas sin crear cadenas de reemplazo. La prueba excluye Spoon, conversión de tipos JDBC, red y escritura en base de datos. No evalúa JNI, FTB1 ni procesamiento concurrente. La fase 22.6 medirá COPY con PostgreSQL.

## Fase 22.6 completada · PostgreSQL COPY

El [adaptador](../java/database/adapters/postgresql) se descubre con ServiceLoader y usa la API de pgJDBC instalada en Pentaho. AUTO elige BULK cuando encuentra la API y los tipos de destino admitidos (texto, enteros, NUMERIC, DECIMAL, DATE y BOOLEAN JDBC). Para otros tipos continúa con la selección JDBC. BULK exige compatibilidad. La detección no comprueba permisos, reglas, políticas de fila ni rendimiento. Para destinos con restricciones de COPY o conversiones específicas del controlador, seleccionar BATCH explícitamente.

En [CustomersFerronOutput.ktr](../pentaho/example/postgres/CustomersFerronOutput.ktr) se usa AUTO para mostrar COPY FROM STDIN. Se genera CSV UTF-8 en memoria por lote, con campos no nulos entre comillas y nulos sin comillas. Una conexión individual confirma cada lote. Una conexión compartida conserva el control transaccional de PDI. Al fallar una carga se detiene la escritura sin reintento. Los lotes ya confirmados permanecen guardados.

En la fase 22.6, antes de incorporar COPY continuo, se recomendaba **BATCH**, tamaño de escritura **10 000** y la opción de conexión **reWriteBatchedInserts=true**. Con dos millones de filas, las medianas fueron 35.029 s en Ferron BATCH, 35.826 s en Table Output y 97.922 s en Ferron COPY. La diferencia entre los dos métodos JDBC es pequeña frente a la variación entre rondas. Ver [mediciones y reproducción](../pentaho/PERFORMANCE.md#phase-226---ferron-database-output).

## Fase 22.6.1 completada · COPY continuo

En Spoon, seleccionar BULK, una conexión PostgreSQL individual, **Batch size** 10000 y **Stream commit (rows)** según el alcance de la reversión. AUTO también sirve si elige un adaptador compatible. Con un intervalo explícito, una estrategia incompatible o conexión compartida falla antes de escribir. Para JDBC, BATCH y transacciones compartidas dejar el intervalo vacío.

| Stream commit (rows) | Comportamiento |
|---|---|
| Vacío o ausente | Conserva el comportamiento anterior. COPY termina al entregar cada lote. |
| 0 | Abre un COPY por copia del paso y confirma al finalizar correctamente. Un fallo antes de confirmar revierte la carga de esa copia. |
| Entero positivo | Confirma cada N filas y el resto al final, incluso cuando el intervalo no coincide con el tamaño de lote. Los intervalos confirmados se conservan tras un error posterior. |

El campo se guarda como `ferron_stream_commit`. Se reutilizan un búfer de 256 KiB y un codificador UTF-8. Se comprueba el recuento de PostgreSQL antes de confirmar. El paso informa filas confirmadas al terminar cada entrega. Con intervalo 0 puede mostrar Output en cero hasta el final. Una cancelación debe esperar a que regrese la llamada JDBC en curso. Ante un error al confirmar, verificar el destino antes de repetir. No hay reintento automático.

Para el archivo de clientes se recomienda 0 si la carga debe confirmarse completa o 100000 si se necesitan confirmaciones parciales. Los [resultados y perfiles](../pentaho/PERFORMANCE.md#phase-2261---continuous-postgresql-copy) corresponden al [ejemplo de Spoon](../pentaho/example/postgres/CustomersContinuousCopy.ktr) con AUTO en las mediciones y BULK explícito en el ejemplo. La instalación y los KTR anteriores mantienen sus valores hasta que se cambien.

## Fase 22.6.2 · Ajuste del búfer de COPY

En Ferron Database Output, seleccionar BULK y configurar **Stream commit (rows)** con 0 para una transacción o con un intervalo positivo. **Stream buffer (KiB)** permite elegir 256, 512, 1024, 2048 o 4096. Este valor controla los bytes de cada envío en COPY continuo. El tamaño de lote y la frecuencia de confirmación se configuran por separado. Con el intervalo vacío o en JDBC y BATCH el búfer de streaming no se utiliza.

Se conserva el valor de 256 KiB para pasos nuevos y transformaciones sin `ferron_stream_buffer_kib`. Para probar con clientes, empezar por 2048 KiB y comparar varias ejecuciones con 256 en el mismo entorno. Ver [resultados y perfil del servidor](../pentaho/PERFORMANCE.md#phase-2262---postgresql-copy-buffer-sweep). El muestreo de PostgreSQL solo se activa en el banco de pruebas. No se requieren permisos de monitoreo adicionales en Spoon.

## Fase 22.6.3 · COPY binario y doble búfer

Para probar en Spoon con PostgreSQL, usa una conexión dedicada, selecciona **BULK**, escribe **0** en **Stream commit (rows)** y elige **2048** en **Stream buffer (KiB)**. El cero agrupa toda la carga en una transacción. Con un intervalo positivo, los bloques ya confirmados permanecen si falla un bloque posterior.

- **Binary COPY** cambia el formato de salida a PostgreSQL. Es independiente del transporte FTB1 de Ferron CSV Input. Admite destinos JDBC CHAR, VARCHAR, LONGVARCHAR, SMALLINT, INTEGER, BIGINT, DATE y BOOLEAN. Usa fechas ISO o valores de fecha de Java y booleanos true o false. Si el controlador informa BIT, el tipo queda fuera de esta lista. Para NUMERIC y DECIMAL deja la casilla desactivada y usa COPY en CSV.
- **Double buffer** funciona con ambos formatos. Mientras un hilo envía un bloque, otro prepara el siguiente. Con 2048 KiB se reservan 4 MiB por copia del paso para los dos bloques, además de la memoria de codificación y las filas. El paso espera el envío pendiente antes de confirmar o cancelar.

Ambas opciones vienen desactivadas y se guardan como `ferron_binary_copy` y `ferron_double_buffer`. Requieren un intervalo de streaming explícito. La opción **Truncate table** sigue siendo independiente. Consulta los [resultados de las cuatro configuraciones](../pentaho/PERFORMANCE.md#phase-2263---binary-copy-and-double-buffering).

## Fase 22.7 · Conexiones de Spoon

En **Ferron Database Output**, selecciona la conexión en **Connection**. Si solo hay una, se selecciona automáticamente. Si hay varias, el paso conserva la selección guardada o espera a que elijas una. **New**, **Edit** y **Wizard** pertenecen al selector nativo de PDI. El controlador JDBC se instala en Pentaho una sola vez. Los cambios en una conexión compartida pueden afectar a otros pasos.

Pulsa **Test** para abrir y cerrar la conexión sin escribir filas. El resultado aparece debajo del selector. Después elige el esquema y la tabla y pulsa **Get fields**. La prueba de conexión por sí sola no verifica permisos de INSERT. El paso guarda la referencia por nombre. PDI administra la definición y las credenciales de la conexión.

La [prueba SWT](../pentaho/ferron-output/src/test/java/ferron/pentaho/output/OutputIntegrationTest.java) compara la lista y la selección con Table Output en la misma transformación, con una conexión, dos sin selección y dos con selección previa. También prueba Cancel, Test, lectura de campos, cambio de conexión, reapertura del KTR e inserción con H2. Entorno verificado en Windows, Java 8 y PDI 8.3. La creación y edición interactivas en los diálogos propios de PDI quedan para comprobación manual.

## Fase 22.8 · Dialectos JDBC

En Ferron Database Output, pulsa **Browse** junto a **Schema / catalog**. El paso consulta las capacidades de escritura que declara el controlador JDBC y carga la lista mediante Pentaho. Si admite esquemas, el campo selecciona el esquema dentro del catálogo de la conexión. Si admite únicamente catálogos, selecciona el catálogo. Si no admite ninguno, deja el campo vacío. Un valor explícito incompatible detiene la carga. Los KTR conservan el campo de esquema existente.

Pulsa **Tables** y después **Get fields**. Introduce los nombres de tabla y columna tal como aparecen en la base, sin añadir comillas ni concatenar el esquema. Con el campo vacío, el SQL usa el destino predeterminado de la conexión. Para tablas homónimas conviene elegir el esquema explícitamente. Los controladores antiguos pueden listar varios esquemas si no identifican el activo.

La consulta de columnas, INSERT JDBC y el nombre de tabla para TRUNCATE comparten las reglas de delimitación de [JdbcDialect](../java/database/jdbc/src/main/java/ferron/database/jdbc/JdbcDialect.java). La compatibilidad de TRUNCATE y sus efectos sobre la transacción dependen del motor. La consulta de tipos requiere SELECT aunque el usuario ya tenga INSERT. Ferron no cambia permisos ni descarta un calificador no admitido.

Se verificaron en H2 y PDI 8.3 sobre Windows la navegación en Spoon, los esquemas con guion bajo, los nombres reservados y la denegación de SELECT. Las [pruebas de metadatos simulados](../java/database/jdbc/src/test/java/ferron/database/jdbc/JdbcDialectTest.java) cubren catálogos antes y después de la tabla, delimitadores y motores sin esquema. La certificación por controlador real queda para la fase 22.11.

## Fase 22.9 · Conversión de tipos en JDBC y BATCH

Ferron decodifica los campos de entrada de PDI antes de acumular el lote. Para las parejas compatibles, [PdiParameterBinder](../pentaho/ferron-output/src/main/java/ferron/pentaho/output/PdiParameterBinder.java) usa la definición de la conexión y el método `ValueMetaInterface.setPreparedStatementValue` de Pentaho. Se clonan los metadatos una vez por campo para tratar los datos ya decodificados como almacenamiento normal. El módulo JDBC permanece independiente de PDI.

| Entrada PDI | Destino JDBC con conversión de Pentaho |
|---|---|
| String | CHAR, VARCHAR, LONGVARCHAR |
| Integer | TINYINT, SMALLINT, INTEGER, BIGINT |
| Number | REAL, FLOAT, DOUBLE |
| BigNumber | DECIMAL, NUMERIC |
| Date | DATE, TIMESTAMP |
| Timestamp | TIMESTAMP |
| Boolean | BIT, BOOLEAN, CHAR, VARCHAR |
| Binary | BINARY, VARBINARY, LONGVARBINARY |

Los nulos explícitos usan el tipo SQL del destino. Para las demás combinaciones, por ejemplo String a INTEGER, se mantiene la conversión JDBC por columna. Los modos COPY conservan sus codificadores. No se necesitan cambios en los KTR. Para conservar importes exactos usa BigNumber y define una precisión y escala suficientes en el destino.

La [comparación de integración](../pentaho/ferron-output/src/test/java/ferron/pentaho/output/OutputTypeParityTest.java) ejecutó Table Output y Ferron con H2, PDI 8.3 y Java 8 en Windows, con y sin lotes. Se compararon las nueve columnas de tres filas por modo, incluidas cadenas vacías, Unicode, nulos, enteros mayores que 2^53, DECIMAL(30,9), fecha bisiesta, TIMESTAMP(9), booleanos y bytes. La prueba de reversión cubre un fallo de conversión tras enviar un lote dentro de la misma transacción. La precisión final depende del tipo y del controlador de destino. Las pruebas no cubren todas las parejas de la tabla ni certifican otros motores.

## Fase 22.10 · Selección automática y vista previa

Selecciona una conexión dedicada, una tabla y al menos una columna con **Get fields**. Deja **Write mode** en **AUTO** y **Stream commit (rows)** vacío para permitir las tres estrategias. Pulsa **Check mode** para consultar el modo previsto. Usa la conexión de Spoon y lee los tipos del destino mediante SELECT. No ejecuta INSERT ni TRUNCATE aunque esté marcada la opción de vaciar la tabla. Con una transacción compartida, consulta el registro durante la ejecución.

| Motivo en la vista previa y en el registro | Decisión |
|---|---|
| BULK_AVAILABLE | Hay un adaptador compatible con la conexión, los tipos mapeados y las opciones requeridas. |
| DRIVER_BATCH | El controlador permite lotes y no se seleccionó BULK. |
| INDIVIDUAL_ONLY | Sin BULK ni soporte de lotes confirmado, se usa JDBC individual. |
| EXPLICIT | Se respeta el modo solicitado. Si no está disponible, se detiene el paso. |

La vista previa comprueba la estrategia. El intervalo, la codificación binaria, los permisos de escritura y los valores se validan al configurar o ejecutar la carga. Un intervalo explícito, incluido 0, requiere BULK continuo y una conexión dedicada para conservar la frecuencia de confirmación. Cada copia vuelve a seleccionar al recibir la primera fila. Un fallo de conexión, envío o confirmación no se resuelve cambiando de modo ni reenviando filas.

En Windows con PDI 8.3 y Java 8 se verificaron en H2 la vista previa AUTO a BATCH y JDBC explícito con Truncate marcado, sin modificar las tres filas existentes. En PostgreSQL 17 aislado, nueve cargas de cinco filas con COPY continuo, COPY por intervalos y BATCH produjeron la misma huella. Tras una clave duplicada o una fecha inválida, la reversión conservó la fila de control. Las [pruebas de selección](../java/database/jdbc/src/test/java/ferron/database/jdbc/WriteSelectionTest.java) simulan controladores antiguos, funciones no disponibles, pérdida de conexión y confirmación incierta.

## Fase 22.11 · Compatibilidad multimotor

Se probaron siete motores con Java 8 y PDI 8.3 en Windows. El [informe por controlador](benchmark/phase22-11-output.csv) registra nueve casos. Cada caso usa una conexión Generic JDBC de Pentaho, la misma definición para los dos pasos y una tabla de prueba. Se comprobaron los campos con PDI y Ferron, la inserción de dos filas y la reversión de un lote que empieza con una fila válida y termina con una clave duplicada. Se verificó el contenido tras cada ejecución, incluidos acentos, apóstrofos, nulos e importe 12345.67. El intervalo de confirmación fue 10.

| Motor | Controlador | AUTO en Ferron | Resultado |
|---|---|---|---|
| PostgreSQL 17.11 | 42.2.5 | BULK | Ambos pasos pasaron. Se activó el entrecomillado de nombres para las columnas en mayúsculas. |
| MySQL 8.2.0 | Connector/J 8.4.0 | BATCH | Ambos pasaron. |
| MariaDB 11.4.5 | Connector/J 3.3.3 | BATCH | Ambos pasaron. |
| H2 1.2.131 | 1.2.131 | BATCH | Ambos pasaron. |
| HSQLDB 2.3.2 | 2.3.2 | BATCH | Ambos pasaron. |
| Derby 10.14.2.0 | 10.14.2.0 | BATCH | Ambos pasaron. |
| SQLite 3.7.2 | SQLite JDBC 3.7.2 | BATCH | Ferron pasó. En Table Output falló setBigDecimal y no se probó la reversión con decimal. Ambos pasaron con el importe como texto. |
| SQLite 3.42.0 | SQLite JDBC 3.42.0.0 | BATCH | Ambos pasaron con decimal. |

El resultado de SQLite se comprobó leyendo el importe como texto y comparando su valor numérico. No garantiza precisión arbitraria. La matriz no cubre todas las configuraciones de conexión de Spoon, TLS de producción, tipos, rendimiento o modos de escritura. SQL Server se evalúa por separado en la fase 22.13. Oracle queda pendiente.

### Repetir la matriz

Compila el ZIP de salida con las pruebas de integración e indica JAVA_HOME y PDI_HOME. El [ejecutor](../scripts/pdi/output_matrix.py) utiliza el ZIP de target/pdi-output y los controladores de PDI. Las pruebas embebidas usan memoria o un archivo temporal. Para las pruebas de servidor, PG_BIN y MYSQL_BIN pueden apuntar a las carpetas bin de PostgreSQL 17 y MySQL 8.2. El ejecutor crea instancias locales desechables en puertos dinámicos. No acepta conexiones externas.

Para repetir todos los casos, coloca mysql-connector-j-8.4.0.jar, mariadb-java-client-3.3.3.jar y sqlite-jdbc-3.42.0.0.jar en target y extrae la distribución portátil de MariaDB en target/mariadb-11.4.5-winx64. Estos archivos son exclusivos del banco de pruebas. Puedes indicar solo los motores disponibles.

```powershell
py -3.12 -B scripts/pdi/output_matrix.py h2 hsqldb derby sqlite sqlite-text sqlite-modern postgres mysql mariadb
```

Consulta target/output-matrix.csv y los registros target/matrix-*.log. La prueba genera errores esperados de clave duplicada. Una reversión correcta conserva las dos filas iniciales. El ejecutor identifica por separado la limitación conocida de SQLite 3.7.2. El [código de comparación](../pentaho/ferron-output/src/test/java/ferron/pentaho/output/OutputMatrixTest.java) vive en la carpeta de pruebas.

## Fase 22.12 · Carga local en MySQL y MariaDB

En **Ferron Database Output**, usa la conexión habitual de Pentaho, selecciona **AUTO**, deja **Stream commit (rows)** vacío y consulta **Check mode**. Se usa un comando LOAD DATA LOCAL INFILE por lote. El adaptador entrega un flujo UTF-8 desde memoria al controlador, sin crear archivos de datos ni aceptar una ruta del usuario. Los controladores siguen siendo responsabilidad de la instalación de PDI.

| Requisito para BULK | MySQL | MariaDB |
|---|---|---|
| Controlador probado | Connector/J 8.4.0 | Connector/J 3.3.3 |
| Propiedad JDBC efectiva | allowLoadLocalInfile | allowLocalInfile |
| Servidor de prueba | 8.2.0 | 11.4.5 |

El servidor debe permitir local_infile y el controlador debe permitir la carga local y ofrecer la API de flujo. Ferron no activa estos permisos. Conserva las restricciones del entorno y utiliza BATCH si la política del servidor o del cliente lo exige. Los ensayos se hicieron en instancias desechables locales.

BULK requiere una conexión dedicada y una tabla InnoDB visible en information_schema. Admite destinos JDBC CHAR, VARCHAR, LONGVARCHAR, TINYINT, SMALLINT, INTEGER, BIGINT, NUMERIC, DECIMAL, DATE y BOOLEAN. El protocolo conserva tabuladores, saltos de línea, barras invertidas, nulos y texto vacío. Cada lote se codifica completo en memoria. Prueba primero con 1000 filas y ajusta según el tamaño de las columnas. Para binarios, horas y marcas de tiempo usa BATCH. Las opciones de COPY continuo son exclusivas de PostgreSQL.

Con Truncate table o una transacción compartida, AUTO descarta este adaptador. En JDBC, TRUNCATE puede confirmar implícitamente la transacción. El modo BULK explícito falla si los requisitos no se cumplen. Una advertencia de carga o un recuento diferente al esperado abortan el lote. Las confirmaciones de lotes anteriores permanecen. No hay reenvío automático.

Consulta la [matriz de permisos](benchmark/phase22-12-local.csv) y las [mediciones](../pentaho/PERFORMANCE.md#phase-2212---mysql-and-mariadb-local-loads). Para repetir las pruebas, prepara los controladores y motores de la fase 22.11, recompila los módulos Java y el ZIP y ejecuta `py -3.12 -B scripts/pdi/output_matrix.py --local mysql mariadb`.

## Fase 22.13 · SQL Server Bulk Copy

En Ferron Database Output elige la conexión de Microsoft JDBC, selecciona la tabla y pulsa **Get fields**. Omite las columnas IDENTITY generadas por SQL Server. Usa **AUTO**, deja **Stream commit (rows)** vacío, desmarca **Truncate table** y pulsa **Check mode**. Prueba inicialmente con 1000 filas por lote. El adaptador usa la API SQLServerBulkCopy del controlador que carga Pentaho. El ZIP no incluye el controlador ni componentes de autenticación.

BULK requiere una conexión dedicada con acceso a metadatos y SELECT. Se validan las columnas por nombre y se respetan los nulos, las restricciones y los triggers. Ferron administra una transacción por lote. Un fallo revierte el lote activo, sin repetirlo ni deshacer lotes ya confirmados. SQLServerBulkCopy informa la finalización del envío. El contador de Ferron refleja las filas consumidas en el lote confirmado. Comprueba el destino por separado si usas triggers que redirigen filas o índices con IGNORE_DUP_KEY.

La prueba cubrió INT, BIGINT, SMALLINT, BIT, NVARCHAR, VARCHAR, DECIMAL, DATE y VARBINARY. NUMERIC comparte la conversión de DECIMAL. Para fechas de texto usa yyyy-MM-dd. Un decimal fuera de precisión o que requiere redondeo detiene la carga. AUTO descarta BULK si se mapea una identidad, el tipo queda fuera de la lista (por ejemplo DATETIME2), se pide truncamiento, PDI controla la transacción o falta la API compatible. Esto no concede permisos para insertar valores en una identidad. BULK explícito falla si el destino no es compatible.

[Prueba de sesión](../pentaho/ferron-output/src/test/java/ferron/pentaho/output/SqlServerSessionTest.java) ejecutada en Windows x64, PDI 8.3, Java 8, SQL Server 17.0.1000.7 y Microsoft JDBC 12.10.2.jre8. Se usó una conexión Generic JDBC de Pentaho con autenticación integrada y dos tablas temporales locales de sesión en tempdb. Se verificaron orden de columnas, Unicode, enteros grandes, precisión decimal, fecha bisiesta, binarios, nulos frente a valores predeterminados, reversión por clave duplicada y CHECK. Ver [resultados](../pentaho/PERFORMANCE.md#phase-2213---sql-server-bulk-copy).

Para repetir con autorización local, prepara el ZIP y define JAVA_HOME y PDI_HOME. Coloca mssql-jdbc-12.10.2.jre8.jar y mssql-jdbc_auth-12.10.2.x64.dll de Microsoft en target y ejecuta `py -3.12 -B scripts/pdi/sqlserver_session.py`. El ensayo usa localhost en el puerto 1433 y confía en el certificado local exclusivamente en la conexión de prueba. No altera la configuración de Spoon.

## Organización del repositorio

| Módulo | Responsabilidad | Dependencias permitidas |
| --- | --- | --- |
| [java/database/core](../java/database/core/) | Contratos de escritura, mapeo, capacidades, resultados y errores | Java 8 |
| [java/database/jdbc](../java/database/jdbc/) | Sentencias parametrizadas, tipos SQL, lotes y transacciones | core y JDBC estándar |
| [java/database/adapters](../java/database/adapters/) | Estrategias opcionales por motor | core, jdbc y API opcional del controlador correspondiente |
| [pentaho/common](../pentaho/common/) | Utilidades de PDI que compartan los plugins cuando exista una necesidad concreta | Java y PDI |
| [pentaho/ferron-output](../pentaho/ferron-output/) | Metadatos del paso, diálogo de Spoon, ejecución y puente hacia JDBC | PDI, common y motor Java con sus adaptadores |

Los adaptadores tienen módulos separados para PostgreSQL, MySQL, MariaDB, SQL Server y Oracle. El motor Java desconoce las clases de PDI y SWT. El plugin de salida se podrá instalar sin Ferron CSV Input ni el ejecutable Rust. El código de entrada permanece en `pentaho/src` y sus pruebas en `pentaho/test`. El SDK existente permanece en `java/src`. Esta organización conserva las rutas actuales de compilación y la API de TypeScript.

## Separación de pruebas

Cada módulo tendrá dos árboles paralelos. Por ejemplo, una futura clase de JDBC y su prueba ocuparían estas rutas.

```text
java/database/jdbc/
└── src/
    ├── main/java/ferron/database/jdbc/JdbcBatchWriter.java
    └── test/java/ferron/database/jdbc/JdbcBatchWriterTest.java
```

- Reservar `src/main/java` para producción. Colocar pruebas unitarias y dobles de prueba en `src/test/java` con el mismo paquete.
- Usar `src/test/resources` para datos de prueba y transformaciones de ejemplo. Los recursos del diálogo y sus traducciones irán en `pentaho/ferron-output/src/main/resources`.
- Mantener en [tests/integration/database](../tests/integration/database/) los escenarios entre módulos y bases reales. Usar esquemas desechables, credenciales externas y limpieza verificable.
- Ejecutar las pruebas unitarias sin red, Spoon ni servidor de base de datos. Verificar el contenido del ZIP final para excluir clases de prueba, datos de prueba, secretos y controladores JDBC.
- Los archivos `.gitkeep` conservan los directorios vacíos en Git. Retirarlos cuando el directorio ya contenga archivos versionados.

## SOLID aplicado al diseño

| Principio | Decisión | Comprobación |
| --- | --- | --- |
| S · Responsabilidad única | Separar diálogo, resolución de conexión, mapeo y escritura | Probar el mapeo sin abrir Spoon ni conectarse a una base |
| O · Abierto/cerrado | Registrar estrategias mediante un contrato de capacidades | Incorporar un adaptador de prueba sin modificar el ejecutor |
| L · Sustitución de Liskov | Respetar el contrato de conteos, errores y cancelación para las capacidades anunciadas | Ejecutar los mismos casos de contrato para JDBC y cada adaptador compatible |
| I · Segregación de interfaces | Separar escritura por lotes, carga masiva y operaciones por clave | Un adaptador de INSERT puede funcionar sin implementar DELETE o MERGE |
| D · Inversión de dependencias | Inyectar el proveedor de conexión y la estrategia en el ejecutor | Reemplazarlos por dobles de prueba sin clases de PDI ni controladores de proveedor |

## Conexiones, seguridad y consistencia

El paso guardará la referencia a la conexión de PDI y sus opciones de escritura. Spoon ofrecerá el selector y los diálogos nativos de conexión. El puente resolverá `DatabaseMeta` en el contexto de la transformación y obtendrá la conexión JDBC mediante `Database`. Deberá respetar variables, repositorios, opciones JDBC, SSL y agrupación de conexiones cuando el entorno los proporcione. Verificar estos escenarios por separado. Reutilizar una definición de conexión no implica compartir la misma transacción física entre pasos.

El plugin usará los controladores disponibles en Pentaho. Si falta el controlador, informará cuál debe instalarse en PDI. La ausencia de una API de carga masiva no impedirá cargar el paso JDBC. Evitar contraseñas en KTR, registros y mensajes de error.

- **AUTO** elegirá una estrategia compatible con el tipo de operación, las columnas y la política de transacción antes de enviar datos. Si la carga masiva es incompatible, podrá elegir BATCH cuando respete la misma semántica.
- **JDBC**, **BATCH** y **BULK** permitirán pedir una estrategia explícita. Informar incompatibilidades antes de escribir. Nunca reintentar automáticamente con otro método tras una escritura parcial o de resultado desconocido.
- Parametrizar valores y validar y delimitar identificadores según el motor. Mantener el truncado desactivado por defecto. Separar el tamaño de entrada, el lote de escritura y la frecuencia de commit. Las 800 filas de Ferron CSV Input son una opción del lector.
- Definir quién abre, confirma, revierte y libera la conexión. Respetar las transacciones administradas por PDI. Reportar filas confirmadas, pendientes o de resultado desconocido y distinguir los commits previos que una reversión posterior ya no puede deshacer.

## Fases y criterios de aceptación

| Fase | Entregable | Criterio de aceptación |
| --- | --- | --- |
| 22.1 | Contratos y compilación modular | Compilar core para Java 8 sin Pentaho ni controladores. Probar resultados y fallos con una estrategia simulada. |
| 22.2 | Motor JDBC genérico | Ejecutar INSERT parametrizado con lotes completos y parciales. Probar nulos, fechas, decimales, cancelación y rollback. |
| 22.3 | Integración con conexiones Kettle | Resolver una conexión existente desde una transformación y un repositorio. Verificar variables, liberación de recursos y errores por controlador ausente. |
| 22.4 | Paso visual Ferron Database Output | Crear y editar conexiones, elegir esquema y tabla, obtener campos y guardar el mapeo. Reabrir el KTR y ejecutar con CSV nativo y Ferron Input. |
| 22.5 | Detección de capacidades | Probar AUTO y los modos explícitos con y sin API nativa, incluyendo conexiones envueltas por un pool. Verificar que un fallo tras el envío no duplique datos. |
| 22.5.1 | Java y Rust | Comparar CSV directo, tramas UTF-8 y proceso externo con resultados equivalentes. |
| 22.6 | PostgreSQL COPY | Comparar con JDBC usando los datos y controles de la [fase 21](../pentaho/PERFORMANCE.md#phase-21---postgresql-write-paths). Verificar integridad, claves duplicadas y fechas inválidas. |
| 22.6.1 | COPY continuo | Separar lotes e intervalos de commit y medir transferencia, cierre y control transaccional. |
| 22.6.2 | Transferencia COPY | Comparar cinco buffers y medir esperas de PostgreSQL, WAL, memoria y GC. |
| 22.6.3 | PostgreSQL COPY | COPY binario y doble búfer opcionales con pruebas de integridad y rendimiento. |
| 22.6.4 | [Consumo de recursos en Windows](../pentaho/PERFORMANCE.md#phase-2264---resource-use-during-postgresql-copy) | Medir CPU, memoria y E/S de Rust, Java y PostgreSQL. Registrar WAL, bloqueos y latencia con consultas concurrentes. |
| 22.7 | Conexiones de Spoon | Comparar el selector con Table Output en la misma transformación. Seleccionar, crear, editar y probar conexiones con los diálogos de PDI. Reabrir el KTR y reutilizar la referencia y el controlador instalado sin duplicar credenciales. |
| 22.8 | Dialectos JDBC | Usar las capacidades de PDI para resolver catálogos, esquemas, tablas e identificadores reservados. Probar motores sin esquema y permisos limitados. |
| 22.9 | Tipos de datos | Comparar conversiones de PDI y valores almacenados con Table Output para nulos, fechas, texto Unicode y decimales. |
| 22.10 | Selección automática | Verificar que AUTO elija BULK, BATCH o JDBC antes de escribir, sin exigir opciones específicas del motor. Respetar modos explícitos y evitar reenvíos tras un fallo. |
| 22.11 | Compatibilidad multimotor | Con la misma conexión de Spoon, comparar descubrimiento de campos, INSERT y rollback con Table Output. Publicar resultados por motor, controlador y versión. Distinguir conexión disponible de escritura verificada. |
| 22.12 | MySQL y MariaDB | Validar cada controlador por separado. Probar carga masiva con permisos habilitados y restringidos sin cambiar la configuración de seguridad del servidor. |
| 22.13 | SQL Server | Comparar Bulk Copy con JDBC y registrar límites de tipos y versiones. |
| 22.14 | Oracle | Comparar escritura por arreglos con JDBC y registrar límites de tipos y versiones. |
| 22.15 | Control de recursos | Probar límites opcionales de filas y bytes por segundo con carga concurrente. |
| 22.16 | Operaciones por clave | Añadir UPDATE, UPSERT y DELETE. Probar claves simples y compuestas, ausencia de claves y estrategias MERGE solo en motores compatibles. |
| 22.17 | Compatibilidad multiplataforma | Probar el mismo JAR en Windows, Linux y macOS con Spoon y Pan. Registrar versiones de Java, PDI y controladores. Incluir Java 8 y versiones posteriores compatibles con cada PDI. |
| 22.18 | Rendimiento y distribución | Publicar medianas, huellas de datos, rechazos, memoria y comportamiento ante fallos. Validar instalación independiente de `ferron-output.zip` y regresiones del plugin de entrada. |

## 22.14 Oracle por arreglos (en validación)

El listener local de Oracle AI Database 26ai Free anuncia `FREEPDB1` en el puerto 1521. El ZIP incluye el adaptador y utiliza el controlador JDBC externo de Pentaho. Se comprobó la detección de `createOracleArray` con ojdbc8 19.28.0.0 fuera de Spoon.

Para probar el adaptador selecciona `BULK`, transacciones gestionadas por Ferron y lotes de hasta 32 767 filas. Desactiva streaming y truncado. `AUTO` conserva la selección JDBC habitual para Oracle durante esta validación. El adaptador genera un bloque PL/SQL con `FORALL`, vincula una colección por columna y comprueba `SQL%ROWCOUNT` antes del commit. Usa los nombres exactos del esquema, tabla y columnas, normalmente en mayúsculas.

- Admite INTEGER, SMALLINT, BIGINT, NUMERIC y DECIMAL mediante SYS.ODCINUMBERLIST (hasta 38 dígitos significativos). La precisión y escala del destino siguen aplicando.
- VARCHAR usa SYS.ODCIVARCHAR2LIST con un límite preventivo de 4000 bytes UTF-8 por valor. Para fechas, LOB y otros tipos usa BATCH o JDBC.

### Prueba reproducible

Tras compilar el ZIP con `scripts/pdi/test_output.py`, define JAVA_HOME y PDI_HOME. Ejecuta `python scripts/pdi/oracle_session.py ruta/ojdbc8.jar` para verificar el paquete sin conectarte. Para la prueba real usa una cuenta exclusiva en FREEPDB1 con CREATE SESSION y CREATE TABLE. Define FERRON_ORACLE_USER con el nombre en mayúsculas FERRON_TEST_ seguido de letras o números. Añade `--live` al comando y escribe la contraseña en la consola.

La prueba crea una tabla temporal global con nombre aleatorio y datos privados de sesión. Compara 10 000 filas por modo en lotes de 1000, verifica los valores y comprueba el rollback de BULK con una clave duplicada. Solo vacía y elimina la tabla que creó. Los tiempos incluyen escritura y commit. Excluyen conexión, creación de tabla y verificación. Una ejecución sirve como diagnóstico inicial.

Pasaron las pruebas locales de Maven, H2, integración de Pentaho y carga del controlador. Quedan pendientes la ejecución de PL/SQL y las mediciones reales en Oracle.

## 22.15 Control de recursos por copia de Ferron Output

En Spoon abre las propiedades de la transformación, declara estos parámetros y asigna sus valores al ejecutar. También se admiten variables de Pentaho. Cada copia lee los valores al recibir la primera fila, antes de abrir la conexión.

| Variable | Unidad | Ejemplo |
|---|---|---:|
| `FERRON_OUTPUT_ROWS_PER_SECOND` | Filas por segundo | 20000 |
| `FERRON_OUTPUT_BYTES_PER_SECOND` | Bytes estimados por segundo | 5242880 |

Un valor vacío, ausente o cero desactiva el límite correspondiente. Solo se admiten enteros no negativos. Las transformaciones existentes conservan su comportamiento sin configuración adicional.

Antes de entregar cada lote a JDBC, BATCH o BULK, incluido el último lote parcial, Ferron espera el mayor de los tiempos requeridos por ambos límites activos, descontando el tiempo transcurrido desde la entrega anterior. Si ya transcurrió ese tiempo, envía el lote sin acumular crédito. Dos copias con 20 000 filas/s cada una pueden entregar juntas hasta 40 000 filas/s en promedio. Para reducir ráfagas usa lotes más pequeños. Con 20 000 filas/s, un lote de 1000 requiere al menos 50 ms entre entregas.

Los bytes se calculan sobre los campos mapeados. Los binarios cuentan por longitud, los nulos aportan cero y los demás valores se cuentan según su representación de texto en UTF-8. Esta estimación excluye protocolo, compresión, índices y registros de transacciones. El envío físico y el commit dependen de los búferes y del controlador. Las esperas pueden prolongar las transacciones abiertas. El cálculo de bytes se omite cuando ese límite está desactivado.

### Prueba concurrente con H2 en memoria

Windows, Java 8, H2 1.2.131 de Pentaho. Tres conexiones escribieron simultáneamente en la misma tabla mediante JDBC por lotes. Cada conexión envió diez lotes de 100 filas de ocho bytes por fila. Una ejecución midió la espera y la escritura con commit.

| Filas/s | Bytes/s | Filas confirmadas | Tiempo (ms) |
|---:|---:|---:|---:|
| 1000 | 0 | 1000 | 1016 |
| 0 | 8000 | 1000 | 1015 |
| 2000 | 8000 | 1000 | 1015 |

La prueba exige al menos 1000 ms por conexión y 3000 filas al final. Para repetirla ejecuta `python scripts/pdi/test_output.py --integration --ui` con JAVA_HOME y PDI_HOME configurados tras compilar los módulos Java. Esta medición verifica el control de ritmo local. El consumo de recursos de servidores externos queda fuera de esta prueba.

## 22.16 Operaciones por clave

En Ferron Database Output selecciona **Operation** y escribe en **Key columns** los nombres exactos de las columnas de destino separadas por comas, por ejemplo `customer_id` o `tenant_id,customer_id`. Mapea cada clave a un campo de entrada. Usa una clave primaria o una combinación con restricción UNIQUE. El paso comprueba el mapeo y el número de filas afectadas, sin consultar la definición de índices.

| Operation | Comportamiento |
|---|---|
| INSERT | Predeterminado para transformaciones nuevas y anteriores. Conserva los modos de carga existentes. |
| UPDATE | Actualiza todos los campos mapeados salvo las claves. Omite del mapeo los campos que deban conservarse. |
| DELETE | Elimina por todas las claves combinadas con AND. Basta con mapear las claves. |
| UPSERT | Inserta o actualiza los campos que no son clave. PostgreSQL usa ON CONFLICT con una restricción única compatible y H2 usa MERGE KEY. Otros motores rechazan esta operación. |

Las operaciones por clave admiten JDBC, BATCH y AUTO (BATCH si el controlador lo permite, JDBC en otro caso). Desactiva Truncate table, Binary COPY y Double buffer y deja Stream commit vacío. BULK queda reservado a INSERT. El KTR y el repositorio guardan `ferron_operation` y `ferron_key_columns`.

Ferron rechaza claves vacías, repetidas, sin mapear o con valores nulos. UPDATE y UPSERT necesitan al menos un campo adicional. Cada ejecución debe informar exactamente una fila afectada. Cero filas, varias filas o un recuento desconocido producen error. Si el controlador devuelve SUCCESS_NO_INFO en BATCH, prueba JDBC. Algunos controladores devuelven cero al asignar el mismo valor. Con transacciones gestionadas por Ferron se revierte el lote fallido, conservando lotes ya confirmados. En transacciones compartidas la decisión corresponde al propietario de la conexión.

**Validación local**. H2 en memoria cubrió altas y cambios por MERGE, UPDATE, DELETE, claves simples y compuestas, errores y rollback. Para PostgreSQL se comprobó la generación del SQL de UPSERT. Queda pendiente probarlo en un servidor real. Las pruebas de integración de Pentaho cubrieron la regresión de INSERT y el diálogo SWT.

## 22.17 Compatibilidad de Ferron Output con Pentaho 8.3.0.0-371

Se probó el mismo ZIP de 22.16 en entornos aislados con H2 y el CSV nativo. SHA-256 del paquete: `d2d377be698f60bb5d84f8cc2afbf81d054301752e0e92aa580bfe20e04f8637`.

| Sistema | JDK | JDBC y BATCH | Pan UPSERT | Diálogo SWT de Spoon |
|---|---|---|---|---|
| Windows x64 | Oracle 8u202 | Pasó | Pasó | Pasó |
| Windows x64 | Oracle 21.0.12 con ajuste JVM | Pasó | Pasó | Pasó |
| Ubuntu 22.04.1 x64 en WSL | Temurin 8u514 | Pasó | Pasó | Pendiente por falta de entorno gráfico |
| macOS | Pendiente | Pendiente | Pendiente | Pendiente |

El ensayo compara tipos con Table Output y ejecuta INSERT en memoria. Pan ejecuta un KTR generado con UPSERT en modo AUTO, seleccionado como BATCH. Otra JVM verifica que se actualizó una fila y se insertaron dos en una base H2 temporal. La prueba SWT abre el diálogo del paso y verifica conexiones y mapeos. No cubre el arranque completo de Spoon, los lanzadores de cada sistema ni servidores externos.

En Windows con Java 21 sin ajustes, Pan terminó y los datos coincidieron, pero KettleURLClassLoader registró InaccessibleObjectException al acceder a JarURLConnection.factory. Para repetir el ensayo sin esa excepción se estableció `JDK_JAVA_OPTIONS=--add-opens=java.base/sun.net.www.protocol.jar=ALL-UNNAMED` solo para la prueba con Java 21. No se requiere este ajuste en Java 8.

### Reproducción

1. Usa el mismo archivo `target/pdi-output/ferron-output.zip` en cada sistema. Define JAVA_HOME para un JDK y PDI_HOME para la instalación de Pentaho con el controlador H2.
2. Ejecuta `python3 scripts/pdi/platform_output.py` (en Windows, `py -3 scripts/pdi/platform_output.py`). Verifica el hash impreso y el mensaje final `Pan UPSERT passed`.
3. Añade `--ui` en una sesión gráfica para probar el diálogo. Si el JAR SWT de la plataforma está en otra ubicación, define SWT_JAR. En macOS la prueba gráfica utiliza `-XstartOnFirstThread` y requiere un SWT compatible con la arquitectura del JDK.

## 22.18 Rendimiento y distribución

Se validó el [paquete de la fase 22.17](#2217-compatibilidad-de-ferron-output-con-pentaho-8300-371) en Windows x64 con Java 8u202, PDI 8.3.0.0-371 y H2 1.2.131 en memoria. [CSV con las 20 ejecuciones y huellas SHA-256](benchmark/output-distribution-22-18.csv).

### Medianas de seis ejecuciones por modo

| Salida | Tiempo (ms) | Filas verificadas/s | CPU (ms) | Pico de heap (MiB) | Filas sin confirmar | Errores |
|---|---:|---:|---:|---:|---:|---:|
| NATIVE | 896.13 | 446596 | 1523.44 | 294.31 | 0 | 0 |
| JDBC | 976.77 | 409521 | 1195.31 | 237.90 | 0 | 0 |
| BATCH | 1002.03 | 399941 | 1109.38 | 317.88 | 0 | 0 |

Cada modo recibió dos cargas de calentamiento de 100 000 filas. Se rotó el orden de los tres modos en seis rondas de 400 003 filas por ejecución, lotes de 800 y una copia del paso. El CSV nativo leyó cuatro campos y la salida guardó ID y LABEL, con acentos y comas. NATIVE corresponde a Table Output con escritura en lote. JDBC y BATCH corresponden a Ferron Output. Todas las cargas usaron INSERT.

El tiempo cubre la ejecución completa de la transformación, incluida la lectura. Excluye generación de datos, preparación del KTR y verificación. Cada columna presenta su propia mediana. CPU suma el tiempo de todos los hilos del proceso. El pico de heap es el máximo observado cada 10 ms con -Xms256m y -Xmx512m. Las mediciones incluyen Pentaho y H2 en una JVM compartida entre rondas y están sujetas a la recolección de basura. No miden memoria residente ni permiten predecir el rendimiento de PostgreSQL, COPY o una red.

Se compararon las 7 200 054 filas con los valores esperados en orden de ID. Las 18 ejecuciones produjeron la misma huella SHA-256 de ID, tabulador, LABEL y salto de línea en UTF-8, `c7e70847eaeb019d21ecc80424fcc5d1f3c3bc039fafcf7ac0184b9241a055cd`. No hubo rechazos en las cargas válidas.

### Fallo controlado y regresiones

En la prueba 7 de JDBC y BATCH se repitió la clave 1 en la fila 803. En ambos modos falló la transformación, se conservaron las 800 filas confirmadas y se revirtieron las tres del lote final, incluidas dos válidas. El CSV registra tres filas sin confirmar y un error por modo. No hay una salida de rechazos individuales. Estas pruebas se excluyen de las medianas.

El ensayo extrajo el ZIP en un directorio temporal y comprobó que Ferron Input estaba ausente del registro. Pasaron la comparación de tipos JDBC y BATCH, el CSV nativo y UPSERT con Pan. Después se añadió una copia del plugin de entrada instalado y se comprobó el recorrido de tres filas mediante Ferron CSV Input en JSON sin prefetch. Esta regresión no cubre FTB1.

### Reproducción y entrega

Con JAVA_HOME, PDI_HOME y el ZIP de la sección anterior, ejecuta `py -3.12 scripts/pdi/platform_output.py --distribution --input-regression` en Windows. En Linux usa `python3`. El informe se guarda en `target/pdi-output/distribution.csv`. Los dos fallos de clave duplicada son intencionales. Comprueba que aparezca `Distribution and rollback checks passed`. Omite `--input-regression` si Ferron Input no está instalado.

Para distribuir el plugin usa `target/pdi-output/ferron-output.zip`. Con Spoon cerrado, respalda la versión anterior fuera de plugins y extrae la carpeta ferron-output en plugins. Conserva su subcarpeta lib y utiliza los controladores JDBC de Pentaho. No se necesita Ferron Input para instalar la salida.

## 23.1 Optimización del JDBC genérico en Windows

Ferron Output reutiliza la sentencia preparada y el SQL de INSERT entre lotes JDBC y BATCH de la misma sesión dedicada. Al cambiar de plan, encontrar la sentencia cerrada o preparar un truncado, vuelve a prepararla. Una excepción durante la escritura descarta la sentencia sin reintentar datos. Las conexiones con transacción compartida mantienen el ciclo de preparación y cierre por llamada. El plugin conserva los commits por lote y no requiere cambios en el KTR.

El paso entrega directamente sus filas ya ordenadas por columna de destino a `WriteExecutor.executeMapped`. Este método comprueba el ancho y toma prestadas las filas durante la llamada síncrona. Para filas de origen que necesiten proyección se conserva `execute`. El contador de salida se actualiza una vez por lote completado.

### Comparación con la fase 22.18

Windows, Java 8u202, PDI 8.3 y H2 en memoria. Mismo ensayo de 400 003 filas por carga y lotes de 800. Cada serie incluyó dos calentamientos por modo y seis cargas medidas en orden rotativo. Se alternaron los paquetes en orden original, optimizado, optimizado, original, en JVM separadas. [CSV de las cuatro series](benchmark/output-jdbc-23-1.csv). Cada columna muestra una mediana independiente de doce ejecuciones válidas por modo y versión.

| Modo | ms antes | ms después | Filas/s antes | Filas/s después | CPU ms antes | CPU ms después | Heap MiB antes | Heap MiB después |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| NATIVE | 829.5 | 896.9 | 482320 | 446098 | 1453.1 | 1421.9 | 246.6 | 240.5 |
| JDBC | 921.6 | 996.0 | 434029 | 401616 | 1171.9 | 1054.7 | 280.8 | 277.0 |
| BATCH | 954.0 | 943.9 | 419369 | 423858 | 1171.9 | 937.5 | 320.5 | 314.5 |

BATCH registró un 1,1 % más de filas/s y un 20 % menos de tiempo de CPU. JDBC registró un 7,5 % menos de filas/s y un 10 % menos de tiempo de CPU. El control NATIVE, sin cambios de código, también perdió un 7,5 % de rendimiento entre series. La variación del control limita las conclusiones sobre velocidad. CPU y pico de heap incluyen toda la JVM con H2. Los resultados dependen del controlador, la base de datos y la carga.

Las 72 cargas válidas coincidieron en contenido y huella. En los ocho ensayos de clave duplicada quedaron 800 filas y se revirtieron las tres del lote final. Se comprobaron el cierre tras un fallo, el cambio de plan, la reutilización y el rechazo de filas con ancho incorrecto. También pasaron las pruebas de Pan, diálogo SWT y regresión con Ferron CSV Input.

Para repetir la comparación conserva ambos ZIP y ejecuta `py -3.12 scripts/pdi/platform_output.py --distribution --package ruta/al/paquete.zip` por cada serie. Guarda el archivo `target/pdi-output/distribution.csv` después de cada ejecución. Los paquetes probados se identifican por su SHA-256.

- Original: `d2d377be698f60bb5d84f8cc2afbf81d054301752e0e92aa580bfe20e04f8637`
- Optimizado: `00dbd02ea799491435b246ca93b4ad740bf3e185e31d5bde185d69b58c087cb1`

## 23.2 Conversión de tipos y parámetros JDBC

Ferron comprueba al iniciar el paso si los campos mapeados ya están en almacenamiento normal. La conversión de Pentaho continúa para entradas diferidas o indexadas. Para metadatos estándar de enteros y números se consulta una vez si el controlador admite setLong o requiere redondeo. Las fechas, los decimales, los textos y las conversiones específicas de PDI mantienen su tratamiento.

El adaptador JDBC usa setInt, setLong, setDouble y setString para coincidencias exactas de tipos. Para INTEGER también vincula directamente cadenas ASCII decimales canónicas dentro del rango de 32 bits. Espacios, signo positivo, ceros iniciales, fracciones y desbordamientos quedan a cargo del controlador. Los nulos conservan el tipo SQL de destino. No se requieren cambios en el KTR.

### Resultados de Windows y H2

Se repitió la metodología de 23.1 con ambos paquetes en el orden original, candidato, candidato, original (before2, b1, b2, before3). Cada columna muestra la mediana de doce ejecuciones válidas por modo y versión. NATIVE es el control sin cambios.

| Modo | ms antes | ms después | Filas/s antes | Filas/s después | CPU ms antes | CPU ms después | Heap MiB antes | Heap MiB después |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| NATIVE | 859.6 | 932.8 | 465339 | 428914 | 1437.5 | 1492.2 | 294.7 | 241.9 |
| JDBC | 1018.0 | 1001.1 | 392924 | 399572 | 914.1 | 984.4 | 247.4 | 244.8 |
| BATCH | 947.1 | 989.4 | 422360 | 404433 | 750.0 | 796.9 | 317.1 | 321.5 |

JDBC registró un 1,7 % más de filas/s y BATCH un 4,2 % menos. El control nativo perdió un 7,8 %. El tiempo de CPU de la JVM aumentó un 7,7 % en JDBC y un 6,3 % en BATCH. La variación del control supera los cambios de rendimiento de Ferron. Este ensayo no demuestra una mejora general. El CSV mide sobre todo texto e identificadores enteros. Las pruebas de paridad validan los otros tipos sin estimar su rendimiento individual.

[Datos completos de las siete series](benchmark/output-jdbc-23-2.csv). La primera variante (after y after2) incluía una ruta adicional de texto en Pentaho y se descartó. Comparada con before y before2, redujo el rendimiento de JDBC y BATCH un 4,3 % y un 8,0 %. Si para la variante final se usan esas mismas referencias iniciales, los resultados son -2,4 % y -6,2 %. Se añadió before3 para cerrar la comparación de la variante final con una ejecución del original inmediatamente posterior.

Las cargas válidas coincidieron en huella. Ante una clave duplicada se conservaron 800 filas y se revirtieron tres por prueba. Pasaron las pruebas de tipos, el diálogo SWT, Pan y la integración con Ferron CSV Input. No se midieron servidores externos.

ZIP candidato de 23.2 (SHA-256) `a24225c386474c77155bd31fe26c54b92b2c24953619eac2a9c11818c3f92b6f`.

## 23.2.1 Caché opcional de columnas en Ferron Database Output

En Spoon, abre el paso, selecciona la conexión, el esquema y la tabla y completa el mapeo. Guarda el paso con **OK** y después guarda la transformación para persistir el cambio en el KTR o repositorio.

| Control | Comportamiento |
|---|---|
| Cache table metadata | Activado en pasos nuevos. Al pulsar OK consulta la estructura sin leer registros y guarda los metadatos de las columnas mapeadas. Desactívalo para guardar sin conectarte y consultar la tabla durante la ejecución. |
| Refresh metadata | Comprueba la estructura con el mapeo actual sin modificarlo. OK vuelve a consultar para guardar el estado más reciente. Cancel descarta los cambios. |
| Validate on execution | Desactivado por defecto. Al activarlo compara las columnas guardadas con las actuales antes de escribir. Si cambian, detiene la carga. Truncate table fuerza esta comprobación cuando se reutiliza la caché. |

Los pasos sin `ferron_metadata_cache` conservan la consulta inicial habitual. Para activarla en un KTR antiguo marca la casilla y guarda. Si falla la consulta en Spoon, revisa la conexión, los campos y el permiso SELECT o desactiva la caché.

La versión 1 del bloque XML contiene los indicadores, la firma y, por columna, nombre, tipo JDBC, nombre del tipo, precisión, escala e indicador de nulabilidad JDBC. La firma vincula la conexión resuelta, catálogo, esquema, tabla, mapeo ordenado y tipos de entrada con la estructura. El bloque no guarda la URL, credenciales ni valores de entrada. Los repositorios usan el mismo bloque como atributo del paso.

Una caché válida omite la consulta de columnas de Ferron al iniciar. Se sigue abriendo la conexión y los adaptadores específicos pueden consultar otras capacidades. Si cambian la conexión, el destino, los campos o los tipos de entrada, si falta la firma o si el controlador no permite identificar el destino, se consultan los tipos actuales. Esta consulta no reescribe la transformación. Para renovar la copia persistente abre el paso y guarda de nuevo.

Sin validación, un cambio externo en la tabla puede dejar los tipos desactualizados. Activa la validación si el esquema cambia frecuentemente. Las restricciones, claves y conversiones por valor se siguen aplicando en sus etapas habituales.

### Verificación

Windows, Java 8 y Pentaho 8.3 con H2. La captura y dos reutilizaciones del XML requirieron una sola consulta de estructura. Se probaron cambios de conexión, tabla, mapeo, tipo de entrada, versión, precisión y controlador sin catálogo. Un cambio de VARCHAR(50) a VARCHAR(70) activó el bloqueo con validación o truncado. Se verificaron el diálogo SWT, la reapertura del KTR, la serialización del atributo de repositorio, la paridad de tipos y Pan. No se midió la velocidad de carga ni se probó un servidor de repositorio externo.

## 23.2.2 Preparación de conversiones por columna

Ferron Output prepara las conversiones al recibir la primera fila de cada copia del paso. Usa los tipos JDBC de la caché válida o los obtenidos de la tabla. Las funciones se crean en memoria para el controlador y los metadatos de entrada actuales. No hace falta modificar el KTR ni renovar la caché por esta actualización.

| Momento | Trabajo realizado |
|---|---|
| Inicio del paso | Separar las posiciones de entrada normales de las diferidas o indexadas. |
| Selección de JDBC o BATCH | Preparar las funciones para INTEGER, VARCHAR, BIGINT, DOUBLE, NUMERIC y DECIMAL. Conservar la conversión genérica para los demás tipos. |
| Configuración de INSERT | Elegir por columna el tratamiento de Pentaho según el tipo de origen, el destino y las opciones del controlador. |
| Cada fila | Decodificar solo los campos que lo requieren, tratar nulos y comprobar el valor real antes de usar una función especializada. |

En operaciones por clave, la función JDBC se elige según el índice de la columna mapeada y se aplica en la posición del parámetro SQL. Los adaptadores BULK mantienen sus propios mecanismos de escritura.

### Pruebas en Windows, Java 8 y H2

La prueba ParameterPlanTest procesó dos lotes en cada combinación de JDBC y BATCH con metadatos en vivo y recuperados del XML. Verificó enteros de 64 bits, texto convertido a INTEGER, decimales de nueve posiciones, Unicode, números de punto flotante y nulos. La prueba de paridad con Table Output también cubrió fechas, marcas de tiempo, booleanos y binarios.

El ensayo de distribución verificó las huellas de 18 cargas y el rollback de dos lotes con clave duplicada. También pasaron el diálogo SWT, Pan y la integración con Ferron CSV Input. La comparación de tiempos con y sin caché queda para la fase 23.2.4.

## 23.2.3 Escritura directa de campos compatibles

En INSERT con JDBC o BATCH, Ferron delega los valores compatibles al método JDBC elegido al preparar la columna. No requiere cambios en el KTR. Los controladores y metadatos personalizados conservan las conversiones de Pentaho cuando son necesarias.

| Entrada estándar de PDI | Destino JDBC | Método y condiciones |
|---|---|---|
| String | VARCHAR | setString para texto no vacío sin recorte ni relleno y dentro del límite declarado de texto de Pentaho |
| BigNumber | DECIMAL o NUMERIC | setBigDecimal para BigDecimal sin conversión a double |
| Boolean | BOOLEAN | setBoolean cuando la conexión admite booleanos |
| Binary | VARBINARY | setBytes para byte[] |

Se conserva la ruta de Pentaho para cadenas vacías o con formato, fechas, marcas de tiempo y booleanos destinados a texto. Los nulos se vinculan por tipo SQL. La escritura directa mantiene los controles de error y las transacciones existentes.

### Resultados en Windows, Pentaho 8.3, Java 8 y H2

[CSV de las cuatro series](benchmark/output-jdbc-23-2-3.csv). Se compararon los ZIP de 23.2.2 y 23.2.3 en orden anterior, nuevo, nuevo, anterior. Medianas independientes de doce ejecuciones por modo y versión, con 400 003 filas y lotes de 800. El control NATIVE usa Table Output sin cambios.

| Modo | ms antes | ms después | Filas/s antes | Filas/s después | CPU ms antes | CPU ms después | Heap MiB antes | Heap MiB después |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| NATIVE | 836.4 | 796.9 | 478276 | 501924 | 1820.3 | 1640.6 | 252.1 | 239.1 |
| JDBC | 781.0 | 708.4 | 512303 | 564670 | 1304.7 | 1296.9 | 241.4 | 279.1 |
| BATCH | 699.6 | 703.9 | 571770 | 568259 | 1117.2 | 992.2 | 314.1 | 321.9 |

JDBC ganó un 10,2 % en filas/s y el control nativo ganó un 4,9 %. BATCH perdió un 0,6 % en filas/s y registró un 11,2 % menos de CPU. La mediana del pico de heap aumentó un 15,6 % en JDBC y un 2,5 % en BATCH. CPU y heap incluyen toda la JVM y H2. El ensayo mide la ruta de identificador y texto con CSV nativo. No permite aislar la contribución del cambio ni extrapolar a motores externos. Los demás tipos se verificaron funcionalmente.

Las 72 cargas válidas produjeron la misma huella. En ocho pruebas de error se conservaron 800 filas y se revirtieron las tres del lote final. Pasaron la paridad de tipos, el diálogo SWT, Pan y la regresión de Ferron CSV Input. El ZIP probado tiene SHA-256 `5e2ec46f2ab46581b838e8f759ae1474d7f643a36bf94820e1bb9ad59962decf`.

## 23.2.4 Medición de la caché de metadatos

Se usó el mismo ZIP de 23.2.3 en Windows, Java 8u202, PDI 8.3 y H2 1.2.131 en memoria. [Resultados individuales en nanosegundos](benchmark/output-cache-23-2-4.csv).

| Modo | Filas | Caché | Consultas | Preparación ms | Escritura ms | Cierre ms | Total ms |
|---|---:|---|---:|---:|---:|---:|---:|
| JDBC | 10 | Desactivada | 1 | 0.9503 | 0.1925 | 0.0185 | 1.1583 |
| JDBC | 10 | Activa | 0 | 0.8123 | 0.1920 | 0.0190 | 0.9875 |
| JDBC | 10 | Con validación | 1 | 0.9231 | 0.1903 | 0.0215 | 1.1259 |
| JDBC | 100003 | Desactivada | 1 | 0.7860 | 82.6385 | 0.0741 | 83.5598 |
| JDBC | 100003 | Activa | 0 | 0.6787 | 80.3810 | 0.0554 | 81.0654 |
| JDBC | 100003 | Con validación | 1 | 0.9578 | 79.4464 | 0.0586 | 80.5721 |
| BATCH | 10 | Desactivada | 1 | 0.8380 | 0.1867 | 0.0170 | 1.0416 |
| BATCH | 10 | Activa | 0 | 0.7436 | 0.2122 | 0.0168 | 0.9559 |
| BATCH | 10 | Con validación | 1 | 0.9644 | 0.2175 | 0.0203 | 1.2295 |
| BATCH | 100003 | Desactivada | 1 | 0.7823 | 72.3787 | 0.0619 | 73.2569 |
| BATCH | 100003 | Activa | 0 | 0.7344 | 75.4811 | 0.0498 | 76.4038 |
| BATCH | 100003 | Con validación | 1 | 0.8112 | 73.6344 | 0.0544 | 74.4282 |

Cada columna temporal muestra su mediana independiente. El total se calcula desde la apertura hasta el cierre de cada sesión. La suma de las medianas puede diferir del total.

- **Preparación** incluye abrir la conexión de Pentaho, resolver los tipos, seleccionar la estrategia y configurar los parámetros. La preparación de la sentencia en el primer lote cuenta como escritura.
- **Consultas** cuenta los SELECT de estructura con WHERE 1=0 en la conexión de salida. El controlador de prueba intercepta las llamadas JDBC y comprueba el recuento esperado en cada sesión.
- **Escritura** incluye vincular parámetros, ejecutar INSERT y confirmar los lotes de hasta 800 filas. Se mide la sesión de salida del plugin con filas ya mapeadas, sin leer CSV ni iniciar Spoon.
- **Cierre** mide la liberación de la sentencia y la conexión. Se excluyen la generación de filas, la captura y lectura inicial del XML, la limpieza de la tabla temporal y la verificación posterior.

Se alternaron JDBC y BATCH y se rotó el orden de las tres políticas. Cada combinación tuvo 9 calentamientos y 30 mediciones con 10 filas, y 3 calentamientos y 9 mediciones con 100 003 filas. Las 234 cargas medidas confirmaron 5 401 962 filas. Se verificaron todas las claves, textos con Unicode y nulos, importes decimales y booleanos.

**Interpretación.** La caché sin validación eliminó una consulta por sesión. Frente a OFF, la reducción mediana de preparación fue de 0,048 a 0,138 ms en H2 local. El tiempo total de las cargas grandes bajó en JDBC y subió en BATCH. La caché afecta a la preparación y la variación de escritura supera el ahorro de inicio. Esta prueba no demuestra una aceleración general ni cuantifica la latencia de un servidor remoto.

Para tablas estables se puede reutilizar la caché. Con cambios frecuentes conviene activar Validate on execution y conservar la comprobación de estructura. Truncate table fuerza esa comprobación al reutilizar una caché válida. La prueba se ejecutó sin truncado del plugin.

### Reproducción

Con JAVA_HOME y PDI_HOME configurados y el ZIP en target/pdi-output, ejecutar `py -3.12 scripts/pdi/cache_benchmark.py`. El programa de prueba extrae el paquete en una carpeta temporal, ejecuta CacheBenchmark con una JVM de 256 a 512 MiB de heap y escribe `target/pdi-output/cache.csv`. No requiere credenciales externas ni Ferron CSV Input. Los tiempos de conexión incluyen el controlador de prueba que cuenta consultas.

## 23.3 Memoria de los lotes JDBC

Cada copia de Ferron Output reserva arreglos de fila según los necesita y reutiliza como máximo los de un lote en JDBC y BATCH, incluido AUTO cuando selecciona esos modos. Tras la escritura síncrona se limpian las referencias a los valores. El lote parcial solo expone las posiciones activas. Al liberar el paso se descartan los arreglos. BULK, COPY, el KTR y los límites de transacción mantienen su comportamiento.

[CSV de las cuatro series](benchmark/output-memory-23-3.csv). Orden de paquetes 23.2.3, 23.3, 23.3, 23.2.3. Windows, PDI 8.3, Java 8u202, Parallel GC, heap de 256 a 512 MiB y H2 en memoria. CSV nativo con dos columnas de salida, lotes de 800 y 400 003 filas por carga. Dos calentamientos de 100 000 filas por modo y serie. Medianas independientes de 12 cargas válidas por modo y versión. NATIVE usa Table Output sin cambios.

| Modo | Versión | Bytes/fila | Recolecciones | GC ms | CPU ms | Pico heap MiB | Filas/s |
|---|---|---:|---:|---:|---:|---:|---:|
| NATIVE | 23.2.3 | 827.9 | 6.5 | 104.5 | 1343.8 | 249.5 | 445156.4 |
| NATIVE | 23.3 | 827.8 | 6.5 | 136.0 | 1476.6 | 293.1 | 456948.2 |
| JDBC | 23.2.3 | 409.2 | 4.0 | 63.5 | 960.9 | 261.1 | 407075.3 |
| JDBC | 23.3 | 385.5 | 4.0 | 67.0 | 851.6 | 240.7 | 427741.1 |
| BATCH | 23.2.3 | 449.9 | 4.0 | 63.5 | 812.5 | 324.7 | 417001.8 |
| BATCH | 23.3 | 425.8 | 4.0 | 60.5 | 773.4 | 311.0 | 419397.5 |

El hilo de salida asignó un 5,8 % menos de bytes por fila en JDBC y un 5,3 % menos en BATCH. Para estas dos columnas se reutilizaron 800 arreglos en lugar de crear 400 003. El ahorro equivale a unos 9 MiB de asignaciones acumuladas por carga. La mediana de recolecciones se mantuvo en cuatro. La velocidad subió un 5,1 % y un 0,6 % respectivamente. El control nativo también varió un 2,7 %. No hubo una reducción uniforme del tiempo de GC.

- output_thread_bytes mide los bytes asignados durante la vida del hilo de salida mediante ThreadMXBean. Incluye JDBC y H2 en ese hilo. Se divide entre las filas verificadas para obtener bytes/fila. El valor -1 indica medición no disponible, por ejemplo al fallar la carga.
- gc_count y gc_ms son diferencias de contadores de GarbageCollectorMXBean durante la transformación. El tiempo es una aproximación acumulada para Parallel GC. No mide cada pausa individual. CPU y heap incluyen toda la JVM. El heap se muestrea cada 10 ms.
- Las 72 cargas válidas coincidieron en huella. Las ocho pruebas de error conservaron 800 filas y revirtieron las tres del lote final. Se excluyeron de las medianas.
- Ejecuta `py -3.12 scripts/pdi/platform_output.py --distribution --package ruta/al/paquete.zip` por serie y conserva una copia de `target/pdi-output/distribution.csv` tras cada ejecución. Usa el mismo programa para ambos ZIP.
- SHA-256 de 23.3 `2216f02cd98a1c324a483ba067302e6d720d444fcade5694d40f0f753a054cf1`.

## 23.4 Procesamiento y envío de lotes

En INSERT con JDBC o BATCH y conexión exclusiva, Ferron conserva el modo manual entre confirmaciones y restaura autoCommit al cerrar tras el último commit exitoso. Para 400 003 filas en lotes de 800 con un mismo plan, se mantienen 501 commits y los cambios de modo pasan de 1 002 a 2. Si falla el rollback, el escritor deja desactivado autoCommit. El envío individual y por lotes usa bucles separados con controles de cancelación. Las conexiones compartidas, BULK, el XML y los valores predeterminados de la API Java se conservan. No se agregaron dependencias.

[Resultados de las cuatro series](benchmark/output-processing-23-4.csv). Se repitió el protocolo de 23.3 con Windows, Java 8u202, PDI 8.3 y H2 en memoria. Orden 23.3, 23.4, 23.4, 23.3. Medianas de 12 cargas válidas por modo y versión.

| Modo | Versión | Bytes/fila | Recolecciones | GC ms | CPU ms | Pico heap MiB | Filas/s |
|---|---|---:|---:|---:|---:|---:|---:|
| NATIVE | 23.3 | 828.0 | 6.0 | 140.0 | 1570.3 | 307.6 | 447972.0 |
| NATIVE | 23.4 | 827.9 | 6.0 | 117.0 | 1390.6 | 296.0 | 431718.1 |
| JDBC | 23.3 | 385.6 | 3.5 | 59.0 | 617.2 | 268.4 | 406883.2 |
| JDBC | 23.4 | 385.5 | 3.0 | 62.0 | 671.9 | 262.0 | 405906.2 |
| BATCH | 23.3 | 426.0 | 4.0 | 55.0 | 781.2 | 245.1 | 409563.4 |
| BATCH | 23.4 | 426.1 | 4.0 | 65.0 | 882.8 | 243.7 | 417761.0 |

BATCH subió un 2,0 % en filas/s y JDBC bajó un 0,24 %. El control nativo sin cambios bajó un 3,63 %. El tiempo de CPU de la JVM subió un 8,9 % en JDBC y un 13,0 % en BATCH. Estos datos no demuestran una aceleración general. H2 en memoria tampoco mide la latencia de un controlador remoto.

Pasaron 75 pruebas Java y las pruebas de integración y diálogo SWT. Las 72 cargas válidas produjeron la misma huella. En las ocho pruebas de error quedaron 800 filas confirmadas y tres sin confirmar. Quedan pendientes las mediciones en servidores externos, Linux y macOS.

SHA-256 del ZIP 23.4 `2ea6abdc748a5ddbe4555cfcb30e3bb929b2c5016b71f33f3a0664fc441e39a6`.

## 23.5 CPU del procesamiento JDBC

Para cadenas simples no vacías de ValueMetaString a VARCHAR sin recorte ni relleno y dentro del límite de texto, el adaptador usa setString directamente. Se conserva la conversión de Pentaho para cadenas vacías y formatos especiales. Las conversiones de fechas y el uso de setObject se separaron del bucle de parámetros. No se modificaron las transacciones, las dependencias ni el XML.

[Resultados de CPU](benchmark/output-cpu-23-5.csv). Windows, Java 8u202, PDI 8.3, H2 en memoria, lotes de 800, 400 003 filas y dos columnas. Se usó el mismo programa de medición para los paquetes 23.4, 23.5, 23.5 y 23.4, en ese orden. Medianas de 12 cargas por modo y versión tras los calentamientos de 23.3.

| Modo | Versión | Bytes/fila | CPU hilo de salida ms | CPU JVM ms | Pico heap MiB | Filas/s |
|---|---|---:|---:|---:|---:|---:|
| NATIVE | 23.4 | 828.0 | 289.1 | 1304.7 | 259.2 | 475514.2 |
| NATIVE | 23.5 | 827.8 | 296.9 | 1351.6 | 300.6 | 445346.7 |
| JDBC | 23.4 | 385.5 | 85.9 | 960.9 | 243.9 | 404169.7 |
| JDBC | 23.5 | 385.8 | 62.5 | 953.1 | 299.6 | 421670.7 |
| BATCH | 23.4 | 426.0 | 70.3 | 882.8 | 320.0 | 392942.9 |
| BATCH | 23.5 | 426.1 | 101.6 | 828.1 | 240.4 | 435013.7 |

El nuevo campo output_thread_cpu_ms usa ThreadMXBean al finalizar el paso. Incluye el trabajo del controlador y de H2 en ese hilo. El valor -1 indica falta de medición. La resolución observada fue de unos 15,6 ms. El campo cpu_ms incluye todos los hilos de la JVM.

Las filas/s aumentaron 4,33 % en JDBC y 10,71 % en BATCH. El control nativo sin cambios varió −6,34 %. La CPU del hilo bajó 27,27 % en JDBC y subió 44,44 % en BATCH. La CPU de la JVM bajó 0,81 % y 6,19 % respectivamente. Las mediciones no demuestran un ahorro uniforme de CPU. Conviene repetir BATCH con cargas más largas y perfilar el controlador antes de atribuir el cambio a una conversión específica.

Pasaron las 75 pruebas Java, la integración y el diálogo SWT. Las 72 cargas correctas coincidieron en huella. Los ocho errores previstos dejaron 800 filas confirmadas y tres sin confirmar. Quedan pendientes pruebas con servidores externos, Linux y macOS.

SHA-256 del ZIP 23.5 `9b3e2bbaac80a70d50de69db557fd1abf7758c52f4969966560001db4b51e73e`.

## 23.6 Perfil de procesamiento BATCH

En Spoon define la variable de transformación `FERRON_OUTPUT_PROFILE=true` y selecciona BATCH. Si AUTO elige BATCH también funciona. Busca `Ferron BATCH profile` en Logging a nivel Basic al completar la carga. Desactívala después de medir. Por defecto está desactivada. Cada copia informa sus propios contadores sin datos de filas. En una transacción compartida los commits externos quedan fuera del perfil. No se modifican el XML ni los límites de transacción.

[Mediciones completas](benchmark/output-profile-23-6.csv). Ejecuta `py -3.12 scripts/pdi/platform_output.py --batch-profile` con JAVA_HOME y PDI_HOME configurados y el ZIP compilado. El resultado queda en target/pdi-output/batch-profile.csv. Windows, PDI 8.3, Java 8, CSV nativo, H2 en memoria, dos columnas y lotes de 800. Tras tres calentamientos se alternaron doce cargas de 400 003 filas en tres bloques activo, inactivo, inactivo, activo. Las huellas coincidieron. Cada carga perfilada registró 501 lotes y 501 commits. La prueba adicional de clave duplicada conservó 800 filas y revirtió tres. No emite perfil final ni participa en las medianas.

| Campo en nanosegundos | Operación | Mediana acumulada por carga (ms) |
|---|---|---:|
| prepareNs | Obtener espacio, mapear campos y convertir almacenamiento PDI cuando corresponde | 91,25 |
| bindNs | Conversiones de destino y asignación de parámetros JDBC | 49,99 |
| addBatchNs | Añadir las filas al lote | 18,84 |
| executeBatchNs | Ejecutar los lotes en el controlador | 103,00 |
| commitNs | Confirmar transacciones propias | 0,78 |

Los intervalos son tiempo transcurrido con System.nanoTime e incluyen pausas y coste del reloj. Excluyen getRow, validación de conteos, clearBatch y otras tareas. Las medianas independientes no suman la duración total ni miden CPU. El tiempo total mediano pasó de 966,46 a 1 045,95 ms (+8,22 %) al activar el perfil. La velocidad mediana pasó de 413 887 a 382 910 filas/s. El perfil sirve para diagnóstico. Conviene medir rendimiento con el perfil apagado y repetir con el controlador de destino antes de extrapolar.

SHA-256 del ZIP 23.6 `d709ac8fe2d072ef0e4476714e1bf0f4bd98e94c06f56497cd2b830b88a03954`.

## 23.7 Preparación de campos consecutivos

Opción experimental de JDBC y BATCH. En Spoon, `FERRON_OUTPUT_RANGE_COPY=true` copia con System.arraycopy las columnas consecutivas en orden y con almacenamiento normal. Cada fila conserva su propio arreglo reutilizable. Las columnas separadas, repetidas, reordenadas o con conversión pendiente mantienen el procesamiento anterior. Se respetan los tipos JDBC, conversiones de destino y límites de transacción. Sin cambios de XML ni dependencias. La opción queda apagada por defecto porque no se observó una mejora global.

Prueba BATCH en Windows, Java 8, PDI 8.3 y H2 en memoria. Se comparó 23.6 con la candidata 23.7 con copia activa antes de añadir el interruptor. Orden de paquetes A, B, B, A por escenario. Medianas de 12 cargas por versión y estado del perfil, 400 003 filas por carga y lotes de 800. Se midió preparación con perfil y velocidad sin perfil.

| Campos | Preparación 23.6 ms | Preparación 23.7 ms | Filas/s 23.6 | Filas/s 23.7 |
|---|---:|---:|---:|---:|
| [2](benchmark/output-ordered-23-7.csv) | 15,99 | 16,09 | 441 372 | 427 471 |
| [12](benchmark/output-wide-23-7.csv) | 33,47 | 20,42 | 359 290 | 347 994 |

En doce columnas la preparación bajó un 39 %, mientras que la velocidad total bajó un 3,14 %. El perfil introduce sobrecarga y los tiempos por etapa no predicen el resultado global. Se verificaron los valores de las doce columnas sintéticas. La huella cubre ID y LABEL. Las 96 cargas correctas y los ocho casos de rollback pasaron. El [paquete final con la opción activa](benchmark/output-wide-final-23-7.csv) se verificó por separado con doce cargas y un rollback. Pasaron las pruebas Java, de integración y de interfaz.

Para reproducir usa `py -3.12 scripts/pdi/platform_output.py --batch-profile --ordered-input` y agrega `--wide-input` para doce campos. El programa activa la copia en las pruebas ordenadas y acepta `--package` para comparar ZIP. No modifica la instalación de Spoon.

## 23.8 Envíos BATCH al controlador JDBC

La variable de transformación opcional `FERRON_JDBC_BATCH_LIMIT` limita las filas por llamada a executeBatch cuando el modo seleccionado es BATCH, también con AUTO. Si queda vacía se usa el tamaño de lote configurado. Acepta enteros positivos hasta 2147483647. Un límite mayor que el lote no lo amplía. Los valores inválidos detienen el paso antes de truncar o escribir. No cambia el XML, el tamaño de la cola de Pentaho ni las transacciones compartidas.

Por ejemplo, con Batch size de 800 y límite de 200, el escritor dedicado ejecuta cuatro envíos y un commit. Un error en un envío posterior revierte los anteriores de esa misma transacción si el controlador admite rollback y este termina correctamente. El límite controla llamadas JDBC. El controlador decide cómo agruparlas en la red.

Con `FERRON_OUTPUT_PROFILE=true`, getRowNs acumula tiempo dentro de getRow desde la segunda llamada hasta el fin de entrada. Incluye esperas y trabajo de Pentaho. rateNs mide el control de velocidad, incluidas las pausas configuradas. maxExecuteBatchNs registra la llamada exitosa más larga. Son nanosegundos transcurridos. El perfil está apagado por defecto.

[Datos de las cuatro series](benchmark/output-driver-23-8.csv). Windows, PDI 8.3, Java 8 y H2 en memoria. CSV nativo con conversión diferida y dos campos reordenados. Cada carga procesó 400 003 filas con transacciones de 800. Se probaron límites de 800, 200, 200 y 800 en ese orden. Por límite se usaron 12 cargas sin perfil para velocidad y 12 con perfil para tiempos internos. Cada celda muestra la mediana independiente.

| Filas por envío | Filas/s | Total ms | Envíos | Commits | getRow ms | Control de velocidad ms | executeBatch acumulado ms | Máximo por carga ms | Commit acumulado ms |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 800 | 414 260,50 | 965,771 | 501 | 501 | 522,824 | 0,052 | 97,423 | 13,712 | 0,737 |
| 200 | 421 785,25 | 948,431 | 2 001 | 501 | 490,299 | 0,047 | 96,810 | 12,692 | 0,698 |

La velocidad subió un 1,82 % con 200 filas. El tiempo acumulado de executeBatch apenas cambió. H2 local no reproduce la latencia de red. Se conserva el valor predeterminado. El mayor intervalo medido fue getRow, que por sí solo no identifica la causa de la espera.

Las 48 cargas válidas coincidieron en huella. Las cuatro pruebas con duplicados conservaron 800 filas y revirtieron tres. Una prueba Java adicional provocó un duplicado en el segundo envío y verificó el rollback del primero. Pasaron 76 pruebas Java y la integración y el diálogo SWT. Reproduce con `py -3.12 scripts/pdi/platform_output.py --batch-profile --jdbc-batch-limit 200` y repite con 800. Guarda target/pdi-output/batch-profile.csv después de cada ejecución.

SHA-256 del ZIP `a305ab2b8f2ef7e54913d802d7a6d7389b62a1ad3aad21146a4a1cf572bf1112`.

## 23.9 Cola de entrada de Pentaho

En una copia de la transformación abre sus propiedades en Spoon (Ctrl+T), busca el tamaño del conjunto de filas entre pasos (rowset) y compara 1 000 y 10 000. En el XML corresponde a `<size_rowset>` dentro de `<info>`. Es una propiedad de la transformación y puede aumentar el uso de memoria en cada conexión entre pasos. Mantén fijo el tamaño de transacción. El plugin no cambia esta propiedad ni los archivos KTR.

Se mantuvo getRow() para respetar la entrega y los contadores de PDI 8.3. Las interfaces BaseStep y RowSet revisadas ofrecen lectura individual. El perfil opcional `FERRON_OUTPUT_PROFILE=true` en BATCH toma una muestra de rowsetInputSize() cada 257 llamadas desde la segunda, fuera del intervalo cronometrado. No consulta el tamaño con el perfil desactivado.

- queueSamples y emptySamples cuentan muestras totales y muestras con cero filas. depthSum dividido entre queueSamples da la ocupación media muestreada. peakDepth es el mayor valor observado. Se suman todas las entradas.
- slowReads cuenta llamadas a getRow de al menos 1 ms. slowReadNs suma su duración y maxReadNs registra la llamada más larga. Incluyen trabajo interno, esperas y pausas. Una muestra con datos no descarta que la cola se vacíe entre muestras.

[CSV de la comparación](benchmark/output-queue-23-9.csv). Windows, Java 8, PDI 8.3, CSV nativo con dos campos reordenados y conversión diferida, Ferron BATCH y H2 en memoria. 400 003 filas, 800 por transacción, 501 envíos y 501 commits. Orden de capacidad 10 000, 1 000, 1 000, 10 000. Medianas por capacidad de 12 cargas sin perfil para rendimiento y heap de JVM y 12 con perfil para el resto.

| Capacidad | Filas/s | Total ms | Pico heap MiB | Ocupación media | getRow ms | Lecturas lentas | Tiempo lento ms | executeBatch ms |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 000 | 426 057 | 938,85 | 221,08 | 554 | 545,66 | 206 | 364,80 | 103,82 |
| 10 000 | 1 151 767 | 347,34 | 227,81 | 8 683 | 102,09 | 1 | 26,15 | 116,56 |

La cola mayor alcanzó 2,70 veces el rendimiento y redujo el tiempo total un 63,0 %. Incluso su menor velocidad sin perfil superó la mayor de la cola pequeña en estas series. La mediana de muestras vacías fue cero en ambas. El resultado muestra una diferencia en recepción sin aislar una causa concreta de bloqueo. No demuestra una mejora equivalente con PostgreSQL, COPY o filas anchas. Verifica memoria y rendimiento en el destino real antes de adoptar el ajuste.

Las 48 cargas correctas coincidieron en huella y las cuatro pruebas de error conservaron 800 filas y revirtieron tres. Pasaron 76 pruebas Java, la prueba de muestreo, la integración y el diálogo SWT. Ejecuta `py -3.12 scripts/pdi/platform_output.py --batch-profile --rowset-size 10000` y repite con 1000. Conserva target/pdi-output/batch-profile.csv tras cada serie.

SHA-256 del ZIP `f419d01fc17a38d8e38777fd3ab37cc084b20e16693eae906b8228652837dc50`.

## 23.10 Capacidad de cola y tamaño del lote BATCH

Como punto de partida para esta carga, prueba una cola de 10 000 filas y un lote de 800. En Spoon abre las propiedades de una copia de la transformación (Ctrl+T), configura Rowset size y ajusta Batch size en Ferron Database Output. La cola se aplica a los enlaces entre pasos. El lote determina tanto el envío JDBC como la transacción del escritor dedicado cuando FERRON_JDBC_BATCH_LIMIT está vacío. El perfil y la copia de rangos se desactivaron. No se cambiaron los valores predeterminados del plugin.

[Resultados individuales](benchmark/output-matrix-23-10.csv). Windows, PDI 8.3, Java 8, heap de 256 a 512 MiB, CSV nativo, dos campos reordenados con conversión diferida y H2 en memoria. Dos JVM independientes. En cada una se calentó cada combinación con 100 000 filas y se midieron seis rondas con 400 003 filas por carga. Cada ronda impar usó un orden aleatorio reproducible y la siguiente invirtió el orden. La duración incluye la ejecución de la transformación y excluye la comprobación posterior de la tabla.

Medianas independientes de 12 cargas por combinación. La dispersión es la mediana de las desviaciones absolutas de velocidad respecto a su mediana, dividida por esa mediana y multiplicada por 100. El pico de heap se muestreó cada 10 ms para la JVM completa, incluido H2. Depende también de la recolección de basura y no mide la memoria exclusiva de la cola.

| Cola | Lote | Filas/s | Dispersión % | Tiempo ms | Pico heap MiB |
|---:|---:|---:|---:|---:|---:|
| 1000 | 200 | 502402 | 9.1 | 796.53 | 328.6 |
| 1000 | 800 | 407182 | 5.6 | 982.37 | 284.8 |
| 1000 | 2000 | 433500 | 7.2 | 922.75 | 237.7 |
| 5000 | 200 | 941610 | 12.3 | 425.03 | 377.7 |
| 5000 | 800 | 1131910 | 7.9 | 353.58 | 322.4 |
| 5000 | 2000 | 1060251 | 12.8 | 378.44 | 325.8 |
| 10000 | 200 | 1100566 | 5.5 | 363.50 | 320.5 |
| 10000 | 800 | 1137024 | 4.7 | 351.80 | 276.1 |
| 10000 | 2000 | 1107774 | 7.7 | 361.10 | 337.5 |
| 20000 | 200 | 1104973 | 3.0 | 362.00 | 282.0 |
| 20000 | 800 | 940613 | 13.5 | 425.26 | 336.5 |
| 20000 | 2000 | 1110589 | 4.4 | 360.23 | 324.9 |

La mayor mediana fue 10 000/800, con 2,79 veces la velocidad de 1 000/800. Su ventaja sobre 5 000/800 fue de solo 0,45 %. No ganó en ambas JVM por separado. Las mayores medianas individuales fueron 20 000/2 000 y 5 000/800. La menor dispersión relativa se observó con 20 000/200. El menor pico mediano de heap fue 1 000/2 000, con menor velocidad. Repite en la base de destino y con el ancho de fila real antes de adoptar un ajuste.

Las 144 cargas válidas coincidieron en huella. En los 24 errores intencionales por clave duplicada se conservó el primer lote y se revirtieron las tres filas finales. Para reproducir ejecuta dos veces `py -3.12 scripts/pdi/platform_output.py --batch-matrix` con JAVA_HOME y PDI_HOME configurados y guarda target/pdi-output/batch-matrix.csv después de cada ejecución. La prueba usa una transformación temporal y el ZIP de 23.9. Cada serie añade 12 filas de error esperado al informe tras las 72 cargas correctas.

## 23.11 Comparación en PostgreSQL con dos millones de clientes

[Resultados de la ronda](benchmark/output-postgres-23-11.csv). Windows, PDI 8.3, PostgreSQL 17.11 temporal en loopback y pgJDBC 42.2.5. Las cuatro transformaciones usaron Ferron CSV Input con FTB1, prefetch y bloques de 800, cola de 10 000, el mismo docs/customers.csv y tablas nuevas de doce columnas con clave primaria. Se midió desde trans.execute hasta waitUntilFinished, excluyendo la creación de tabla y la verificación. Una JVM nueva por modo y una ejecución por modo en el orden indicado. Filas/s = 2 000 000 000 / tiempo en ms.

| Salida | Tiempo (s) | Filas/s | Confirmación |
|---|---:|---:|---|
| Ferron BULK COPY | 30.587 | 65387 | Al final |
| Ferron BATCH | 47.667 | 41958 | Cada 800 filas |
| Table Output nativo | 35.357 | 56566 | Cada 800 filas |
| Ferron JDBC | 190.186 | 10516 | Cada 800 filas |

Table Output y BATCH usaron reWriteBatchedInserts=true. JDBC ejecutó una sentencia por fila. COPY continuo usó CSV, búfer de 256 KiB, sin doble búfer, un comando y una transacción. Transmitió 394 088 801 bytes en 1 504 escrituras. La frecuencia de confirmación cambia el comportamiento ante errores. Con confirmaciones parciales los lotes ya confirmados pueden permanecer en destino.

En esta ronda COPY tardó un 13,5 % menos que Table Output y BATCH un 34,8 % más. La diferencia no permite aislar el efecto de la cola ni establecer una ventaja general. Para medir ese efecto hay que alternar capacidades en PostgreSQL manteniendo fijo el modo y repetir las rondas. Se mantienen los valores predeterminados.

Cada destino contenía 2 000 000 de filas. Se verificó la misma huella SHA-256 de las doce columnas ordenadas por source_index, coincidente con la fase 21. Dos pruebas independientes de COPY continuo con 4 001 filas cada una, una con clave duplicada y otra con fecha inválida, revirtieron toda la carga.

Para reproducir desde PowerShell con JAVA_HOME y los dos plugins compilados, ejecuta `./scripts/pdi/postgres.ps1 -Csv docs/customers.csv -Phase2311`. El script crea un clúster aislado, comprueba su identificador antes de crear las tablas, guarda results.csv en el directorio de ejecución dentro de target y retira los datos del servidor temporal al finalizar. No requiere modificar Spoon.

## 23.12 Ajuste de Ferron BATCH frente a Table Output

Para esta carga de PostgreSQL, prueba Batch size de 10 000 en Ferron Database Output, modo BATCH, cola de 10 000 entre pasos y reWriteBatchedInserts=true en la conexión pgJDBC. Mantén FERRON_JDBC_BATCH_LIMIT vacío. El tamaño de entrada de Ferron CSV Input sigue en 800. La optimización es de configuración. No cambia el código de producción ni las transformaciones existentes.

[Mediciones de las dos rondas](benchmark/output-postgres-23-12.csv). Se repitió el entorno de 23.11 con el mismo ZIP, la misma entrada y tablas nuevas. Una JVM por carga y orden inverso en la segunda ronda. Cada celda de tiempo incluye la transformación completa sin la verificación posterior. La velocidad agregada es 4 000 000 filas divididas por la suma de segundos de ambas cargas.

| Paso | Lote | Ronda 1 (s) | Ronda 2 (s) | Media (s) | Filas/s agregadas |
|---|---:|---:|---:|---:|---:|
| Ferron BATCH | 800 | 34.783 | 32.187 | 33.4850 | 59728 |
| Ferron BATCH | 10000 | 31.983 | 28.810 | 30.3965 | 65797 |
| Table Output | 800 | 37.153 | 38.033 | 37.5930 | 53201 |
| Table Output | 10000 | 31.252 | 37.889 | 34.5705 | 57853 |

El lote mayor redujo el tiempo medio de Ferron un 9,2 % y los grupos de confirmación previstos de 2 500 a 200 por carga. Aumenta la cantidad de filas pendientes en memoria y la unidad de rollback. La prueba cambia a la vez el tamaño del envío y de la transacción, por lo que no puede separar sus efectos.

La desventaja de Ferron de 23.11 no se reprodujo con 800. A 10 000 el paso nativo fue más rápido en la primera ronda y Ferron en la segunda. La diferencia media del 12,1 % a favor de Ferron se basa en dos observaciones por configuración. No justifica cambiar valores predeterminados para otros escenarios.

wal_bytes mide el avance de pg_current_wal_insert_lsn() del clúster aislado durante la transformación, incluyendo actividad de fondo. El rango entre las ocho cargas fue inferior al 0,3 % del mínimo. No mide latencia de disco ni tráfico de red. Las ocho tablas coincidieron con la huella de referencia de 23.11. Las dos comprobaciones adicionales de rollback de COPY continuo dejaron cero filas y no forman parte de la comparación BATCH.

Para reproducir usa `./scripts/pdi/postgres.ps1 -Csv docs/customers.csv -Phase2312 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='`. El directorio temporal de ejecución en target conserva results.csv y un archivo wal-N.txt por carga, numerado en orden de ejecución desde 1. La instancia PostgreSQL de pruebas se detiene y se eliminan sus datos.

## 23.13 Tamaño de envío JDBC y frecuencia de commit

Para esta carga de PostgreSQL, usa Ferron BATCH con Batch size de 10 000 y FERRON_JDBC_BATCH_LIMIT sin definir. Esto permite enviar todo el lote en una llamada a executeBatch. Si el controlador necesita envíos menores, define FERRON_JDBC_BATCH_LIMIT=1000 para dividir cada transacción en diez llamadas. La variable no cambia las filas que se acumulan en Pentaho ni el alcance del rollback.

[Resultados y contadores](benchmark/output-postgres-23-13.csv). Mismo entorno y CSV de 23.12. Cola de 10 000, entrada FTB1 con prefetch y bloques de 800, reWriteBatchedInserts=true. El perfil BATCH estuvo activo en los seis casos para verificar las llamadas reales. Se repitieron las tres configuraciones en orden inverso. Los tiempos incluyen el perfil. No son directamente comparables con 23.12.

| Filas por envío | Filas por commit | Envíos / commits | Tiempo medio s | Filas/s agregadas | executeBatch s | commit s | Pico heap MiB | WAL MiB |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1000 | 1000 | 2000 / 2000 | 31.0425 | 64428 | 23.094 | 5.243 | 677.3 | 560.7 |
| 1000 | 10000 | 2000 / 200 | 30.8955 | 64734 | 20.541 | 7.377 | 658.8 | 560.8 |
| 10000 | 10000 | 200 / 200 | 27.6710 | 72278 | 21.691 | 3.006 | 666.0 | 561.2 |

Las columnas de tiempo de executeBatch y commit son promedios de las duraciones acumuladas por carga. El pico de heap corresponde al uso de la JVM muestreado aproximadamente cada 100 ms, promediado entre ejecuciones. WAL mide el avance del registro del clúster durante la carga. No mide la memoria del servidor ni su CPU. Las filas/s agregadas dividen cuatro millones entre la suma de segundos de cada pareja.

Con envíos de 1 000, confirmar cada 10 000 en lugar de cada 1 000 redujo el tiempo medio solo un 0,47 %, con resultados opuestos por ronda. Con confirmaciones de 10 000, pasar de envíos de 1 000 a 10 000 redujo el tiempo medio un 10,44 % y fue más rápido en ambas rondas. No se observaron ahorros claros de WAL. Se mantienen los valores predeterminados para otros controladores.

Las seis tablas coincidieron con la huella histórica. En la prueba BATCH adicional con límite de 1 000 y transacción de 10 000, la fila 4 001 duplicó una clave tras cuatro envíos completos. PostgreSQL devolvió 23505 y el destino quedó vacío. Ferron informó 4 001 filas revertidas, cero confirmadas y cero desconocidas.

Para reproducir usa `./scripts/pdi/postgres.ps1 -Csv docs/customers.csv -Phase2313 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='`. En results.csv, el sufijo de mode indica las filas por transacción y send_limit el máximo por envío. Los contadores batches y commits se verifican al ejecutar cada caso. La prueba usa el plugin existente sin cambiar la instalación.

## 23.14 Envíos JDBC adaptativos opcionales

La fase 23.16 sustituye las reglas iniciales de ajuste descritas en esta sección.

En Spoon abre Ferron Database Output y marca **Adaptive JDBC batches** debajo de Batch size. Se ofrece en BATCH y AUTO. Solo actúa si el modo seleccionado en ejecución es BATCH. JDBC individual y BULK ignoran la opción. El mensaje `Ferron adaptive JDBC batches enabled. Commit interval unchanged.` confirma la activación. No requiere FERRON_OUTPUT_PROFILE.

La opción comienza apagada en pasos nuevos y en transformaciones anteriores. Se guarda por paso en el KTR y en el repositorio con la clave `ferron_adaptive_batches` (Y/N). Al desmarcarla y guardar se recupera el envío fijo. La API Java permite optar por este comportamiento con `writer.enableAdaptiveBatches()` antes de escribir.

Con la casilla apagada no se crea el controlador adaptativo, no se consulta el heap y no se toman tiempos para adaptar envíos. Solo queda una comprobación de activación por envío, sin evaluación por fila. El perfil de diagnóstico, si se activa por separado, sigue tomando sus propias mediciones.

Con la casilla activa cada escritor empieza con el menor de Batch size y FERRON_JDBC_BATCH_LIMIT, si se definió. Evalúa únicamente envíos completos exitosos. La última fracción del lote no altera el ajuste. Los siguientes umbrales son experimentales.

- Si executeBatch tarda al menos 100 ms o la JVM usa al menos el 90 % de su heap máximo, el siguiente envío baja a la mitad, con un mínimo de 128 filas o el límite configurado si es menor.
- Tras tres envíos completos consecutivos de hasta 40 ms con uso de heap inferior al 75 %, el tamaño se duplica hasta el máximo configurado. En la zona intermedia conserva el tamaño y reinicia el contador de recuperación.
- La medición incluye toda la JVM y puede reflejar otros pasos. La política limita los parámetros acumulados por el controlador, sin reducir las filas pendientes de Pentaho. No cambia las confirmaciones, no reintenta errores ni altera el rollback.

En H2 se simuló una demora inicial de 120 ms. Para 512 filas con límite de envío de 256, el modo fijo envió 256 + 256 y el adaptativo 256 + 128 + 128. Se verificaron también los topes, la recuperación, el rollback, el XML y el diálogo SWT. AUTO eligió BATCH con CSV nativo y Ferron CSV Input. Pasaron 80 pruebas Java más las comprobaciones de integración. No se ha medido la ganancia en PostgreSQL ni probado un repositorio PDI externo. Mantén la opción apagada para cargas estables hasta comparar con tu controlador.

ZIP de pruebas `target/pdi-output/ferron-output.zip`, SHA-256 `04bbee02b3706a6956ed4fe048f52b12cf08b9b81157e0779895716143f94192`.

## 23.15 Comparación de envíos fijos y adaptativos en PostgreSQL

Para esta carga se recomienda mantener **Adaptive JDBC batches** desactivado. La política redujo el pico medio de heap en unos 11,6 MiB y aumentó la duración media un 7,85 %. Cada modo ganó una ronda. Con dos observaciones por modo no se puede atribuir una penalización estable al ajuste ni al coste de evaluar la política.

[Resultados por carga](benchmark/output-adaptive-23-15.csv). Windows, PDI 8.3, pgJDBC 42.2.5 y PostgreSQL 17 local aislado. Cada ejecución usó el ZIP de 23.14, una JVM nueva, una tabla nueva, los dos millones de filas de customers.csv, Ferron Input FTB1 con prefetch y bloques de 800, cola de 10 000, reWriteBatchedInserts=true, BATCH con límite de envío e intervalo de commit de 10 000. Se activó el perfil en ambos modos para contar llamadas. Orden fijo, adaptativo, adaptativo, fijo.

| Modo | Tiempo s | Filas/s | Envíos | Pico heap MiB | GC ms | WAL MiB | executeBatch s | commit s | P95 consulta µs |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Fijo | 29.6560 | 67440 | 200.0 | 659.4 | 232.0 | 560.5 | 22.184 | 4.381 | 447.5 |
| Adaptativo | 31.9835 | 62532 | 401.5 | 647.8 | 227.0 | 561.2 | 19.197 | 9.293 | 446.5 |

Las filas/s se calculan dividiendo cuatro millones por la suma de los tiempos de cada pareja. Las demás columnas son medias de dos ejecuciones. El tiempo de executeBatch y de commit es acumulado por carga. El pico de heap representa la JVM completa muestreada aproximadamente cada 100 ms. El WAL incluye actividad del clúster. No se midió la memoria del servidor.

El modo fijo hizo 200 envíos por carga. El adaptativo hizo 402 y 401, manteniendo 200 confirmaciones. El tiempo acumulado en executeBatch bajó, pero el de commit subió en promedio. La prueba no identifica la causa de esa variación. El ajuste cambia el número de llamadas y por ello no aísla el coste de las comprobaciones.

Se efectuaron 60 consultas indexadas de referencia por ejecución y una aproximadamente cada 100 ms durante la carga, sobre una tabla temporal de 10 000 claves en otra conexión. El CSV incluye número de muestras, mediana y percentil 95 de cada periodo. Se usó la posición superior de 0,95 × muestras en la lista ordenada. La diferencia de 1 µs entre los promedios de P95 bajo carga no demuestra una ventaja para consultas concurrentes. Esta sonda ligera no representa un servidor saturado.

Se verificaron ocho millones de filas en cuatro destinos y cada tabla coincidió con la huella de referencia. En cada modo se probó además un duplicado en la fila 4 001 con envíos de hasta 1 000 y confirmación cada 10 000. Se comprobó SQLState 23505, cero filas confirmadas y destino vacío.

Para reproducir usa `./scripts/pdi/postgres.ps1 -Csv docs/customers.csv -Phase2315 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='`. El directorio de la ejecución en target conserva results.csv y probe-N.csv para cada carga. La prueba verifica el modo activo mediante el registro, valida el número de commits y elimina el clúster de prueba. No requiere modificar Spoon.

## 23.16 Estabilización de los lotes adaptativos

La casilla **Adaptive JDBC batches** sigue apagada por defecto. No se agregaron controles por fila, cambios de XML ni mediciones al modo fijo. Cuando está activa y el modo efectivo es BATCH, cada escritor evalúa únicamente envíos completos exitosos. La política conserva su estado entre transacciones de la misma ejecución.

- Tres envíos consecutivos de al menos 100 ms reducen a la mitad el tamaño de envío. Una respuesta inferior a ese umbral corta la racha.
- Después de un cambio se ignoran cuatro envíos completos para decisiones de latencia. Luego se necesitan tres envíos consecutivos de hasta 40 ms con menos del 75 % del heap ocupado para duplicar el tamaño.
- Dos mediciones consecutivas con ocupación de heap de al menos el 90 % reducen a la mitad el envío incluso durante la estabilización. La memoria corresponde a toda la JVM.
- El mínimo sigue siendo 128 filas o el máximo configurado si es menor. El máximo respeta Batch size y FERRON_JDBC_BATCH_LIMIT. El intervalo de commit no cambia.

Pasaron 82 pruebas Java, las pruebas de integración y el diálogo SWT. En H2, al demorar 120 ms cada uno de los primeros tres envíos, el modo fijo envió cuatro bloques de 256. El adaptativo envió tres de 256 y dos de 128. Se verificaron por separado la interrupción de rachas, la memoria sostenida y los límites de recuperación.

### Validación con PostgreSQL 17

[Resultados por carga](benchmark/output-adaptive-23-16.csv). Se repitió el protocolo de 23.15 con el nuevo ZIP y el mismo comando `./scripts/pdi/postgres.ps1 -Csv docs/customers.csv -Phase2315 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='`. Dos cargas por modo, en orden fijo, adaptativo, adaptativo, fijo. Se usó el perfil en ambos modos. Cada carga confirmó 200 transacciones de 10 000 filas. Cada columna muestra la media de dos ejecuciones salvo la velocidad agregada. P95 corresponde a la consulta indexada de control durante la carga.

| Modo | Tiempo s | Filas/s | Envíos | Pico heap MiB | GC ms | WAL MiB | executeBatch s | commit s | P95 consulta µs |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Fijo | 28.7045 | 69675 | 200.0 | 659.8 | 213.0 | 560.4 | 20.708 | 4.776 | 421.0 |
| Adaptativo | 30.6055 | 65348 | 388.0 | 666.9 | 225.5 | 561.0 | 19.201 | 8.383 | 424.0 |

Los envíos adaptativos pasaron de 401,5 en la serie anterior a 388 en esta. Las series se ejecutaron en momentos distintos. En esta comparación directa el modo adaptativo tardó un 6,62 % más que el fijo y su pico medio de heap fue 7,1 MiB mayor. La segunda ronda favoreció al adaptativo por solo 129 ms. Se recomienda mantener el modo fijo para esta carga. Estas pruebas no demuestran una mejora general ni simulan presión sostenida de memoria en PostgreSQL.

Las cuatro tablas coincidieron con la huella histórica. Las dos pruebas de clave duplicada verificaron el rollback con cero filas almacenadas. Se retiró el clúster temporal. SHA-256 del ZIP `bd655d290aba931121fec3f04df7c3ad18a23fe03f0764b40878d1089d93040a`.

## 23.17 Estrés combinado de memoria, latencia y contención en PostgreSQL

[Mediciones por carga](benchmark/output-stress-23-17.csv). Se usó el ZIP de 23.16 sin modificar el plugin. Windows, PDI 8.3, PostgreSQL 17 local aislado, CSV de dos millones de clientes, BATCH con límite e intervalo de confirmación de 10 000, cola de 10 000, perfil activo y bloques de entrada de 800. Cada carga arrancó en una JVM nueva con -Xmx256m, frente a los 2 048 MiB de la fase anterior.

Tres conexiones compitieron por el mismo bloqueo transaccional de PostgreSQL y lo retuvieron unos 8 ms por consulta. En cada índice múltiplo de 10 000 un trigger de la tabla aislada adquirió ese bloqueo y añadió una espera rotatoria de 0, 20, 40 o 60 ms. Se introdujo latencia en el servidor, visible desde JDBC. No se modificó el controlador ni se simuló pérdida de red. Se registraron 8 494 consultas de los tres clientes y hubo al menos una sesión bloqueada en las 1 796 muestras. Se saturó ese recurso compartido. Las muestras incluyen los clientes de estrés y no demuestran saturación global ni que el escritor estuviera bloqueado siempre.

| Orden | Modo | Tiempo s | Envíos | Pico de executeBatch ms | P95 consulta antes / durante µs |
|---:|---|---:|---:|---:|---:|
| 1 | Fijo | 48,700 | 200 | 243,65 | 503 / 391 |
| 2 | Adaptativo | 47,435 | 401 | 211,49 | 595 / 375 |
| 3 | Adaptativo | 47,725 | 411 | 210,90 | 560 / 360 |
| 4 | Fijo | 49,987 | 200 | 4 060,38 | 549 / 402 |

| Modo | Tiempo s | Filas/s | Envíos | Pico heap MiB | GC ms | WAL MiB | executeBatch s | commit s | P95 consulta µs |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Fijo | 49.3435 | 40532 | 200.0 | 194.4 | 2290.5 | 560.8 | 37.277 | 8.386 | 396.5 |
| Adaptativo | 47.5800 | 42034 | 406.0 | 196.3 | 1966.5 | 561.9 | 36.553 | 7.269 | 367.5 |

Se muestran medias por modo y velocidad agregada como en 23.16. El adaptativo tardó un 3,57 % menos, con un pico medio de heap 1,9 MiB mayor. El GC acumulado bajó un 14,1 %. La llamada de 4,06 s en la última carga fija supera la diferencia acumulada de 3,527 s entre los dos modos. Se conservó esa medición. Con dos rondas y tres factores combinados no se puede atribuir una ventaja estable al algoritmo ni identificar qué factor la produjo. La consulta indexada de control usa una tabla independiente y no compite por el bloqueo. El pico de heap de la JVM se muestreó aproximadamente cada 100 ms. Limitar el heap no garantiza haber activado el umbral del 90 % de la política.

Las cuatro tablas coincidieron con la huella histórica y las cuatro ejecuciones hicieron 200 commits cada una. Después de las cargas, dos pruebas adicionales sin contención inyectada verificaron el rollback ante una clave duplicada y cero filas almacenadas. Se eliminó el clúster temporal. Se recomienda conservar el modo fijo como predeterminado y repetir por separado los factores antes de activar el ajuste en producción.

Reproducción con `./scripts/pdi/postgres.ps1 -Csv docs/customers.csv -Phase2317 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='`. El directorio de ejecución bajo target conserva results.csv, las sondas probe-N.csv y los registros de cada paso. En el CSV publicado, queries cuenta las consultas de estrés, blockedSessions suma sesiones bloqueadas por muestra, withBlockers cuenta muestras con bloqueos y observations el total de muestras.

## 23.18 Pruebas independientes de memoria, latencia y contención

[Resultados por ejecución](benchmark/output-stress-23-18.csv). Windows, Java 8, PDI 8.3 y PostgreSQL 17 temporal local. Se usó el paquete de 23.16 sin cambiar la política. Cada carga leyó los dos millones de filas de docs/customers.csv con FTB1, prefetch y bloques de 800. Cola de 10 000, modo BATCH, envíos de hasta 10 000, confirmaciones cada 10 000, reWriteBatchedInserts y perfil activos. Cada prueba arrancó una JVM nueva y escribió en una tabla vacía con clave primaria. La segunda ronda invirtió el orden de los escenarios y de los modos.

Todas las tablas usaron un trigger en los índices múltiplos de 10 000. La sonda de consultas indexadas de 23.15 se mantuvo en los cuatro escenarios.

- Referencia con -Xmx2048m y trigger sin demora ni bloqueo.
- Heap limitado con -Xmx256m como único cambio.
- Latencia con -Xmx2048m y pausas de 0, 20, 40 y 60 ms en rotación dentro del trigger. Se simula demora en el servidor, sin alterar el controlador ni la red.
- Contención con -Xmx2048m y tres conexiones adicionales que compiten por el mismo bloqueo transaccional que toma el trigger. Cada cliente mantiene el bloqueo unos 8 ms por consulta. El trigger no añade pausas artificiales. Las 8 340 consultas de estrés produjeron bloqueos en las 1 492 observaciones de este escenario y en ninguna de las 3 851 observaciones restantes. El conteo abarca todas las sesiones, no solo al escritor.

| Escenario | Modo | Ronda 1 s | Ronda 2 s | Media s | Filas/s | Envíos | Pico heap MiB | GC ms | P95 consulta µs |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Referencia | Fijo | 37.323 | 31.050 | 34.1865 | 58503 | 200.0 | 659.7 | 232.5 | 414.5 |
| Referencia | Adaptativo | 31.254 | 29.969 | 30.6115 | 65335 | 397.0 | 657.0 | 228.0 | 454.5 |
| Heap limitado | Fijo | 29.775 | 36.697 | 33.2360 | 60176 | 200.0 | 196.3 | 2284.0 | 447.0 |
| Heap limitado | Adaptativo | 26.726 | 33.323 | 30.0245 | 66612 | 389.5 | 182.2 | 1885.5 | 432.5 |
| Latencia | Fijo | 40.311 | 38.689 | 39.5000 | 50633 | 200.0 | 657.5 | 259.5 | 427.5 |
| Latencia | Adaptativo | 39.639 | 40.752 | 40.1955 | 49757 | 397.0 | 646.3 | 252.5 | 417.0 |
| Contención | Fijo | 37.985 | 39.465 | 38.7250 | 51646 | 200.0 | 651.2 | 269.0 | 394.5 |
| Contención | Adaptativo | 34.944 | 47.357 | 41.1505 | 48602 | 397.0 | 650.0 | 267.0 | 389.5 |

Filas/s se calcula sobre cuatro millones de filas y el tiempo acumulado de ambas rondas. Envíos, pico de heap de la JVM, tiempo de recolección y P95 de la consulta de control son medias de dos mediciones. La comprobación de los datos se ejecuta fuera del tiempo de carga. Todos los casos realizaron 200 commits y las 16 tablas coincidieron con la huella histórica. Dos pruebas adicionales de clave duplicada sin estrés inyectado dejaron cero filas tras el rollback.

En referencia y con heap limitado el adaptativo tardó un 10,46 % y un 9,66 % menos respectivamente y ganó las dos rondas. Con 256 MiB el pico medio bajó de 196,3 a 182,2 MiB. Las llamadas más largas a executeBatch en modo fijo con memoria limitada duraron 3,668 y 2,726 s, frente a 0,138 y 0,591 s en adaptativo. La muestra no demuestra que la presión de memoria haya disparado el ajuste. Los picos se muestrearon cada 100 ms aproximadamente.

Con latencia y con contención cada modo ganó una ronda. El adaptativo tardó en promedio un 1,76 % y un 6,26 % más respectivamente. Una pausa de 2,794 s en el segundo caso adaptativo con contención contribuyó a la variación. La referencia difiere de 23.16 incluso con el mismo paquete. Conviene probar la opción con memoria limitada y mantener el modo fijo por defecto hasta disponer de más repeticiones en el entorno de destino.

Para repetir desde la raíz con JAVA_HOME configurado y ambos plugins compilados, ejecuta los siguientes comandos. Sustituye el directorio por la ruta indicada en Isolated run. El exportador comprueba la matriz, las huellas, las confirmaciones, la actividad de los clientes y los resultados del rollback antes de escribir stress.csv en ese directorio.

```powershell
./scripts/pdi/postgres.ps1 -Csv docs/customers.csv -Phase2318 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='
py -3.12 scripts/pdi/export_stress.py target/ferron_ID
```

## 23.19 Estrategias de ajuste de lotes JDBC

En Ferron Database Output, el selector **Adaptive JDBC batches** sustituye a la casilla anterior. Se habilita en BATCH y AUTO y solo actúa cuando el modo efectivo es BATCH. El intervalo de commit se conserva y el tamaño de envío respeta `FERRON_JDBC_BATCH_LIMIT`.

| Estrategia | Cuándo reduce el envío a la mitad |
| --- | --- |
| OFF (predeterminada) | Mantiene el tamaño fijo sin medir memoria ni latencia para el ajuste. |
| MEMORY | Dos lecturas consecutivas con al menos el 90 % del heap máximo de la JVM en uso. |
| LATENCY | Tres llamadas consecutivas a `executeBatch()` de 100 ms o más. |
| BALANCED | Cualquiera de las dos condiciones. |

Solo se evalúan envíos completos. El mínimo es 128 filas o el máximo configurado si es inferior. Tras un cambio, se esperan cuatro envíos antes de evaluar la latencia y la recuperación. La presión de memoria puede reducir el lote durante esa espera. Tres envíos consecutivos favorables duplican el tamaño hasta el límite. MEMORY requiere menos del 75 % de heap usado, LATENCY requiere 40 ms o menos y BALANCED exige ambas condiciones. El perfil opcional `FERRON_OUTPUT_PROFILE` sigue siendo independiente.

El XML y el repositorio de Pentaho guardan `ferron_adaptive_strategy`. Si falta, la casilla antigua `ferron_adaptive_batches` con valor Y activa BALANCED y N o ausencia activa OFF. Las versiones que solo leen la casilla interpretan MEMORY y LATENCY como BALANCED.

En Windows pasaron 84 pruebas Maven y la integración con PDI 8.3, H2, CSV nativo, Ferron CSV y el diálogo SWT. Con 1 024 filas y tres envíos iniciales lentos simulados, OFF y MEMORY enviaron cuatro lotes de 256. LATENCY y BALANCED enviaron tres de 256 y dos de 128. Todos confirmaron las 1 024 filas. La fase 23.20 compara las estrategias en PostgreSQL. Queda pendiente validar el guardado en un repositorio externo.

## 23.20 Estrategias JDBC bajo carga en PostgreSQL 17

[Resultados de las 32 cargas](benchmark/output-stress-23-20.csv). Windows, PDI 8.3, Java 8, PostgreSQL temporal local y Ferron Database Output en BATCH. Cada carga procesó dos millones de filas de customers.csv con FTB1, prefetch y bloques de 800. Se invirtió el orden en la segunda ronda. Los 64 millones de filas acumulados reprodujeron la huella de referencia en cada carga. Cada ejecución hizo 200 commits de 10 000 filas y generó entre 587,2 y 588,9 MB de WAL. Las cuatro pruebas adicionales de clave duplicada revirtieron 4 001 filas por estrategia y dejaron cero almacenadas.

- baseline usa 2 048 MiB de heap máximo.
- heap limita la JVM a 256 MiB.
- latency añade esperas de 0, 20, 40 o 60 ms cada 10 000 filas mediante un trigger.
- contention usa tres clientes que compiten por un bloqueo asesor de PostgreSQL.

Las columnas R1 y R2 miden segundos por transformación. El rendimiento divide dos millones de filas entre el tiempo medio. Las últimas cuatro columnas promedian los envíos JDBC, el pico muestreado del heap de Java, el tiempo de recolección de basura y el percentil 95 de una consulta indexada de control en otra tabla durante la carga. El heap excluye la memoria del servidor PostgreSQL.

| Escenario | Modo | R1 s | R2 s | Media s | Filas/s | Envíos | Heap MiB | GC ms | p95 µs |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | OFF | 28.101 | 36.872 | 32.4865 | 61564 | 200 | 667.3 | 241 | 462 |
| baseline | MEMORY | 31.720 | 31.915 | 31.8175 | 62858 | 200 | 660.0 | 220 | 426 |
| baseline | LATENCY | 28.047 | 27.907 | 27.9770 | 71487 | 397 | 650.7 | 235 | 453.5 |
| baseline | BALANCED | 30.934 | 31.057 | 30.9955 | 64525 | 397 | 658.6 | 222.5 | 427.5 |
| heap | OFF | 30.025 | 32.374 | 31.1995 | 64104 | 200 | 196.0 | 2237.5 | 469 |
| heap | MEMORY | 30.532 | 32.872 | 31.7020 | 63088 | 200 | 201.5 | 2314 | 463 |
| heap | LATENCY | 31.133 | 30.305 | 30.7190 | 65106 | 397 | 198.9 | 1892.5 | 456 |
| heap | BALANCED | 32.091 | 32.323 | 32.2070 | 62098 | 397 | 193.6 | 1888 | 433 |
| latency | OFF | 37.754 | 39.555 | 38.6545 | 51740 | 200 | 600.2 | 267.5 | 392 |
| latency | MEMORY | 37.925 | 38.781 | 38.3530 | 52147 | 200 | 662.8 | 247.5 | 456.5 |
| latency | LATENCY | 40.023 | 41.638 | 40.8305 | 48983 | 397 | 654.6 | 248 | 414 |
| latency | BALANCED | 38.315 | 41.280 | 39.7975 | 50254 | 397 | 661.7 | 249.5 | 420.5 |
| contention | OFF | 38.947 | 39.714 | 39.3305 | 50851 | 200 | 664.6 | 258 | 389 |
| contention | MEMORY | 45.056 | 39.221 | 42.1385 | 47463 | 200 | 647.7 | 251 | 389 |
| contention | LATENCY | 40.163 | 41.674 | 40.9185 | 48878 | 397 | 666.3 | 254.5 | 383 |
| contention | BALANCED | 38.419 | 42.647 | 40.5330 | 49343 | 397 | 651.9 | 250 | 375.5 |

Mantener OFF como valor inicial. LATENCY obtuvo el menor tiempo medio en baseline y heap, pero con demoras inducidas tardó un 5,6 % más que OFF. MEMORY mantuvo los mismos 200 envíos que OFF en todas las cargas. BALANCED redujo el tiempo medio de GC un 15,6 % con heap limitado frente a OFF, aunque la transformación tardó un 3,2 % más. Con dos rondas por combinación y variación entre ejecuciones, conviene repetir con la carga real antes de cambiar la configuración.

Para reproducir en Windows con los plugins compilados, ejecutar desde la raíz y sustituir la ruta del segundo comando por el directorio indicado en el registro.

```powershell
.\scripts\pdi\postgres.ps1 -Csv docs/customers.csv -Phase2320 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='
py -3.12 scripts/pdi/export_stress.py target/ferron_ID
```

## 23.21 Referencia dinámica de latencia JDBC

LATENCY y BALANCED aprenden el ritmo de cada escritor sin cambiar la configuración guardada. OFF sigue como predeterminado. MEMORY conserva la política de heap. El escritor solo evalúa envíos completos y mantiene independientes el límite de envío y el intervalo de commit.

1. Se toma la mediana de los primeros cinco tiempos por fila. Durante el aprendizaje, BALANCED sigue atendiendo la presión de memoria.
2. El tiempo esperado es la referencia por fila multiplicada por las filas del envío. Al tamaño máximo, cada muestra sin presión de memoria detectada y por debajo del umbral de lentitud actualiza la referencia con un peso de 1/8.
3. Tres envíos consecutivos de al menos el doble del tiempo esperado y de al menos 100 ms reducen el lote a la mitad. La referencia se conserva mientras el tamaño está reducido.
4. Tras cuatro envíos de estabilización, tres tiempos consecutivos de hasta el mayor entre 40 ms y el 125 % del tiempo esperado permiten duplicar el lote hasta el límite. BALANCED requiere también que el heap usado esté por debajo del 75 %.

Una demora constante desde el arranque puede formar parte de la referencia. El algoritmo detecta deterioros relativos y no identifica la causa de una espera. Las pruebas automatizadas cubren el arranque con valores extremos, la deriva gradual, la duplicación sostenida del tiempo y la recuperación. Pasaron 87 pruebas Maven y la integración con H2, PDI 8.3 y SWT.

### Comparación con PostgreSQL 17

[Resultados por ejecución](benchmark/output-stress-23-21.csv). Se repitió el protocolo y los comandos de 23.20 con el paquete nuevo. R1, R2 y media se expresan en segundos. Envíos, pico de heap, tiempo de GC y p95 de la consulta de control son promedios de las dos rondas.

| Escenario | Modo | R1 s | R2 s | Media s | Filas/s | Envíos | Heap MiB | GC ms | p95 µs |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| baseline | OFF | 32.927 | 29.484 | 31.2055 | 64091 | 200 | 657.6 | 258 | 459 |
| baseline | MEMORY | 38.566 | 38.647 | 38.6065 | 51805 | 200 | 661.7 | 228 | 426 |
| baseline | LATENCY | 28.855 | 36.925 | 32.8900 | 60809 | 200 | 660.9 | 225 | 460.5 |
| baseline | BALANCED | 34.438 | 32.690 | 33.5640 | 59588 | 200 | 664.9 | 247.5 | 473 |
| heap | OFF | 37.331 | 42.819 | 40.0750 | 49906 | 200 | 198.9 | 2030.5 | 437.5 |
| heap | MEMORY | 35.440 | 32.574 | 34.0070 | 58811 | 200 | 197.3 | 2239.5 | 456 |
| heap | LATENCY | 26.560 | 38.198 | 32.3790 | 61768 | 200 | 198.8 | 2196.5 | 443.5 |
| heap | BALANCED | 29.650 | 36.809 | 33.2295 | 60187 | 202 | 200.3 | 2065 | 459 |
| latency | OFF | 41.374 | 40.733 | 41.0535 | 48717 | 200 | 658.8 | 257.5 | 417 |
| latency | MEMORY | 37.639 | 55.237 | 46.4380 | 43068 | 200 | 656.9 | 267.5 | 409 |
| latency | LATENCY | 36.355 | 50.476 | 43.4155 | 46066 | 200 | 657.5 | 268 | 447.5 |
| latency | BALANCED | 39.911 | 53.440 | 46.6755 | 42849 | 200 | 550.8 | 305 | 446 |
| contention | OFF | 40.731 | 76.902 | 58.8165 | 34004 | 200 | 588.6 | 290.5 | 387.5 |
| contention | MEMORY | 42.122 | 53.883 | 48.0025 | 41664 | 200 | 576.1 | 260.5 | 391 |
| contention | LATENCY | 39.316 | 41.081 | 40.1985 | 49753 | 200 | 663.0 | 255 | 377 |
| contention | BALANCED | 49.499 | 39.009 | 44.2540 | 45194 | 200 | 654.2 | 256 | 387 |

Las 32 cargas conservaron la huella de referencia y los 200 commits por dos millones de filas. Las cuatro pruebas de clave duplicada dejaron cero filas almacenadas. LATENCY y BALANCED pasaron de 6 352 a 3 204 envíos acumulados (49,56 % menos). Solo BALANCED con heap limitado en la segunda ronda hizo 204 envíos. El perfil no permite atribuir ese ajuste a una señal concreta.

El tiempo acumulado de LATENCY pasó de 280,890 a 297,766 s y el de BALANCED de 287,066 a 315,446 s. OFF también pasó de 283,342 a 342,301 s. La variación entre rondas y entre sesiones impide atribuir el cambio de velocidad al algoritmo. Se mantiene OFF por defecto. Para aislar el efecto sobre el rendimiento conviene alternar las dos versiones en una misma sesión e introducir una demora sostenida después del aprendizaje.

## 23.22 Comparación directa de latencia

[Mediciones de 36 cargas y validación final](benchmark/output-latency-23-22.csv). PDI 8.3, PostgreSQL 17 temporal, Java 8, BATCH con LATENCY, 10 000 filas por commit. Se instrumentaron copias aisladas de las políticas de 6dc4dc2 y 988e056 con la misma traza por envío completo. La muestra contiene las primeras 250 000 filas de customers.csv. Se alternó el orden por pareja y ronda en una misma instancia con JVM separadas. Cada versión procesó 4,5 millones de filas en tres rondas por escenario. Todas las cargas de muestra coincidieron en huella y confirmaron 25 transacciones cada una.

| Escenario | Mediana 23.20 (s) | Mediana 23.21 (s) |
|---|---:|---:|
| Normal | 4.354 | 4.124 |
| Heap de 256 MiB | 4.651 | 4.594 |
| Demora progresiva | 7.761 | 13.095 |
| Saturación repentina | 10.432 | 10.739 |
| Contención con tres clientes | 5.393 | 4.837 |
| Recuperación | 6.657 | 5.988 |
| Suma de medianas | 39.248 | 43.377 |

El heap máximo fue de 2 048 MiB salvo en la prueba de memoria. A partir de la fila 70 000, un trigger añadió 20 ms más cada 10 000 filas en la prueba progresiva y 350 ms cada 10 000 en la repentina. En recuperación, la demora de 350 ms solo se aplicó entre las filas 70 000 y 120 000 inclusive.

- 23.21 ganó cuatro escenarios y redujo los envíos acumulados de 817 a 513 (37,2 %). La mediana del pico de heap muestreado pasó de 269,1 a 275,6 MiB.
- En la rampa, 23.21 mantuvo el lote completo en las tres rondas. 23.20 ya lo había reducido antes de empezar la demora. La diferencia de 5,334 s en este escenario decidió el resultado. Con solo tres rondas y variaciones importantes, conviene mantener OFF como predeterminado.
- Ante la demora repentina, 23.21 redujo a 5 000 en la fila 90 000. La mediana fue 1 456 ms desde la fila 60 000. En recuperación volvió a 10 000 en la fila 135 000, mediana de 198 ms desde la fila 120 000. 23.20 no recuperó el tamaño inicial en esas tres cargas. En el CSV, los tiempos vacíos indican que no se observó la transición en la ventana correspondiente. La traza expresa fila acumulada y nuevo tamaño.
- 23.20 obtuvo la menor suma de medianas. La fila final del CSV corresponde a su validación normal con dos millones de filas en 32,299 s, 61 921 filas/s, 393 envíos, 200 commits y la huella histórica esperada. Solo se evaluó a gran escala la versión seleccionada.
- Se verificaron clave duplicada (23505) y cancelación de consulta durante la escritura (57014) en ambas versiones. Cada caso revirtió 4 001 filas y dejó cero almacenadas. La primera serie repitió la clave duplicada de 23.21. Tras corregir el orden se repitieron los cuatro casos en otra instancia aislada.

### Reproducción

Con los plugins compilados y los dos commits disponibles en Git, ejecutar desde la raíz. Sustituir la carpeta por la indicada al iniciar. El exportador admite como segundo argumento opcional la carpeta de otra serie de reversión obtenida con `-RollbackOnly2322`.

```powershell
.\scripts\pdi\postgres.ps1 -Csv docs/customers.csv -Phase2322 -ExpectedDigest 'AAJl1ReRlW073kKTQdBgnSvqQxBkSqajLQCjkUsSQHE='
py -3.12 -B scripts/pdi/export_latency.py target/ferron_ID
```

## 24. Validación opcional de longitud

**Estado** — 24.1 y 24.2 implementadas y probadas con H2 en Windows. Las fases 24.3 a 24.8 están pendientes. La versión actual sigue enviando las filas al escritor sin descartarlas.

El objetivo es impedir que una cadena demasiado larga en una columna seleccionada haga fallar un lote completo. La opción estará desactivada por defecto, también al abrir transformaciones antiguas. Con la opción activa, Ferron recorrerá los campos seleccionados en el orden del mapeo. **El primer campo inválido descarta la fila completa y termina inmediatamente su validación.** Se contará un único rechazo y se conservará únicamente la primera causa. La fila siguiente seguirá su curso. No se recortarán valores ni se reintentará la fila.

### Flujo previsto

```mermaid
flowchart TD
    A[Recibir fila de Pentaho] --> B{¿Validación activa?}
    B -- No --> G[Agregar al lote]
    B -- Sí --> C{¿Quedan campos seleccionados con límite aplicable?}
    C -- No --> G
    C -- Sí --> D[Leer el siguiente campo del mapeo]
    D --> E{¿Excede el límite?}
    E -- No --> C
    E -- Sí --> F[Detener la validación y contar un rechazo]
    F --> H[Registrar solo la primera causa]
    H --> I{¿Hay flujo de errores configurado?}
    I -- Sí --> J[Enviar la fila una vez al flujo de errores]
    I -- No --> K[Descartar la fila]
    J --> L[Continuar con la siguiente fila]
    K --> L
    G --> M[Escribir por JDBC o BULK cuando corresponda]
    M --> L
```

Ejemplo de aceptación: si el nombre admite 50 caracteres y recibe 65, se rechaza esa fila sin evaluar el apellido ni el correo. Si los otros 9 999 registros son válidos, los 9 999 pueden llegar al escritor. La base de datos sigue aplicando sus restricciones, incluidas las que queden fuera de la validación de longitud.

### Plan de implementación

| Fase | Entrega | Cómo verificarla |
|---|---|---|
| 24.1 | Obtener nombre, tipo JDBC, tipo nativo y longitud de texto desde JDBC o caché. | Los metadatos directos y guardados entregan el mismo límite y respetan el orden de mapeo. |
| 24.2 | Mostrar tipo y longitud en la tabla de Spoon. Añadir una casilla global y selección por columna. | Get fields muestra longitudes conocidas. Las transformaciones anteriores se abren con la opción apagada. |
| 24.3 | Preparar una vez los campos seleccionados y validar antes de agregar al lote. | Un segundo campo instrumentado nunca se consulta tras fallar el primero. Con la opción apagada se omite el recorrido. |
| 24.4 | Integrar el flujo de errores de Pentaho cuando esté configurado. | Emitir una sola fila por rechazo con código, columna, límite y longitud observada. |
| 24.5 | Aplicar el mismo descarte en JDBC, BATCH y BULK. | Una fila inválida al inicio, en medio o al final queda fuera del lote. Probar también un lote completamente inválido y evitar truncar la tabla por una fila rechazada. |
| 24.6 | Acumular advertencias por primera columna fallida y mostrar un resumen. | Sin errores del destino, recibidas = aceptadas + rechazadas. Evitar mensajes por fila y valores sensibles. |
| 24.7 | Verificar las unidades de longitud por controlador y motor. | Probar acentos, emojis, cadenas multibyte, límites exactos y tipos sin límite. Omitir reglas cuya unidad no se pueda determinar con seguridad. |
| 24.8 | Medir el costo con 250 000 filas por carga. | Comparar opción apagada, activa sin errores y activa con rechazos. Verificar conteos, contenido, memoria y velocidad. |

### 24.1 Metadatos de destino

`Destination.columns` obtiene los datos mediante la consulta existente sin filas. `DestinationColumn` conserva nombre, código JDBC, nombre del tipo del controlador, precisión, escala y nulabilidad. `textLength()` devuelve una longitud opcional a partir de la precisión de tipos de texto reconocidos de las familias CHAR, VARCHAR, NCHAR y NVARCHAR. Una longitud informada por JDBC todavía requiere confirmar cómo la mide el motor.

Los tipos numéricos, fechas, binarios, LOB, TEXT, nombres desconocidos, precisiones no positivas y el marcador Integer.MAX_VALUE quedan sin límite utilizable. Un controlador puede informar una precisión sintética para columnas sin límite. Esta fase no usa esa cifra para rechazar registros.

`TableMetadataCache.Lookup.resolveColumns` conserva el orden de destino y reutiliza el XML de versión 1 sin etiquetas nuevas. Una caché reutilizable evita la consulta salvo cuando se solicita comprobar el esquema o truncar la tabla. Sin esa comprobación, un cambio externo de longitud puede dejar la caché desactualizada hasta refrescarla. El camino de escritura que solo necesita los códigos JDBC se conserva.

Las pruebas separadas en `TableMetadataCacheTest` cubren VARCHAR(35), CHAR(7), DECIMAL(12,2), fecha, CLOB, binario, metadatos opcionales ausentes, mapeo invertido, lectura de XML y cambios de VARCHAR(50) a VARCHAR(70). Se probó la integración en PDI 8.3 con Java 8 y H2. Queda pendiente la comprobación con controladores de otros motores.

### 24.2 Tabla de mapeo y selección de columnas

**Esta versión guarda la configuración. El descarte de filas por longitud se implementará en la fase 24.3.** La casilla de validación del esquema al ejecutar sigue siendo independiente.

1. Abre Ferron Database Output y selecciona conexión, esquema y tabla.
2. Usa **Get fields** para reconstruir los mapeos por nombre. Si ya tienes mapeos manuales, usa **Refresh metadata** para actualizar los tipos y longitudes sin reemplazarlos. Funciona también con la caché desactivada.
3. Activa **Enable field length validation** y marca **Validate** en cada columna deseada. Solo se habilitan las casillas de texto con longitud conocida y campo de entrada asignado. Desactivar la casilla general conserva las selecciones individuales.
4. Pulsa **OK** para guardar. **Cancel** descarta los cambios del diálogo.

| Database column | Input field | Data type | Length | Validate |
|---|---|---|---:|---|
| ID | id | INTEGER | | Deshabilitada |
| LABEL | name | VARCHAR | 100 | Seleccionable |

El tipo y la longitud son de solo lectura. El nombre del tipo depende del controlador. Una celda de longitud vacía indica que no hay un límite de texto utilizable. Si existe una instantánea, el diálogo muestra sus datos al abrirse. Sin caché, usa **Refresh metadata** para recuperar las longitudes y habilitar las casillas. Cambiar el destino limpia los datos y selecciones del destino anterior.

La etiqueta `ferron_length_validation` del KTR y el atributo de repositorio del mismo nombre guardan la opción general y las columnas elegidas por nombre de destino. Las transformaciones antiguas se abren con la opción desactivada. Las columnas sin entrada se omiten al guardar.

Se probaron en Windows con PDI 8.3, Java 8 y H2 la carga repetida, el refresco de mapeos, la selección por tipo, la reapertura con caché, la cancelación y la persistencia en KTR. Se probó la serialización del atributo de repositorio sin conectar un repositorio externo.

## Revisión antes de cerrar cada fase

1. Revisar las dependencias y los principios SOLID aplicables al cambio.
2. Ejecutar las pruebas del módulo y los contratos afectados. Registrar qué entornos se probaron y cuáles quedaron pendientes.
3. Documentar opciones nuevas y compatibilidad de transformaciones guardadas. Conservar los valores explícitos del usuario.
4. Actualizar el estado de la fase solo cuando haya evidencia de sus criterios de aceptación.
