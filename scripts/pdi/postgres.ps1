param(
    [string]$Csv,
    [ValidateRange(1,2147483647)] [int]$Rows = 2000000,
    [string]$PgBin = 'C:\Program Files\PostgreSQL\17\bin',
    [string]$PdiHome = 'C:\data-integration',
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$ExpectedDigest,
    [switch]$Smoke,
    [switch]$Finalists,
    [switch]$Phase21,
    [switch]$Phase26,
    [switch]$Phase261,
    [switch]$Phase262,
    [switch]$Phase263,
    [switch]$Phase264,
    [switch]$Phase2311,
    [switch]$Phase2312,
    [switch]$Phase2313,
    [switch]$Phase2315,
    [switch]$Phase2317,
    [switch]$Phase2318,
    [switch]$Phase2320,
    [switch]$Phase2322,
    [switch]$RollbackOnly2322,
    [switch]$TestTruncate,
    [switch]$Phase245,
    [switch]$Phase248
)
$ErrorActionPreference = 'Stop'
if ($RollbackOnly2322) { $Phase2322 = $true }
if ($Phase2322) {
    if ($Phase2320 -or $Rows -ne 2000000) { throw 'Use the full two-million-row CSV with Phase2322' }
    $Phase2320 = $true
}
if ($Phase2320) {
    if ($Phase2318) { throw 'Choose one benchmark suite' }
    $Phase2318 = $true
}
if ($Phase2318) {
    if ($Phase2317) { throw 'Choose one benchmark suite' }
    $Phase2317 = $true
}
if ($Phase2317) {
    if ($Phase2315) { throw 'Choose one benchmark suite' }
    $Phase2315 = $true
}
if ($Phase2315) {
    if ($Phase2313) { throw 'Choose one benchmark suite' }
    $Phase2313 = $true
}
if ($Phase2313) {
    if ($Phase2312) { throw 'Choose one benchmark suite' }
    $Phase2312 = $true
}
if ($Phase2312) {
    if ($Phase2311) { throw 'Choose one benchmark suite' }
    $Phase2311 = $true
}
if ($Phase2311) {
    if ($Phase262 -or $Phase263 -or $Phase264 -or $TestTruncate) { throw 'Choose one benchmark suite' }
    $Phase261 = $true
}
if ($Phase264) { $Phase263 = $true }
if ($Phase263) { $Phase262 = $true }
if ($Phase262 -and $TestTruncate) { throw 'Choose one benchmark suite' }
if ($Phase262 -or $TestTruncate) { $Phase261 = $true }
if ($Phase261) { $Phase26 = $true }
if ($Phase26) { $Phase21 = $true }
if ($Phase21 -and ($Smoke -or $Finalists)) {throw 'Choose one benchmark suite'}
if ($Phase245) {
    if ($Phase21 -or $Smoke -or $Finalists -or $Csv) { throw 'Run Phase245 alone with its generated fixture' }
    $Phase26 = $true
} else {
    if (!$Csv) { throw 'Specify -Csv for this benchmark' }
    $csvPath = (Resolve-Path -LiteralPath $Csv).Path
}
if ($Phase248) {
    if ($Phase245 -or $Phase21 -or $Smoke -or $Finalists) { throw 'Run Phase248 alone with -Csv' }
    $Phase26 = $true
}
Push-Location "$PSScriptRoot\..\.."
$marker = 'ferron_' + [guid]::NewGuid().ToString('N')
$dir = "$pwd\target\$marker"
$data = "$dir\data"
$started = $false
$previous = @{}
try {
    $libs = "$PdiHome\lib\*;$PdiHome\libswt\win64\*"
    New-Item -ItemType Directory -Path "$dir\plugins" | Out-Null
    Copy-Item -LiteralPath target\pentaho\plugins\ferron-input -Destination "$dir\plugins" -Recurse
    if ($Phase26) {
        Expand-Archive -LiteralPath target/pdi-output/ferron-output.zip -DestinationPath "$dir\plugins"
    }
    $source = if ($Phase245 -or $Phase248) {
        if ($Phase248) {
            py -3.12 -B "$PSScriptRoot/length_samples.py" $dir $csvPath
            if ($LASTEXITCODE) { throw 'Cannot prepare length samples' }
        }
        "pentaho/ferron-output/src/test/java/ferron/pentaho/output/PostgresLengthBenchmark.java"
        $csvPath = "$dir\length.csv"
        "pentaho/ferron-output/src/test/java/ferron/pentaho/output/PostgresLengthTest.java"
    } else { "$PSScriptRoot\PostgresBench.java" }
    & "$JdkHome\bin\javac.exe" -encoding UTF-8 -cp $libs -d $dir $source
    if ($LASTEXITCODE) { throw 'Compilation failed' }
    if ($Phase2322) {
        py -3.12 -B "$PSScriptRoot/prepare_latency.py" $dir $csvPath $JdkHome
        if ($LASTEXITCODE) { throw 'Could not prepare isolated variants' }
        $jdbcJar = (Get-ChildItem "$dir/plugins/ferron-output/lib/ferron-database-jdbc-*.jar").FullName
        $fullDigest = $ExpectedDigest
        $ExpectedDigest = ''
        $Rows = 250000
        $sample = "$dir/sample.csv"
    }
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0)
    $listener.Start()
    $port = $listener.LocalEndpoint.Port
    $listener.Stop()
    if ($port -lt 10000) { throw 'Unexpected ephemeral port' }
    $password = [guid]::NewGuid().ToString('N')
    $settings = @{FERRON_PG_HOST='127.0.0.1'; FERRON_PG_PORT="$port"; FERRON_PG_DATABASE='postgres'
        FERRON_PG_USER='ferron_bench'; FERRON_PG_PASSWORD=$password; FERRON_CUSTOMERS_CSV=$csvPath}
    foreach ($key in $settings.Keys) {
        $previous[$key] = [Environment]::GetEnvironmentVariable($key)
        [Environment]::SetEnvironmentVariable($key,$settings[$key])
    }
    if ($Phase2322) { $env:FERRON_CUSTOMERS_CSV = $sample }
    Write-Output "Isolated run $dir port $port"
    $pw = "$dir\pw"
    [IO.File]::WriteAllText($pw,$password)
    try {
        & "$PgBin\initdb.exe" -D $data -U ferron_bench -A scram-sha-256 "--pwfile=$pw" --locale=C -E UTF8 > "$dir\init.log"
        if ($LASTEXITCODE) { throw 'initdb failed' }
    } finally { [IO.File]::WriteAllText($pw,'') }
    & "$PgBin\pg_ctl.exe" -D $data -l "$dir\server.log" -o "-h 127.0.0.1 -p $port -c cluster_name=$marker" -w start
    if ($LASTEXITCODE) { throw 'Server start failed' }
    $started = $true
    if ($Phase248) {
        $log = "$dir/performance.log"
        & "$JdkHome\bin\java.exe" -Xmx2048m "-Dbench.lengthPerformance=true" "-DKETTLE_HOME=$dir" "-DKETTLE_PLUGIN_BASE_FOLDERS=$dir/plugins" -cp "$dir;$libs" ferron.pentaho.output.PostgresLengthTest $dir $marker > $log
        if ($LASTEXITCODE) { Get-Content $log -Tail 10; throw 'Length performance failed' }
        if (@(Import-Csv "$dir/length-performance.csv").Count -ne 30 -or
            @(Select-String -Path $log -SimpleMatch 'requested=BATCH selected=BATCH').Count -ne 16 -or
            @(Select-String -Path $log -SimpleMatch 'format=BINARY').Count -ne 16 -or
            @(Select-String -Path $log -SimpleMatch 'Ferron length validation received=').Count -ne 24) {
            throw 'Incomplete length measurements'
        }
        Write-Output 'Passed 30 measurements and 2 warmups'
        return
    }
    if ($Phase245) {
        $log = "$dir/length.log"
        & "$JdkHome\bin\java.exe" "-DKETTLE_HOME=$dir" "-DKETTLE_PLUGIN_BASE_FOLDERS=$dir\plugins" -cp "$dir;$libs" ferron.pentaho.output.PostgresLengthTest $dir $marker > $log
        if ($LASTEXITCODE) { Get-Content $log -Tail 12; throw 'Length validation failed' }
        $results = @(Select-String -Path $log -Pattern '^LENGTH_OK ' | ForEach-Object { $_.Line.Substring(10) })
        if ($results.Count -ne 42) { throw 'Incomplete length validation matrix' }
        foreach ($mode in 'JDBC','BATCH','BULK') {
            $count = @(Select-String -Path $log -SimpleMatch "requested=$mode selected=$mode ").Count
            if ($count -ne $(if ($mode -eq 'BULK') {30} else {6})) { throw "Unexpected mode count for $mode" }
        }
        $summaries = @(Select-String -Path $log -SimpleMatch 'Ferron length validation received=')
        if ($summaries.Count -ne $results.Count) { throw 'Expected one summary per step' }
        $expected = @{
            clean = 'Ferron length validation received=8 accepted=8 rejected=0 rejectionRate=0% firstFailures=[]'
            mixed = 'WARNING: Ferron length validation received=8 accepted=5 rejected=3 rejectionRate=37.5% firstFailures=[first_name=2, last_name=1]'
            all = 'WARNING: Ferron length validation received=8 accepted=0 rejected=8 rejectionRate=100% firstFailures=[first_name=7, last_name=1]'
        }
        for ($i=0; $i -lt $results.Count; $i++) {
            $scenario = $results[$i].Split(',')[1]
            $line = $summaries[$i].Line
            if (!$line.EndsWith($expected[$scenario]) -or ($scenario -eq 'clean' -and $line.Contains('WARNING:'))) {
                throw "Unexpected length summary for $($results[$i]): $line"
            }
        }
        $profiles = @(Select-String -Path $log -Pattern 'COPY committed=')
        $streams = @($results | Where-Object { $_ -like 'COPY*' })
        if ($profiles.Count -ne 24 -or $streams.Count -ne 24) { throw 'Missing COPY profiles' }
        for ($i=0; $i -lt $streams.Count; $i++) {
            $fields = $streams[$i].Split(',')
            $variant = $fields[0]
            $written = [int]$fields[4]
            $commands = if (!$written) { 0 } elseif ($variant -eq 'COPY_window') { [Math]::Ceiling($written/2) } else { 1 }
            $format = if ($variant -like '*binary*') { 'BINARY' } else { 'CSV' }
            $doubleBuffer = $variant -like '*double'
            if ($profiles[$i].Line -notmatch "COPY committed=$written commands=$commands .*format=$format doubleBuffer=$doubleBuffer .*rollback=not_required") {
                throw "Unexpected COPY profile for $($streams[$i])"
            }
        }
        @('variant,scenario,error_hop,received,written,rejected,routed,seed_preserved') + $results |
            Set-Content -Encoding Ascii "$dir/length-results.csv"
        Write-Output "Passed $($results.Count) length checks"
        return
    }
    $modes = @('buffered','copy','rewrite_1000','rewrite_10000','batch_1000','batch_10000')
    if ($Smoke) { $modes = @('buffered','copy','rewrite_10000','batch_1000') }
    if ($Finalists) { $modes = @('rewrite_10000','buffered','buffered','rewrite_10000') }
    $heap = '-Xmx512m'
    if ($Phase21) {
        $heap = '-Xmx2048m'
        $modes = @('rewrite_1000','rewrite_10000','buffered',
                   'rewrite_10000','buffered','rewrite_1000',
                   'buffered','rewrite_1000','rewrite_10000')
        'round,position,mode,rows,elapsed_ms,sha256_base64' | Set-Content -Encoding Ascii "$dir/results.csv"
    }
    if ($Phase26) {
        $modes = @('bulk_10000','ferron_10000','rewrite_10000',
                   'ferron_10000','rewrite_10000','bulk_10000',
                   'rewrite_10000','bulk_10000','ferron_10000')
    }
    if ($Phase261) {
        $modes = @('stream_10000','window_10000','ferron_10000',
                   'window_10000','ferron_10000','stream_10000',
                   'ferron_10000','stream_10000','window_10000')
    }
    $width = 3
    $kib = 256
    if ($Phase262) {
        $width = 5
        $sizes = @(256,512,1024,2048,4096, 1024,2048,4096,256,512, 4096,256,512,1024,2048)
        $modes = @('stream_10000') * $sizes.Count
        'round,position,buffer_kib,rows,elapsed_ms,sha256_base64' | Set-Content -Encoding Ascii "$dir/results.csv"
    }
    if ($Phase263) {
        $width = 4
        $variants = @('csv_single','binary_single','csv_double','binary_double',
                      'binary_single','binary_double','csv_single','csv_double',
                      'csv_double','csv_single','binary_double','binary_single')
        if ($Phase264) {
            $width = 1
            $variants = @('binary_double','binary_double','binary_double')
        }
        $sizes = @(2048) * $variants.Count
        $modes = @('stream_10000') * $variants.Count
        'round,position,variant,rows,elapsed_ms,sha256_base64' | Set-Content -Encoding Ascii "$dir/results.csv"
    }
    if ($Phase2311) {
        $width = 4
        $modes = @('stream_800','ferron_800','rewrite_800','jdbc_800')
    }
    if ($Phase2312) {
        $modes = @('rewrite_800','ferron_800','ferron_10000','rewrite_10000',
                   'rewrite_10000','ferron_10000','ferron_800','rewrite_800')
    }
    if ($Phase2313) {
        $width = 3
        $modes = @('ferron_1000','ferron_10000','ferron_10000',
                   'ferron_10000','ferron_10000','ferron_1000','duplicate')
        $limits = @(1000,1000,10000,10000,1000,1000,1000)
        $header = 'round,position,mode,rows,elapsed_ms,sha256_base64,send_limit,batches,commits,execute_ns,commit_ns,wal_bytes,gc_ms,peak_heap_bytes'
        if ($Phase2315) {
            $width = 2
            $modes = @('ferron_10000') * 4 + @('duplicate','duplicate')
            $limits = @(10000,10000,10000,10000,1000,1000)
            $header += ',adaptive'
        }
        if ($Phase2318) {
            $width = 8
            $cases = @('baseline','heap','latency','contention','contention','latency','heap','baseline')
            $modes = @('ferron_10000') * 16 + @('duplicate','duplicate')
            $limits = @(10000) * 16 + @(1000,1000)
            $header += ',scenario,heap_mib'
            if ($Phase2320) {
                $width = 16
                $strategies = @('OFF','MEMORY','LATENCY','BALANCED')
                $modes = @('ferron_10000') * 32 + @('duplicate') * 4
                $limits = @(10000) * 32 + @(1000) * 4
                $header += ',strategy'
            }
        }
        if ($Phase2322) {
            $cases = @('baseline','heap','ramp','shock','contention','recovery')
            $modes = @('duplicate','duplicate','cancel','cancel') + @('ferron_10000') * 37
            if ($RollbackOnly2322) { $modes = $modes[0..3] }
            $limits = @(1000) * 4 + @(10000) * 37
            $width = 12
            $header += ',version'
        }
        $header | Set-Content -Encoding Ascii "$dir/results.csv"
    } else {
        $modes += @('duplicate','invaliddate')
    }
    if ($Phase2317) { $heap = '-Xmx256m' }
    $run = 0
    foreach ($mode in $modes) {
        $run++
        $log = "$dir\$mode-$run.log"
        if ($Phase262 -and $run -le $sizes.Count) { $kib = $sizes[$run-1] }
        $format = 'csv_single'
        if ($Phase263) {
            $format = if ($run -le $variants.Count) { $variants[$run-1] } else { 'binary_double' }
        }
        $limit = if ($Phase2313) { $limits[$run-1] } else { 0 }
        $adaptive = $Phase2315 -and ($run -in 2,3,6)
        $scenario = 'combined'
        if ($Phase2318) {
            $scenario = if ($run -le 16) { $cases[[int][Math]::Floor(($run-1)/2)] } else { 'rollback' }
            if ($Phase2320) {
                $scenario = if ($run -le 32) { $cases[[int][Math]::Floor(($run-1)/4)] } else { 'rollback' }
                $index = ($run-1)%4
                if ($run -gt 16 -and $run -le 32) { $index = 3-$index }
                $strategy = $strategies[$index]
            }
            if ($Phase2322) {
                $strategy = 'LATENCY'
                $pair = [int][Math]::Floor(($run-5)/2)
                $offset = if ($run -le 4) { 0 } else { $pair + [Math]::Floor($pair/6) }
                $version = if (($run + $offset) % 2 -eq 1) { '23.20' } else { '23.21' }
                $scenario = if ($run -le 4) { $mode } else { $cases[$pair % 6] }
                if ($run -eq 41) {
                    $results = Import-Csv "$dir/results.csv"
                    $scores = foreach ($v in '23.20','23.21') {
                        $sum = 0
                        foreach ($case in $cases) {
                            $times = @($results | Where-Object { $_.version -eq $v -and $_.scenario -eq $case } | ForEach-Object { [int]$_.elapsed_ms } | Sort-Object)
                            if ($times.Count -ne 3) { throw 'Missing paired run' }
                            $sum += $times[1]
                        }
                        [pscustomobject]@{version=$v;score=$sum}
                    }
                    $scores | Export-Csv "$dir/scores.csv" -NoTypeInformation
                    $version = ($scores | Sort-Object score,version | Select-Object -First 1).version
                    $scenario = 'baseline'
                    $env:FERRON_CUSTOMERS_CSV = $csvPath
                    $Rows = 2000000
                    $ExpectedDigest = $fullDigest
                }
                Copy-Item -LiteralPath "$dir/$version.jar" -Destination $jdbcJar -Force
                Write-Output "Version=$version"
            }
            $cap = if ($scenario -eq 'heap') { 256 } else { 2048 }
            $heap = "-Xmx${cap}m"
            $adaptive = $run -in 2,3,6,7,10,11,14,15,18
            if ($Phase2320) {
                $adaptive = $strategy -ne 'OFF'
                Write-Output "Strategy=$strategy"
            }
            Write-Output "Trial $run scenario=$scenario adaptive=$adaptive heap=$cap"
        }
        $opts = @($heap,"-Dbench.scenario=$scenario","-Dbench.stress=$Phase2317","-Dbench.phase2315=$Phase2315","-Dbench.adaptive=$adaptive","-Dbench.sendLimit=$limit","-Dbench.phase2312=$Phase2312","-Dbench.phase2311=$Phase2311","-Dbench.phase264=$Phase264","-Dbench.phase263=$Phase263","-Dbench.variant=$format","-Dbench.phase262=$Phase262","-Dbench.kib=$kib","-Dbench.truncate=$TestTruncate","-Dbench.phase261=$Phase261","-Dbench.phase26=$Phase26","-Dbench.phase21=$Phase21","-DKETTLE_HOME=$dir","-DKETTLE_PLUGIN_BASE_FOLDERS=$dir\plugins",'-cp',"$dir;$libs",
            'PostgresBench',$mode,$Rows,$dir,$marker,$run) | ForEach-Object { '"' + $_ + '"' }
        if ($Phase2320) { $opts = @("-Dbench.strategy=$strategy") + $opts }
        if ($Phase2322) { $opts = @('-Dbench.idleSamples=5') + $opts }
        $profile = $Phase264 -and $mode -eq "stream_10000"
        $java = Start-Process -FilePath "$JdkHome\bin\java.exe" -WindowStyle Hidden -PassThru -Wait:(!$profile) -ArgumentList $opts -RedirectStandardOutput $log -RedirectStandardError "$log.err"
        if ($profile) {
            py -3.12 -B "$PSScriptRoot/process_counters.py" $dir $run $java.Id
            $sampleExit = $LASTEXITCODE
            $java.WaitForExit()
            if ($sampleExit) { throw 'Process monitoring failed' }
        }
        if ($Phase26 -and $mode -notlike 'rewrite*') {
            $selected = if ($Phase2313) { 'BATCH' } elseif ($mode -like 'jdbc_*') { 'JDBC' } elseif ($mode -like 'ferron*') { 'BATCH' } else { 'BULK' }
            if (!(Select-String -Path $log -Pattern "selected=$selected")) { Get-Content $log -Tail 15; throw "Expected $selected" }
        }
        if ($Phase2315) {
            $enabled = [bool](Select-String -Path $log -SimpleMatch 'Ferron adaptive JDBC batches enabled')
            if ($Phase2320 -and $adaptive -and !(Select-String -Path $log -SimpleMatch "Strategy=$strategy.")) {
                throw "Unexpected strategy in $log"
            }
            if ($enabled -ne $adaptive) { throw 'Unexpected adaptive selection' }
            if ($Phase2322 -and !(Select-String -Path $log -SimpleMatch "POLICY $version ")) { throw "Missing policy trace $log" }
            if ($mode -eq 'cancel' -and !(Select-String -Path "$log.err",$log -Pattern 'SQLState=57014.*committed=0 rolledBack=4001')) {
                throw 'Expected interrupted write rollback'
            }
            if ($mode -eq 'duplicate' -and !(Select-String -Path "$log.err",$log -Pattern 'SQLState=23505.*committed=0 rolledBack=4001')) {
                throw 'Expected duplicate key rollback'
            }
        }
        if ($mode -in 'duplicate','invaliddate','cancel') {
            $stored = if ($TestTruncate) { 1 } else { 0 }
            $check = Select-String -Path $log -Pattern "^ROLLBACK $mode stored=$stored"
            if ($java.ExitCode -or !$check) {Get-Content "$log.err" -Tail 8; throw "Failed rollback test in $log"}
            Write-Output $check.Line
            continue
        }
        $line = (Select-String -Path $log -Pattern "^RESULT $mode ").Line
        if ($java.ExitCode -or !$line) {
            Get-Content "$log.err" -Tail 15
            Get-Content $log -Tail 12
            throw "Failed $mode"
        }
        if ($Phase261 -and $mode -notlike 'ferron*' -and $mode -notlike 'rewrite*' -and $mode -notlike 'jdbc_*') {
            $profile = (Select-String -Path $log -Pattern "COPY committed=$Rows commands=").Line
            if (!$profile) { throw "Missing COPY profile" }
            if ($Phase262) {
                if ($profile -notmatch "bufferKiB=$kib ") {throw 'Incorrect COPY buffer'}
                Write-Output (Select-String -Path $log -Pattern '^SERVER ').Line
            }
            Write-Output $profile
        }
        $hash = $line.Split(' ')[3]
        if ($ExpectedDigest -and $hash -cne $ExpectedDigest) {throw "Digest mismatch for $mode"}
        $ExpectedDigest = $hash
        if ($Phase21) {
            $ordinal = if ($Phase2322) { $run - 5 } else { $run - 1 }
            $round = 1 + [Math]::Floor($ordinal/$width)
            $position = 1 + ($ordinal%$width)
            $variant = if ($Phase263) { $format } elseif ($Phase262) { $kib } else { $mode }
            $record = "$round,$position,$variant,$Rows,$($line.Split(' ')[2]),$hash"
            if ($Phase2313) {
                $metrics = (Select-String -Path $log -Pattern 'Ferron BATCH profile rows=').Line
                if ($metrics -notmatch "rows=$Rows batches=([0-9]+) commits=([0-9]+).*executeBatchNs=([0-9]+) commitNs=([0-9]+)") { throw 'Missing BATCH counters' }
                $sends,$commits,$executeNs,$commitNs = $Matches[1],$Matches[2],$Matches[3],$Matches[4]
                $batch = [int]($mode.Split('_')[1])
                $minimum = [Math]::Ceiling($Rows/$limit)
                if ([long]$sends -lt $minimum -or (!$adaptive -and [long]$sends -ne $minimum) -or [long]$commits -ne [Math]::Ceiling($Rows/$batch)) { throw 'Unexpected BATCH boundaries' }
                $server = (Select-String -Path $log -Pattern '^SERVER ').Line
                if ($server -notmatch 'walBytes=([0-9]+) gcMs=([0-9]+) peakHeapBytes=([0-9]+)') { throw 'Missing server metrics' }
                $record += ",$limit,$sends,$commits,$executeNs,$commitNs,$($Matches[1]),$($Matches[2]),$($Matches[3])"
            }
            if ($Phase2315) { $record += ",$adaptive" }
            if ($Phase2318) { $record += ",$scenario,$cap" }
            if ($Phase2320) { $record += ",$strategy" }
            if ($Phase2322) { $record += ",$version" }
            $record | Add-Content -Encoding Ascii "$dir/results.csv"
        }
        Write-Output $line
    }
} finally {
    foreach ($key in $previous.Keys) { [Environment]::SetEnvironmentVariable($key,$previous[$key]) }
    if ($started) {
        & "$PgBin\pg_ctl.exe" -D $data -m fast -w stop
        if (!$LASTEXITCODE) {
            $resolved = (Resolve-Path -LiteralPath $data).Path
            if ($resolved -eq "$pwd\target\$marker\data" -and !(Test-Path "$resolved\postmaster.pid")) {
                Remove-Item -LiteralPath $resolved -Recurse -Force
            }
        }
    }
    if ($Phase248) {
        foreach ($percent in 0,1,10) {
            $samplePath = "$dir/sample-$percent.csv"
            if (Test-Path -LiteralPath $samplePath) { Remove-Item -LiteralPath $samplePath }
        }
    }
    if ($Phase2322 -and (Test-Path -LiteralPath "$dir/sample.csv")) {
        Remove-Item -LiteralPath "$dir/sample.csv"
    }
    Pop-Location
}
