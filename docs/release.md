# First Ferron release

For the experimental Pentaho plugins, see [platform downloads](pentaho-plugins.md#downloads).

Ferron is distributed as `@ferron-engine/batch`, an ESM npm package with Node-API binaries in one tarball. The first publication matrix covers Node.js 24 on Windows x64
(MSVC), Linux x64 (glibc), macOS on Apple Silicon and Intel.

The name installed uses the scope of the npm organization `@ferron-engine`.
Create that organization or confirm that your account has permission to publish it before trying to publish it. GitHub's repository retains its current owner.

## Prepare and verify the candidate

1. Check the name with `npm view @ferron-engine/batch name version --registry=https://registry.npmjs.org`.
2. Take the changes to GitHub and run **Ferron release candidate** from
   **Actions**. The workflow compiles and tests each binary on your platform,
   gathers the binaries in a tarball and verifies the installation of the same
   tarball on the four platforms.
3. When all the jobs are finished correctly, download the artifact
   `ferron-npm-tarball`. Use that validated tarball to publish.
4. Confirm the registration and account with `npm whoami --registry=https://registry.npmjs.org`
   and reviews the content with `npm publish /ruta/al/ferron-engine-batch-0.1.0.tgz --dry-run --access public`.
   With the authorization and authentication required by npm, run:

   ```sh
   npm publish /ruta/al/ferron-engine-batch-0.1.0.tgz --access public --registry=https://registry.npmjs.org
   npm view @ferron-engine/batch@0.1.0 version dist.integrity --registry=https://registry.npmjs.org
   ```

5. Install `@ferron-engine/batch@0.1.0` from npm on a clean project and runs a CSV of
   test with the API public. Register the verified platforms,
   replace the reference to the tarball with the version published after
   verify the importer PostgreSQL.

The workflow prepares artifacts and runs tests. The publication is done manually on validated tarball `404` in `npm view` indicates that the registration did not return the package in the consultation, and the first attempt to publish remains subject to the rules of names and permissions of npm.

## Local Java client

The npm flow only generates the Node.j. package for Java uses a JDK 8 or later and Maven.
From the root, compile the executable on each destination platform and check the customer with the same binary you are going to distribute.

```sh
cargo build --locked --release -p ferron-engine --bin ferron-worker
mvn -f java/pom.xml clean install dependency:copy-dependencies
javac -cp "java/target/*:java/target/dependency/*" -d java/target java/Smoke.java
java -ea -cp "java/target:java/target/*:java/target/dependency/*" Smoke target/release/ferron-worker
```

In Windows it replaces the classpath separators `:` by `;` and adds `.exe` to executable.
The test checks two batches, a shipman's failure and a CSV absent.
Distributes the JAR of `java/target` with your Gson unit and the executable of the same review.
The Maven coordinates are local. This procedure does not publish in Maven Central.

## Local Python client

From the root, compile the executable and build the packages in a virtual environment.
The [customer guide](../python/README.md) details the installation and the execution cycle.

```powershell
cargo build --release --locked -p ferron-engine --bin ferron-worker
python -m pip install build
python -m build python
python -m pip install --no-deps --force-reinstall python/dist/ferron_engine_batch-0.1.0-py3-none-any.whl
$env:FERRON_WORKER = (Resolve-Path target/release/ferron-worker.exe).Path
python -m unittest discover -s python/tests -v
python -m pip check
```

The wheel and the source file are generated in `python/dist`. Distributs the executable of the same review for the destination platform `ferron-engine-batch` and the module is imported as `ferron`. Not published in PyPI.
