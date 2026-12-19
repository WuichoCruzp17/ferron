# Carga de clientes en PostgreSQL con Pentaho

Estas cinco transformaciones leen un CSV de 12 columnas con **Ferron CSV Input**
y escriben en `public.ferron_customers_stage`. Usan FTB1, lectura anticipada,
lotes de 500 (650 en CustomersFerronOutput y CustomersContinuousCopy), una copia por paso y validación estricta. El JSON está incluido
en cada KTR. No hay credenciales guardadas ni operaciones de truncado.

| Transformación | Cuándo elegirla |
| --- | --- |
| [CustomersContinuousCopy.ktr](CustomersContinuousCopy.ktr) | Ferron Database Output 22.6.1 con BULK y Stream commit = 0. Una sola transacción para toda la carga. Requiere conexión individual. |
| [CustomersFerronOutput.ktr](CustomersFerronOutput.ktr) | Requiere Ferron Database Output 22.6 y el JDBC de PostgreSQL de PDI. AUTO selecciona COPY para este esquema. Confirma cada 10 000 filas con una conexión individual. |
| [CustomersBatch.ktr](CustomersBatch.ktr) | Para trabajar con el paso estándar Table Output. Activa los lotes JDBC, `reWriteBatchedInserts=true` y commit de 10 000 filas. |
| [CustomersBufferedCopy.ktr](CustomersBufferedCopy.ktr) | Para cargar el archivo en una transacción con COPY y comprobar el recuento antes del commit. Requiere el paso User Defined Java Class y el controlador JDBC de PostgreSQL. |
| [CustomersCopy.ktr](CustomersCopy.ktr) | Para usar PostgreSQL Bulk Loader de PDI en modo INSERT con COPY FROM STDIN. |

## Primera ejecución en Spoon

1. Usa el JAR y el ejecutable del mismo paquete de Ferron, fase 14 o posterior.
   Reinicia Spoon tras instalar el plugin. Las pruebas usaron PDI 8.3, Java 8
   y el controlador PostgreSQL 42.2.5 incluido en esa instalación.
2. En una base de pruebas, crea una tabla nueva con [customers.sql](customers.sql).
   La clave primaria es `source_index`, correspondiente a `Index` en este CSV.
   La identificación de cliente en el esquema Ferron usa `Customer Id`.
3. Configura las variables de la tabla siguiente en PDI antes de ejecutar.
   Para la primera carga usa [customers-demo.csv](customers-demo.csv).
4. Abre **una** de las transformaciones. Comprueba la conexión **Ferron PostgreSQL**,
   la ruta del archivo y la tabla destino. Mantén el nombre **Ferron CSV Input**
   en la versión con búfer porque el código consulta sus rechazos.
5. Ejecuta y compara los contadores con la consulta de verificación. El ejemplo
   de tres filas debe producir tres registros y fechas entre 2023-11-03 y 2025-01-01.

| Variable | Valor |
| --- | --- |
| `FERRON_CUSTOMERS_CSV` | Ruta absoluta al CSV en el equipo de ejecución |
| `FERRON_PG_HOST` | Servidor de PostgreSQL |
| `FERRON_PG_PORT` | Puerto del servidor |
| `FERRON_PG_DATABASE` | Base de pruebas |
| `FERRON_PG_USER` | Usuario con permisos para insertar en la tabla |
| `FERRON_PG_PASSWORD` | Contraseña suministrada en ejecución, fuera del KTR y del repositorio |

```sql
SELECT count(*) AS filas, min(subscription_date) AS desde,
       max(subscription_date) AS hasta
FROM public.ferron_customers_stage;
```

**Cada ejecución inserta filas.** Utiliza una tabla vacía para cada prueba.
Si repites el archivo sobre la misma tabla, las claves existentes provocarán
un error. Los ejemplos no actualizan filas ni fusionan registros. Los cinco
campos de diagnóstico de Ferron se excluyen de las columnas de destino.
`Subscription Date` se convierte en fecha usando `yyyy-MM-dd`.

## Elegir el método de escritura

El lote de Ferron controla la transferencia entre Rust y Java. El commit de
Table Output controla la transacción en PostgreSQL. Para probar la optimización
en una copia de tu transformación, abre la conexión PostgreSQL, agrega la opción
JDBC `reWriteBatchedInserts` con valor `true`, activa **Use batch update for
inserts**, desactiva **Truncate table**, desactiva la devolución de claves
generadas y prueba un commit de 10 000. Si la conexión se comparte entre
transformaciones, crea una conexión dedicada para esta prueba.

La versión con búfer usa el controlador JDBC para enviar CSV UTF-8 al servidor
en bloques de aproximadamente 131 072 caracteres, siempre al final de una fila.
La sentencia COPY y la lista de columnas se encuentran en el código del paso
**Write customers**. Si cambias el destino, actualiza también esa sentencia.
La versión con búfer cancela la carga ante rechazos detectados o errores de
escritura antes del commit. Los commits anteriores de Table Output pueden
permanecer aunque falle la transformación. Tras cualquier interrupción,
consulta el destino antes de reintentar.

Para comparar los métodos sin usar tu servidor habitual, consulta las
[pruebas de la fase 16](../../PERFORMANCE.md#phase-16--postgresql-writes).

## Fase 21 en Spoon

La [comparación de PostgreSQL](../../PERFORMANCE.md#phase-21---postgresql-write-paths)
usa lotes de 650 en Ferron. El exportador genera una carpeta con las tres
variantes probadas. Conserva la ruta absoluta del archivo y las variables
de conexión de Pentaho.

1. En una base de pruebas, ejecuta una sola vez `00-setup.sql`. Crea tres
   tablas vacías en `public`. Si alguna existe, la transacción falla.
2. Abre `03-buffered.ktr` para cargar los clientes en `ferron_p21_buffered`
   en una sola transacción. Revisa la conexión y la ruta antes de ejecutar.
3. Para comparar commits parciales, abre `01-rewrite_1000.ktr` o
   `02-rewrite_10000.ktr`. Cada variante usa su propia tabla.
4. Comprueba el recuento en la tabla correspondiente. Las tres variantes
   insertan sin vaciar las tablas. Repetir la carga en una tabla poblada
   puede causar claves duplicadas.
