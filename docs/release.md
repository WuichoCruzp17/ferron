# Primera publicación de Ferron

Ferron se distribuye como `@ferron-engine/batch`, un paquete npm ESM con binarios NAPI dentro del mismo
tarball. La primera matriz de publicación cubre Node.js 24 en Windows x64
(MSVC), Linux x64 (glibc), macOS Apple Silicon y macOS Intel.

El nombre instalado usa el ámbito de la organización npm `@ferron-engine`.
Crea esa organización o confirma que tu cuenta tenga permiso de publicación
en ella antes de intentar publicar. El repositorio de GitHub conserva su
propietario actual.

## Preparar y verificar el candidato

1. Comprueba el nombre con `npm view @ferron-engine/batch name version --registry=https://registry.npmjs.org`.
2. Lleva los cambios a GitHub y ejecuta **Ferron release candidate** desde
   **Actions**. El workflow compila y prueba cada binario en su plataforma,
   reúne los binarios en un tarball y verifica la instalación de ese mismo
   tarball en las cuatro plataformas.
3. Cuando todos los jobs terminen correctamente, descarga el artefacto
   `ferron-npm-tarball`. Usa ese tarball validado para publicar.
4. Confirma el registro y la cuenta con `npm whoami --registry=https://registry.npmjs.org`
   y revisa el contenido con `npm publish /ruta/al/ferron-engine-batch-0.1.0.tgz --dry-run --access public`.
   Con la autorización y la autenticación requeridas por npm, ejecuta:

   ```sh
   npm publish /ruta/al/ferron-engine-batch-0.1.0.tgz --access public --registry=https://registry.npmjs.org
   npm view @ferron-engine/batch@0.1.0 version dist.integrity --registry=https://registry.npmjs.org
   ```

5. Instala `@ferron-engine/batch@0.1.0` desde npm en un proyecto limpio y ejecuta un CSV de
   prueba con la API pública. Registra las plataformas verificadas. En TyORM,
   sustituye la referencia al tarball por la versión publicada después de
   verificar el importador PostgreSQL.

El workflow prepara artefactos y ejecuta pruebas. La publicación se realiza de
forma manual sobre el tarball validado. Un `404` en `npm view` indica que el
registro no devolvió el paquete en la consulta, y el primer intento de
publicación sigue sujeto a las reglas de nombres y permisos de npm.

## Cliente Java local

El flujo de npm solo genera el paquete de Node.js. Para Java usa un JDK 8 o posterior y Maven.
Desde la raíz, compila el ejecutable en cada plataforma de destino y verifica el cliente con el mismo binario que vas a distribuir.

```sh
cargo build --locked --release -p ferron-engine --bin ferron-worker
mvn -f java/pom.xml clean install dependency:copy-dependencies
javac -cp "java/target/*:java/target/dependency/*" -d java/target java/Smoke.java
java -ea -cp "java/target:java/target/*:java/target/dependency/*" Smoke target/release/ferron-worker
```

En Windows sustituye los separadores de classpath `:` por `;` y añade `.exe` al ejecutable.
La prueba comprueba dos lotes, un fallo del despachador y un CSV ausente.
Distribuye el JAR de `java/target` con su dependencia Gson y el ejecutable de la misma revisión.
Las coordenadas Maven son locales. Este procedimiento no publica en Maven Central.

## Cliente Python local

Desde la raíz, compila el ejecutable y construye los paquetes en un entorno virtual.
La [guía del cliente](../python/README.md) detalla la instalación y el ciclo de ejecución.

```powershell
cargo build --release --locked -p ferron-engine --bin ferron-worker
python -m pip install build
python -m build python
python -m pip install --no-deps --force-reinstall python/dist/ferron_engine_batch-0.1.0-py3-none-any.whl
$env:FERRON_WORKER = (Resolve-Path target/release/ferron-worker.exe).Path
python -m unittest discover -s python/tests -v
python -m pip check
```

El wheel y el archivo fuente se generan en `python/dist`. Distribuye el ejecutable de la misma revisión para la plataforma de destino. El nombre de distribución local es `ferron-engine-batch` y el módulo se importa como `ferron`. No se ha publicado en PyPI.
