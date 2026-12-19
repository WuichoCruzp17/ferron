# Ferron Database Output · Fase 22

**Estado** - Fases 22.1 a 22.6.3 completadas. Las fases 22.7 a 22.11 siguen pendientes.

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
| 22.7 | MySQL y MariaDB | Validar cada controlador por separado. Probar carga masiva con permisos habilitados y restringidos sin cambiar la configuración de seguridad del servidor. |
| 22.8 | SQL Server y Oracle | Validar Bulk Copy y escritura por arreglos cuando el controlador lo permita. Comparar con JDBC y registrar límites de tipos y versiones. |
| 22.9 | Operaciones por clave | Añadir UPDATE, UPSERT y DELETE. Probar claves simples y compuestas, ausencia de claves y estrategias MERGE solo en motores compatibles. |
| 22.10 | Compatibilidad multiplataforma | Probar el mismo JAR en Windows, Linux y macOS con Spoon y Pan. Registrar versiones de Java, PDI y controladores. Incluir Java 8 y versiones posteriores compatibles con cada PDI. |
| 22.11 | Rendimiento y distribución | Publicar medianas, huellas de datos, rechazos, memoria y comportamiento ante fallos. Validar instalación independiente de `ferron-output.zip` y regresiones del plugin de entrada. |

## Revisión antes de cerrar cada fase

1. Revisar las dependencias y los principios SOLID aplicables al cambio.
2. Ejecutar las pruebas del módulo y los contratos afectados. Registrar qué entornos se probaron y cuáles quedaron pendientes.
3. Documentar opciones nuevas y compatibilidad de transformaciones guardadas. Conservar los valores explícitos del usuario.
4. Actualizar el estado de la fase solo cuando haya evidencia de sus criterios de aceptación.
