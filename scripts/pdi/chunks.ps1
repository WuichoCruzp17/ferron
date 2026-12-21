param(
    [Parameter(Mandatory)] [string]$Csv,
    [Parameter(Mandatory)] [string]$Config,
    [int[]]$Sizes = @(100,500,1000,5000,10000,50000),
    [ValidateRange(1,100)] [int]$Rounds = 1,
    [string]$PluginDir = 'target\pentaho\plugins\ferron-input',
    [int]$Rows = 2000000,
    [int]$VerifySize = 0,
    [switch]$Prefetch,
    [switch]$ComparePrefetch,
    [switch]$Profile,
    [switch]$CompareProfile,
    [string]$PdiHome = 'C:\data-integration',
    [string]$JdkHome = $env:JAVA_HOME,
    [switch]$CompareInputs,
    [switch]$Binary,
    [switch]$Memory,
    [ValidateRange(64,16384)] [int]$HeapMiB = 2048
)
$ErrorActionPreference = 'Stop'
$Csv = (Resolve-Path -LiteralPath $Csv).Path
$options = Get-Content -Raw -Encoding UTF8 -LiteralPath $Config | ConvertFrom-Json
if (!$options.csvOptions) { $options | Add-Member csvOptions ([pscustomobject]@{}) -Force }
$PluginDir = (Resolve-Path -LiteralPath $PluginDir).Path
if ((Split-Path $PluginDir -Leaf) -ne 'ferron-input' -or !(Test-Path "$PluginDir\ferron-worker.exe")) {
    throw 'Expected a built ferron-input plugin directory'
}
Push-Location "$PSScriptRoot\..\.."
try {
    $dir = "$pwd\target\chunks-$([guid]::NewGuid())"
    $plugins = "$dir\plugins"
    New-Item -ItemType Directory -Path $plugins | Out-Null
    Copy-Item -LiteralPath $PluginDir -Destination $plugins -Recurse
    $worker = "$plugins\ferron-input\ferron-worker.exe"
    $libs = "$PdiHome\lib\*;$PdiHome\libswt\win64\*"
    & "$JdkHome\bin\javac.exe" -encoding UTF-8 -cp $libs -d $dir "$PSScriptRoot\TransportBench.java"
    if ($LASTEXITCODE) {throw 'Benchmark compilation failed'}
    Write-Output "Logs: $dir"
    if ($ComparePrefetch -and $Prefetch) {throw 'Choose either Prefetch or ComparePrefetch'}
    if ($CompareProfile -and ($Profile -or $ComparePrefetch)) {
        throw 'CompareProfile requires a fixed prefetch mode and no Profile switch'
    }
    $runs = @()
    for ($r=1; $r -le $Rounds; $r++) {
        $order = $Sizes.Clone()
        if ($r % 2 -eq 0) { [array]::Reverse($order) }
        $modes = @($Prefetch.IsPresent)
        if ($ComparePrefetch) {
            $modes = @($false,$true)
            if ($r % 2 -eq 0) { [array]::Reverse($modes) }
        }
        $profiles = @($Profile.IsPresent)
        if ($CompareProfile) {
            $profiles = @($false,$true)
            if ($r % 2 -eq 0) { [array]::Reverse($profiles) }
        }
        foreach ($size in $order) {
            foreach ($mode in $modes) {
                foreach ($enabled in $profiles) {
                    $runs += [pscustomobject]@{size=$size; round=$r; task='time'; ahead=$mode; profile=$enabled}
                }
            }
        }
    }
    if ($VerifySize) {
        foreach ($mode in $modes) {
            foreach ($enabled in $profiles) {
                $runs += [pscustomobject]@{size=$VerifySize; round=0; task='verify'; ahead=$mode; profile=$enabled}
            }
        }
    }
    if ($CompareInputs) {
        if ($Binary) {throw 'CompareInputs already includes FTB1'}
        if ($Profile -or $CompareProfile -or $ComparePrefetch -or $Sizes.Count -ne 1) {
            throw 'CompareInputs requires one size and fixed settings'
        }
        $modes = @('json','ftb1','csv')
        $runs = foreach ($run in $runs) {
            for ($i=0; $i -lt $modes.Count; $i++) {
                $mode = $modes[($i+$run.round-1+$modes.Count)%$modes.Count]
                [pscustomobject]@{size=$run.size; round=$run.round; task=$run.task; ahead=($mode -ne 'csv'); profile=$false; mode=$mode}
            }
        }
    }
    $digest = $null
    foreach ($run in $runs) {
        $mode = if ($CompareInputs) { $run.mode } elseif ($Binary) { 'ftb1' } else { 'json' }
        $size = $run.size
        $options | Add-Member chunkSize $size -Force
        $options.csvOptions | Add-Member chunkSize $size -Force
        $file = "$dir\$size.json"
        [IO.File]::WriteAllText($file, ($options | ConvertTo-Json -Depth 100 -Compress))
        $log = "$dir\$($run.round)-$mode-$size-$($run.ahead)-$($run.profile).log"
        $arguments = @("-Xmx${HeapMiB}m", "-Dbench.memory=$($Memory.IsPresent)", "-Dbench.transport=$mode", "-DFERRON_PREFETCH=$($run.ahead)", "-DFERRON_PROFILE=$($run.profile)", "-DKETTLE_HOME=$dir",
            "-DKETTLE_PLUGIN_BASE_FOLDERS=$plugins", '-cp', "$dir;$libs", 'TransportBench',
            $dir, $Csv, $file, $Rows, $run.task) | ForEach-Object { '"' + $_ + '"' }
        $java = Start-Process -FilePath "$JdkHome\bin\java.exe" -WindowStyle Hidden -PassThru -ArgumentList $arguments -RedirectStandardOutput $log -RedirectStandardError "$log.err"
        $handle = $java.Handle # Keep the process handle open for ExitCode on Windows PowerShell.
        $rust = $null
        $jPeak = $wPeak = 0L
        while (!$java.WaitForExit(200)) {
            $java.Refresh()
            if (!$java.HasExited) { $jPeak = [Math]::Max($jPeak, $java.PeakWorkingSet64) }
            if (!$rust -and $mode -ne 'csv') {
                $rust = Get-Process -Name ferron-worker -ErrorAction SilentlyContinue |
                    Where-Object { $_.Path -eq $worker } | Select-Object -First 1
            }
            if ($rust) {
                $rust.Refresh()
                if (!$rust.HasExited) { $wPeak = [Math]::Max($wPeak, $rust.PeakWorkingSet64) }
            }
        }
        $java.WaitForExit()
        $output = Get-Content $log -Raw
        if (($null -ne $java.ExitCode -and $java.ExitCode -ne 0) -or $output -notmatch "RESULT $mode (?:time|verify) (\S+)") {
            Get-Content "$log.err" -Tail 10
            throw "Failed run $log"
        }
        $value = $Matches[1]
        if ($run.profile) {
            if ($output -notmatch 'Ferron Rust profile (\{[^\r\n]+\})') {throw "Missing Rust profile in $log"}
            $stats = $Matches[1] | ConvertFrom-Json
            if ($output -notmatch 'Ferron profile (rows=[^\r\n]+)') {throw "Missing Java profile in $log"}
            foreach ($pair in ($Matches[1] -split ' ')) {
                $key, $number = $pair -split '=',2
                $stats | Add-Member -NotePropertyName $key -NotePropertyValue $number
            }
            $stats | Add-Member round $run.round
            $stats | Add-Member size $size
            $stats | Add-Member task $run.task
            $stats | Export-Csv "$dir\profiles.csv" -NoTypeInformation -Append
        } elseif ($output.Contains('Ferron Rust profile ') -or $output.Contains('Ferron profile rows=')) {
            throw "Unexpected profiling output in $log"
        }
        if ($run.task -eq 'verify') {
            if ($digest -and $digest -cne $value) { throw 'Output digest mismatch' }
            $digest = $value
        }
        $metrics = $null
        if ($mode -ne 'csv') {
            $transport = if ($mode -eq 'ftb1') {'FTB1'} else {'JSON'}
            if (($CompareInputs -or $Binary) -and !$output.Contains("Ferron transport=$transport prefetch=$($run.ahead.ToString().ToLowerInvariant())")) {throw "Wrong transport in $log"}
            if ($output -notmatch 'Ferron COMPLETED (\{[^\r\n]+\})') { throw "Missing metrics in $log" }
            $metrics = $Matches[1] | ConvertFrom-Json
            if ($metrics.totalRead -ne $Rows -or $metrics.rejectedCount -ne 0 -or
                $metrics.chunksSucceeded -ne $metrics.chunksProcessed) {throw "Check counts in $log"}
        }
        if ((!$wPeak -and $mode -ne 'csv') -or !$jPeak) { Write-Warning "Peak unavailable for a short-lived process in $log" }
        $record = [pscustomobject]@{mode=$mode;round=$run.round;prefetch=$run.ahead;profile=$run.profile;size=$size;chunks=$metrics.chunksProcessed;
            task=$run.task;result=$value;javaMiB=[math]::Round($jPeak/1MB,1);rustMiB=[math]::Round($wPeak/1MB,1)}
        $record | Add-Member heapMiB $HeapMiB
        if ($Memory) {
            if ($run.task -eq 'time') {
                if ($output -notmatch 'MEMORY (\d+) (\d+) (\d+)') {throw "Missing memory counters in $log"}
                $record | Add-Member producerMiB ([math]::Round([long]$Matches[1]/1MB,1))
                $record | Add-Member collections ([long]$Matches[2])
                $record | Add-Member gcMs ([long]$Matches[3])
            } else {
                $record | Add-Member -NotePropertyName producerMiB -NotePropertyValue $null
                $record | Add-Member -NotePropertyName collections -NotePropertyValue $null
                $record | Add-Member -NotePropertyName gcMs -NotePropertyValue $null
            }
        }
        $record | Export-Csv "$dir\results.csv" -NoTypeInformation -Append
        $record | ConvertTo-Json -Compress
        $java.Dispose()
        if ($rust) { $rust.Dispose() }
    }
} finally { Pop-Location }
