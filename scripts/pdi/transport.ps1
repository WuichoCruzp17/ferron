param(
    [Parameter(Mandatory)] [string]$Csv,
    [Parameter(Mandatory)] [string]$Config,
    [switch]$Prefetch,
    [int]$Rows = 2000000,
    [ValidateRange(1, 100)] [int]$Rounds = 3,
    [string]$PdiHome = 'C:\data-integration',
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$Gson = "$HOME\.m2\repository\com\google\code\gson\gson\2.13.2\gson-2.13.2.jar",
    [string]$Msgpack = "$HOME\.m2\repository\org\msgpack\msgpack-core\0.9.9\msgpack-core-0.9.9.jar",
    [switch]$Typed,
    [switch]$ValidationThreads,
    [switch]$DirectRows
)
$ErrorActionPreference = 'Stop'
$Csv = (Resolve-Path -LiteralPath $Csv).Path
$Config = (Resolve-Path -LiteralPath $Config).Path
Push-Location "$PSScriptRoot\..\.."
try {
    $cargoTarget="$pwd\target\pdi-transport\rust"
    cargo build --release --locked --manifest-path scripts/native/Cargo.toml -p ferron_jni --target-dir $cargoTarget
    if ($LASTEXITCODE) {throw 'native'}
    cargo build --release --locked --manifest-path scripts/msgpack/Cargo.toml --target-dir $cargoTarget
    if ($LASTEXITCODE) {throw 'msgpack'}
    cargo build --release --locked -p ferron-engine --bin ferron-worker
    if ($LASTEXITCODE) {throw 'worker'}
    $dir = "$pwd\target\pdi-transport\run-$([guid]::NewGuid())"
    $plugin = "$dir\plugins\ferron-input"
    $jdk = "$JdkHome\bin"
    $libs = "$PdiHome\lib\*;$PdiHome\libswt\win64\*"
    New-Item -Type Directory -Path "$plugin\lib","$dir\classes" -Force | Out-Null
    Copy-Item $Gson,$Msgpack "$plugin\lib"
    Copy-Item target/release/ferron-worker.exe,"$cargoTarget\release\ferron-msgpack.exe","$cargoTarget\release\ferron_jni.dll" $plugin
    # Redirect just the benchmark copy of the input step. Never modify the installed plugin.
    $step = Get-Content pentaho/src/ferron/FerronInput.java -Raw -Encoding UTF8
    if ([regex]::Matches($step,'Ferron\.executeTrackedRows\(').Count -ne 1) { throw 'Input hook changed' }
    $hook = @"
BenchmarkTransport.executeTrackedRows(types, dates, new DirectRows.Sink() {
                public boolean stopped() { return isStopped(); }
                public void put(Object[] row) throws Exception {
                    putRow(layout, row);
                    incrementLinesInput();
                    delivered++;
                }
                public void rejected(long line, int i) {
                    if (++dateRejections <= 100) logBasic("Rejected CSV line " + line +
                            " INVALID_DATE field=" + layout.getValueMeta(i).getName() + " format=" + dates[i].pattern);
                }
            },
"@
    [IO.File]::WriteAllText("$dir\FerronInput.java",$step.Replace('Ferron.executeTrackedRows(', $hook))
    $sources = (Get-ChildItem pentaho/src/ferron/*.java -Exclude FerronInput.java).FullName
    & "$jdk\javac.exe" -encoding UTF-8 -cp "$libs;$Gson;$Msgpack" -d "$dir\classes" $sources "$dir\FerronInput.java" java/src/main/java/ferron/Ferron.java scripts/native/java/NativeBatch.java scripts/msgpack/MessagePackClient.java scripts/pdi/TypedClient.java scripts/pdi/DirectRows.java "$PSScriptRoot\BenchmarkTransport.java"
    if ($LASTEXITCODE) {throw 'Plugin compilation failed'}
    & "$jdk\jar.exe" cf "$plugin\ferron-input.jar" -C "$dir\classes" . -C pentaho ferron.svg
    if ($LASTEXITCODE) {throw 'Plugin packaging failed'}
    & "$jdk\javac.exe" -encoding UTF-8 -cp $libs -d $dir "$PSScriptRoot\TransportBench.java"
    if ($LASTEXITCODE) {throw 'Harness compilation failed'}
    if ($Typed -or $ValidationThreads -or $DirectRows) {
        $Prefetch = $true
        $modes = @('json','msgpack-pdi','typed')
        if ($DirectRows -and $ValidationThreads) { throw 'Choose one benchmark' }
        if ($DirectRows) { $modes = @('typed','direct') }
        if ($ValidationThreads) { $modes = @('typed','typed-2','typed-4') }
        & "$jdk\javac.exe" -encoding UTF-8 -cp "$dir\classes;$Gson" -d $dir "$PSScriptRoot\TypedTest.java" "$PSScriptRoot\DirectRowsTest.java"
        if ($LASTEXITCODE) {throw 'Typed test compilation failed'}
        & "$jdk\java.exe" -cp "$dir;$dir\classes;$Gson" ferron.TypedTest "$plugin\ferron-worker.exe" "$plugin\ferron-msgpack.exe"
        if ($LASTEXITCODE) {throw 'Typed tests failed'}
        if ($DirectRows) {
            & "$jdk\java.exe" -cp "$dir;$dir\classes;$Gson" ferron.DirectRowsTest
            if ($LASTEXITCODE) {throw 'Direct row tests failed'}
        }
    } elseif ($Prefetch) {
        $modes = @('json','msgpack','msgpack-pdi')
    } else {
        $modes = @('json','msgpack','jni')
    }
    $enabled = $Prefetch.IsPresent.ToString().ToLowerInvariant()
    $expected = $null
    $times = @{}
    foreach ($name in $modes) { $times[$name] = @() }
    for ($round=0; $round -le $Rounds; $round++) {
        $task = if ($round -eq $Rounds) {'verify'} else {'time'}
        for ($i=0; $i -lt $modes.Count; $i++) {
            $mode = $modes[($round+$i)%$modes.Count]
            $log = "$dir\$round-$mode.log"
            & "$jdk\java.exe" -Xmx2g "-DFERRON_PREFETCH=$enabled" "-Djava.library.path=$plugin" "-DKETTLE_HOME=$dir" "-DKETTLE_PLUGIN_BASE_FOLDERS=$dir\plugins" "-Dbench.transport=$mode" -cp "$dir;$libs" TransportBench $dir $Csv $Config $Rows $task > $log
            if ($LASTEXITCODE) {Get-Content $log -Tail 12; throw "Failed $mode in $log"}
            if (!(Select-String -Path $log -SimpleMatch "Ferron benchmark transport=$mode prefetch=$enabled")) {throw 'Wrong plugin'}
            $line = (Select-String -Path $log -Pattern "^RESULT $mode $task ").Line
            if (!$line) {throw "Missing result in $log"}
            Write-Output $line
            if ($task -eq 'verify') {
                $hash = $line.Split(' ')[3]
                if ($expected -and $expected -cne $hash) {throw "Digest mismatch for $mode"}
                $expected = $hash
            } else {
                $times[$mode] += [long]$line.Split(' ')[3]
            }
        }
    }
    foreach ($mode in $modes) {
        $sorted = @($times[$mode] | Sort-Object)
        $low = [int][Math]::Floor(($Rounds - 1) / 2)
        $high = [int][Math]::Floor($Rounds / 2)
        $median = ($sorted[$low] + $sorted[$high]) / 2.0
        Write-Output "MEDIAN $mode milliseconds=$median rounds=$Rounds"
    }
} finally { Pop-Location }
