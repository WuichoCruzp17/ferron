param(
    [string]$PdiHome = 'C:\data-integration',
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$Gson = "$HOME\.m2\repository\com\google\code\gson\gson\2.13.2\gson-2.13.2.jar",
    [switch]$Test,
    [switch]$TestDialog
)
$ErrorActionPreference = 'Stop'
Push-Location (Split-Path $PSScriptRoot)
try {
    $jdk = Join-Path $JdkHome 'bin'
    if (!(Test-Path "$jdk\javac.exe")) {throw 'Set -JdkHome to a JDK 8 installation'}
    $libs = "$PdiHome\lib\*;$PdiHome\libswt\win64\*"
    $gsonJar = (Resolve-Path -LiteralPath $Gson).Path
    $build = Join-Path (Get-Location) 'target\pentaho'
    $classes = Join-Path $build "classes-$([guid]::NewGuid())"
    $plugin = Join-Path $build 'plugins\ferron-input'
    New-Item -Force -ItemType Directory -Path $classes,"$plugin\lib" | Out-Null
    cargo build --release --locked -p ferron-engine --bin ferron-worker
    if ($LASTEXITCODE) {throw 'Worker build failed'}
    $compat = @('-source', '8', '-target', '8')
    $sources = (Get-ChildItem pentaho/src/ferron/*.java).FullName
    & "$jdk\javac.exe" @compat -encoding UTF-8 -cp "$libs;$gsonJar" -d $classes (Get-ChildItem java/src/main/java/ferron/*.java).FullName $sources
    if ($LASTEXITCODE) {throw 'PDI compilation failed'}
    & "$jdk\jar.exe" cf "$plugin\ferron-input.jar" -C $classes . -C pentaho ferron.svg
    if ($LASTEXITCODE) {throw 'Plugin packaging failed'}
    Copy-Item $gsonJar "$plugin\lib\gson.jar" -Force
    Copy-Item target/release/ferron-worker.exe,LICENSE $plugin -Force
    if ($Test -or $TestDialog) {
        & "$jdk\javac.exe" @compat -encoding UTF-8 -cp "$libs;$classes;$gsonJar" -d $classes pentaho/test/Smoke.java pentaho/test/ColumnSampleTest.java pentaho/test/PdiJsonTest.java scripts/pdi/DirectRowsTest.java
        if ($LASTEXITCODE) {throw 'Smoke compilation failed'}
        & "$jdk\java.exe" -cp "$classes;$gsonJar" ferron.PdiJsonTest
        if ($LASTEXITCODE) {throw 'PDI decoder test failed'}
        & "$jdk\java.exe" -cp "$classes;$gsonJar" ferron.DirectRowsTest
        if ($LASTEXITCODE) {throw 'Direct row tests failed'}
        & "$jdk\java.exe" -cp "$classes;$gsonJar;$libs" ferron.ColumnSampleTest "$plugin\ferron-worker.exe" $build
        if ($LASTEXITCODE) {throw 'Column discovery failed'}
        $smoke = Join-Path $build 'test'
        New-Item -ItemType Directory -Force $smoke | Out-Null
        Copy-Item "$classes\Smoke*.class" $smoke -Force
        & "$jdk\java.exe" "-DKETTLE_HOME=$smoke" "-DKETTLE_PLUGIN_BASE_FOLDERS=$build\plugins" -cp "$smoke;$libs" Smoke $build
        if ($LASTEXITCODE) {throw 'PDI test failed'}
    }
    if ($TestDialog) {
        & "$jdk\javac.exe" @compat -encoding UTF-8 -cp $libs -d $smoke pentaho/test/DialogSmoke.java
        if ($LASTEXITCODE) {throw 'Dialog test compilation failed'}
        & "$jdk\java.exe" "-DKETTLE_HOME=$smoke" "-DKETTLE_PLUGIN_BASE_FOLDERS=$build\plugins" -cp "$smoke;$libs" DialogSmoke
        if ($LASTEXITCODE) {throw 'Dialog test failed'}
    }
    & "$jdk\jar.exe" cMf "$build\ferron-input.zip" -C "$build\plugins" ferron-input
    if ($LASTEXITCODE) {throw 'ZIP creation failed'}
    Write-Output "$build\ferron-input.zip"
} finally {
    Pop-Location
}
