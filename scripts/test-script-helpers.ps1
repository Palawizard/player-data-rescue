# Tests the script helpers that the build and the smoke test rely on, starting with those whose
# behaviour differs between Windows PowerShell 5.1 and PowerShell 7. CI runs it with both.

. (Join-Path $PSScriptRoot 'common.ps1')
. (Join-Path $PSScriptRoot 'smoke-helpers.ps1')
$failures = 0
function Assert-That {
    param([bool]$Condition, [string]$Name)
    if ($Condition) { Write-Host "ok   $Name" } else { Write-Host "FAIL $Name" -ForegroundColor Red; $script:failures++ }
}

function Get-ErrorMessage {
    param([scriptblock]$Script)
    try { $null = & $Script; return $null } catch { return $_.Exception.Message }
}

# Fake RCON server run in a background runspace. It answers the login and the command with
# 'pong' and counts connections and commands. 'drop-first' closes the first connection before
# the login answer; 'drop-after-command' reads the command and closes without answering.
# With a StopMarker in the counters, it creates that file when it gets a command.
$fakeRconServer = {
    param($Listener, $Mode, $Stats)
    function Read-Exact($Stream, $Count) {
        $buffer = New-Object byte[] $Count
        $offset = 0
        while ($offset -lt $Count) {
            $read = $Stream.Read($buffer, $offset, $Count - $offset)
            if ($read -le 0) { return $null }
            $offset += $read
        }
        return , $buffer
    }
    function Read-Packet($Stream) {
        $length = Read-Exact $Stream 4
        if ($null -eq $length) { return $null }
        $payload = Read-Exact $Stream ([BitConverter]::ToInt32($length, 0))
        if ($null -eq $payload) { return $null }
        return [BitConverter]::ToInt32($payload, 0)
    }
    function Write-Packet($Stream, $Id, $Body) {
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($Body)
        $packet = New-Object byte[] (14 + $bytes.Length)
        [Array]::Copy([BitConverter]::GetBytes([int](10 + $bytes.Length)), 0, $packet, 0, 4)
        [Array]::Copy([BitConverter]::GetBytes([int]$Id), 0, $packet, 4, 4)
        [Array]::Copy($bytes, 0, $packet, 12, $bytes.Length)
        $Stream.Write($packet, 0, $packet.Length)
    }
    while ($true) {
        try { $client = $Listener.AcceptTcpClient() } catch { return }
        $Stats.Connections++
        try {
            if ($Mode -eq 'drop-first' -and $Stats.Connections -eq 1) { continue }
            $stream = $client.GetStream()
            $loginId = Read-Packet $stream
            if ($null -eq $loginId) { continue }
            Write-Packet $stream $loginId ''
            $commandId = Read-Packet $stream
            if ($null -eq $commandId) { continue }
            $Stats.Commands++
            if ($Stats.StopMarker) { [IO.File]::WriteAllText($Stats.StopMarker, 'stop') }
            if ($Mode -eq 'drop-after-command') { continue }
            Write-Packet $stream $commandId 'pong'
        } finally { $client.Close() }
    }
}

function Test-FakeRcon {
    # Runs Invoke-Rcon against the fake server and returns its answer or error and the counters.
    # -Action runs instead of Invoke-Rcon, with the port, and its result is returned as Result.
    param([string]$Mode, [int]$Retries, [string]$Pattern, [scriptblock]$Action, [string]$StopMarker)
    $listener = New-Object System.Net.Sockets.TcpListener -ArgumentList ([System.Net.IPAddress]::Loopback), 0
    $listener.Start()
    $stats = [hashtable]::Synchronized(@{ Connections = 0; Commands = 0; StopMarker = $StopMarker })
    $shell = [powershell]::Create()
    [void]$shell.AddScript($fakeRconServer).AddArgument($listener).AddArgument($Mode).AddArgument($stats)
    $handle = $shell.BeginInvoke()
    try {
        $port = $listener.LocalEndpoint.Port
        if ($Action) { return @{ Result = (& $Action $port); Connections = $stats.Connections; Commands = $stats.Commands } }
        $script:answer = $null
        $script:sent = $null
        try { $script:answer = Invoke-Rcon -Port $port -Password 'p' -Command 'ping' -Retries $Retries -Pattern $Pattern; $errorMessage = $null }
        catch { $errorMessage = $_.Exception.Message; $script:sent = $_.Exception.Data['CommandSent'] }
        return @{ Answer = $script:answer; Error = $errorMessage; Sent = $script:sent; Connections = $stats.Connections; Commands = $stats.Commands }
    } finally {
        $listener.Stop()
        [void]$shell.EndInvoke($handle)
        $shell.Dispose()
    }
}

$dir = Join-Path ([IO.Path]::GetTempPath()) ([IO.Path]::GetRandomFileName())
New-Item -ItemType Directory -Path $dir | Out-Null
try {
    $band = @((Get-VersionMatrix).bands)[0]
    $loader = $band.loaders.(@(Get-LoaderNames $band)[0])
    $inputs = @(Get-SmokeInputFiles $loader)
    $smokeScript = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'prod-smoke.ps1') -Raw
    $sourced = @([regex]::Matches($smokeScript, "(?m)^\. \(Join-Path \`$PSScriptRoot '([^']+)'\)") | ForEach-Object { $_.Groups[1].Value })
    $missing = @(@('prod-smoke.ps1') + $sourced | Where-Object { $inputs -notcontains (Join-Path $PSScriptRoot $_) })
    Assert-That (($sourced.Count -ge 4) -and ($missing.Count -eq 0)) "the smoke key covers prod-smoke.ps1 and every script it dot-sources (missing: $($missing -join ', '))"
    Assert-That ($inputs -contains (Join-Path (Get-BandDirectory $loader) 'gradle.properties')) "the smoke key covers the band's gradle.properties (loader version)"

    $first = Join-Path $dir 'first.txt'
    $second = Join-Path $dir 'second.txt'
    Set-Content -LiteralPath $first -Value 'a' -Encoding ascii
    Set-Content -LiteralPath $second -Value 'b' -Encoding ascii
    $before = Get-FilesHash @($first, $second)
    Set-Content -LiteralPath $second -Value 'c' -Encoding ascii
    Assert-That (($before) -and ($before -ne (Get-FilesHash @($first, $second)))) 'Get-FilesHash changes when one file changes'
    Assert-That ($null -eq (Get-FilesHash @($first, (Join-Path $dir 'none.txt')))) 'Get-FilesHash gives no key when a file is missing'

    # Same layout as a band: build/libs and the test mod JAR, then their copies in the server's mods folder.
    $libs = New-Item -ItemType Directory -Path (Join-Path $dir 'libs')
    $mods = New-Item -ItemType Directory -Path (Join-Path $dir 'mods')
    Set-Content -LiteralPath (Join-Path $libs 'mod.jar') -Value 'mod' -Encoding ascii
    Set-Content -LiteralPath (Join-Path $libs 'pdrtest.jar') -Value 'testmod' -Encoding ascii
    $built = @((Join-Path $libs 'mod.jar'), (Join-Path $libs 'pdrtest.jar'))
    $recordFile = Join-Path $dir 'recorded-jars.txt'
    Copy-SmokeJars -Jars $built -ModsDir $mods -HashFile $recordFile
    # The S10 run removes the release JAR after the first boot.
    Remove-Item -LiteralPath (Join-Path $mods 'mod.jar')
    $key = Get-SmokeKey -JarHash (Get-FilesHash $built) -InputHash 'inputs'
    Assert-That (($key) -and ($key -eq (Get-SmokeKey -JarHash (Read-SmokeJarHash $recordFile) -InputHash 'inputs'))) 'the smoke key of the built JARs equals the key recorded for the copies, after S10 removed one'
    Assert-That ((Test-Path -LiteralPath (Join-Path $mods 'pdrtest.jar')) -and ((Get-ChildItem -LiteralPath $mods).Count -eq 1)) 'Copy-SmokeJars copies the JARs into the mods folder'
    $bandJars = @(Get-BuiltSmokeJars -Band $band -LoaderName @(Get-LoaderNames $band)[0] -ModVersion '9.9.9')
    Assert-That (($bandJars.Count -eq 2) -and ($bandJars[0] -like "*build?libs?$($loader.artifact)-9.9.9.jar") -and ($bandJars[1] -like '*build?testmod?pdrtest-*.jar')) 'Get-BuiltSmokeJars lists the release JAR, then the test mod JAR'
    Assert-That ($key -ne (Get-SmokeKey -JarHash (Get-FilesHash $built) -InputHash 'changed')) 'the smoke key changes when the input files change'
    Set-Content -LiteralPath (Join-Path $libs 'mod.jar') -Value 'mod rebuilt' -Encoding ascii
    Assert-That ($key -ne (Get-SmokeKey -JarHash (Get-FilesHash $built) -InputHash 'inputs')) 'the smoke key changes when a JAR changes'
    Assert-That ($null -eq (Get-SmokeKey -JarHash (Get-FilesHash $built) -InputHash '')) 'no smoke key without the input hash'
    Assert-That ($null -eq (Get-SmokeKey -JarHash (Get-FilesHash @($built[0], (Join-Path $libs 'none.jar'))) -InputHash 'inputs')) 'no smoke key when a JAR is missing'

    # Written as prod-smoke.ps1 writes smoke-jars.txt, then read as prod-smoke-all.ps1 reads it.
    $jarsFile = Join-Path $dir 'smoke-jars.txt'
    Set-Content -LiteralPath $jarsFile -Value (Get-FilesHash $built) -Encoding ascii
    Assert-That ((Read-SmokeJarHash $jarsFile) -eq (Get-FilesHash $built)) 'Read-SmokeJarHash reads the hash of the loaded JARs'
    Set-Content -LiteralPath $jarsFile -Value (Get-FilesHash @($built[0], (Join-Path $libs 'none.jar'))) -Encoding ascii
    $emptyRead = Get-ErrorMessage { Read-SmokeJarHash $jarsFile }
    Assert-That (($null -eq $emptyRead) -and ('' -eq (Read-SmokeJarHash $jarsFile))) "Read-SmokeJarHash reads an empty file when a loaded JAR was missing ($emptyRead)"
    Assert-That ($null -ne (Get-ErrorMessage { Read-SmokeJarHash (Join-Path $dir 'none.txt') })) 'Read-SmokeJarHash fails when the file is missing'

    $exitArgs = @{
        FilePath               = (Get-Process -Id $PID).Path
        ArgumentList           = @('-NoProfile', '-Command', 'exit 3')
        RedirectStandardOutput = (Join-Path $dir 'exit.out')
        RedirectStandardError  = (Join-Path $dir 'exit.err')
    }
    if ($OnWindows) { $exitArgs.WindowStyle = 'Hidden' }
    $exiting = Start-WatchedProcess $exitArgs
    $exiting.WaitForExit()
    Assert-That ($exiting.ExitCode -eq 3) "Start-WatchedProcess reads the exit code of the process ($($exiting.ExitCode))"

    # Same layout as the results.json that prod-smoke-all.ps1 writes.
    $one = Join-Path $dir 'one.json'
    Set-Content -LiteralPath $one -Encoding utf8 -Value '[{"Band":"b1","Loader":"forge","Status":"PASS","Detail":"d","SmokeKey":"k1"}]'
    $passed = Read-PassedSmokeKeys $one
    Assert-That (($passed.Count -eq 1) -and ($passed['b1/forge'] -eq 'k1')) 'results.json with one entry'
    $three = Join-Path $dir 'three.json'
    Set-Content -LiteralPath $three -Encoding utf8 -Value ('[{"Band":"b1","Loader":"forge","Status":"PASS","Detail":"d","SmokeKey":"k1"},' +
        '{"Band":"b2","Loader":"neoforge","Status":"FAIL","Detail":"d","SmokeKey":null},' +
        '{"Band":"b3","Loader":"neoforge","Status":"PASS","Detail":"d","SmokeKey":"k3"}]')
    $passed = Read-PassedSmokeKeys $three
    Assert-That (($passed.Count -eq 2) -and ($passed['b1/forge'] -eq 'k1') -and ($passed['b3/neoforge'] -eq 'k3')) 'results.json with several entries keeps the PASS ones'

    # The loader installers write to stderr, which ends a 5.1 script under the 'Stop' preference
    # that common.ps1 sets.
    $captureLog = Join-Path $dir 'capture.log'
    if ($OnWindows) { $capture = Invoke-NativeCapture -FilePath 'cmd.exe' -Arguments @('/c', 'echo out& echo err 1>&2& exit /b 3') -LogPath $captureLog }
    else { $capture = Invoke-NativeCapture -FilePath 'sh' -Arguments @('-c', 'echo out; echo err >&2; exit 3') -LogPath $captureLog }
    Assert-That ($capture.Code -eq 3) 'Invoke-NativeCapture returns the exit code of a command that writes to stderr'
    Assert-That (($capture.Output -match 'out') -and ($capture.Output -match 'err')) 'Invoke-NativeCapture keeps stdout and stderr'
    $logged = Get-Content -LiteralPath $captureLog -Raw
    Assert-That (($logged -match 'out') -and ($logged -match 'err')) 'Invoke-NativeCapture writes stdout and stderr to its log'
    # The command reads the log while it still runs: an installer that hangs must leave its lines.
    $liveLog = Join-Path $dir 'live.log'
    $readBack = "Write-Output first; Start-Sleep -Seconds 1; if ((Get-Content -LiteralPath '$liveLog' -Raw) -match 'first') { 'seen' } else { 'unseen' }"
    $live = Invoke-NativeCapture -FilePath (Get-Process -Id $PID).Path -Arguments @('-NoProfile', '-Command', $readBack) -LogPath $liveLog
    Assert-That ($live.Output -match 'seen' -and $live.Output -notmatch 'unseen') "Invoke-NativeCapture writes each line to its log as it comes ($($live.Output.Trim()))"
    # A server writes its log while the smoke test measures it.
    $growing = Join-Path $dir 'growing.log'
    [System.IO.File]::WriteAllText($growing, 'start')
    $writer = Start-Job -ArgumentList $growing -ScriptBlock {
        param($path)
        $line = 'x' * 200 + "`n"
        for ($i = 0; $i -lt 20000; $i++) { [System.IO.File]::AppendAllText($path, $line) }
    }
    $lengths = @()
    while ($writer.State -eq 'NotStarted' -or $writer.State -eq 'Running') { $lengths += (Read-LogText -Path $growing).Length }
    Remove-Job -Job $writer -Force
    $sorted = @($lengths | Sort-Object)
    Assert-That ($lengths.Count -gt 20 -and $lengths[-1] -gt 200 -and ($lengths -join ',') -eq ($sorted -join ',')) "Read-LogText gives the whole text of a file that grows ($($lengths.Count) reads)"
    Assert-That ((Read-LogText -Path (Join-Path $dir 'missing.log')) -eq '') 'Read-LogText gives nothing for a missing file'
    # CI shells end with 'exit $LASTEXITCODE': the 3 above must not become the script's result.
    $global:LASTEXITCODE = 0

    # Run the way a user runs it, in a new process of the same PowerShell with -File and no -Path.
    $shellExe = (Get-Process -Id $PID).Path
    $compat = Invoke-NativeCapture -FilePath $shellExe -Arguments @('-NoProfile', '-File', (Join-Path $PSScriptRoot 'check-powershell-compat.ps1'))
    $global:LASTEXITCODE = 0
    Assert-That (($compat.Code -eq 0) -and ($compat.Output -match 'Checked [1-9][0-9]* script')) "check-powershell-compat.ps1 finds the scripts folder by itself ($($compat.Output.Trim()))"

    # The entry scripts check their filters before any build or server, so an unknown band ends them at once.
    foreach ($entry in 'prod-smoke-all.ps1', 'build-all-version-bands.ps1', 'check-release-artifacts.ps1') {
        $message = Get-ErrorMessage { & (Join-Path $PSScriptRoot $entry) -OnlyBands 'nope' }
        Assert-That ($message -like "Unknown band 'nope'*") "$entry stops on an unknown band ($message)"
    }
    # The type, not the message, which Windows PowerShell 5.1 translates.
    $rejection = $null
    try { & (Join-Path $PSScriptRoot 'prod-smoke-all.ps1') -OnlyLoaders '' } catch { $rejection = $_.Exception.GetType().Name }
    Assert-That ($rejection -like 'ParameterBinding*') "prod-smoke-all.ps1 rejects an empty loader filter ($rejection)"

    $properties = @(Get-SmokeServerProperties -ServerPort 25566 -RconPort 25576 -RconPassword 'p')
    Assert-That ($properties -contains 'server-ip=127.0.0.1') 'the smoke server and its RCON listen on 127.0.0.1 only'

    Assert-That ($null -eq (Get-ErrorMessage { Assert-BandSelection })) 'Assert-BandSelection accepts no filter'
    Assert-That ($null -eq (Get-ErrorMessage { Assert-BandSelection -OnlyBands @($band.id) })) 'Assert-BandSelection accepts a known band'
    Assert-That ((Get-ErrorMessage { Assert-BandSelection -OnlyBands @('nope') }) -like 'Unknown band*') 'Assert-BandSelection refuses an unknown band'
    Assert-That ((Get-ErrorMessage { Assert-BandSelection -OnlyBands @('') }) -like "Unknown band ''*") 'Assert-BandSelection refuses an empty band name'
    $absent = @('forge', 'fabric', 'neoforge') | Where-Object { -not $band.loaders.$_ } | Select-Object -First 1
    if ($absent) {
        Assert-That ((Get-ErrorMessage { Assert-BandSelection -OnlyBands @($band.id) -OnlyLoaders @($absent) }) -like 'No band and loader match*') 'Assert-BandSelection refuses a filter that selects nothing'
    }

    # Real smoke boots trimmed to the boot, a few scenario lines and the shutdown (scripts/fixtures/README.md).
    $nl = [Environment]::NewLine
    $boots = @(
        @{ Name = 'NeoForge 1.21.1'; File = 'neoforge-1.21.1-boot.log'; Loaded = '[playerdatarescue] loaded on neoforge, band 1.21-1.21.4' }
        @{ Name = 'Fabric 26.3'; File = 'fabric-26.3-boot.log'; Loaded = '[playerdatarescue] loaded on fabric, band 26.3' }
    )
    foreach ($boot in $boots) {
        $bootLog = Get-Content -LiteralPath (Join-Path $PSScriptRoot "fixtures/$($boot.File)") -Raw
        $bootLines = @($bootLog -split "`r?`n")
        $doneAt = @(0..($bootLines.Count - 1) | Where-Object { $bootLines[$_] -match 'Done \(' })[0]
        $modWarning = @($bootLines | Where-Object { $_ -match '/WARN\]: .*\[playerdatarescue\]|\[playerdatarescue/\]: .*' -and $_ -match '/WARN\]' })[0]
        function Get-BootVerdict {
            param([hashtable]$Change = @{})
            $verdictArgs = @{ Log = $bootLog; ModId = 'playerdatarescue'; ExpectedLine = $boot.Loaded; WithoutMod = $false
                Started = $true; StopSent = $true; Killed = $false; ExitCode = 0; ScenarioError = ''; OutputTail = '' }
            foreach ($key in $Change.Keys) { $verdictArgs[$key] = $Change[$key] }
            return Get-SmokeVerdict @verdictArgs
        }
        function Test-OneProblem {
            param([hashtable]$Change, [string]$Like, [string]$Name)
            $problems = @((Get-BootVerdict $Change).Problems)
            Assert-That (($problems.Count -eq 1) -and ($problems[0] -like $Like)) "$($boot.Name): $Name"
            if ($problems.Count -ne 1) { Write-Host "     problems: $($problems -join ' | ')" }
        }
        $verdict = Get-BootVerdict
        Assert-That ((@($verdict.Problems).Count -eq 0) -and ($verdict.LoadedLine.EndsWith($boot.Loaded))) "$($boot.Name): a clean boot passes, with the mod's warnings of the scenarios"
        Assert-That ([bool]$modWarning) "$($boot.Name): the fixture has a warning of the mod during the scenarios"
        # Copied from a Forge 26.3 smoke log of 2026-11-24: the release JAR had no pack.mcmeta yet.
        $packLine = '[24nov.2026 16:06:27.947] [main/WARN] [net.minecraft.server.packs.repository.Pack/]: Missing metadata in pack mod:playerdatarescue'
        $withPack = ($bootLines[0..($doneAt - 1)] + $packLine + $bootLines[$doneAt..($bootLines.Count - 1)]) -join $nl
        Test-OneProblem @{ Log = $withPack } '*about the mod: *Missing metadata in pack mod:playerdatarescue' 'a loader warning about the mod resources fails'
        $warnAtBoot = ($bootLines[0..($doneAt - 1)] + $modWarning + $bootLines[$doneAt..($bootLines.Count - 1)]) -join $nl
        Test-OneProblem @{ Log = $warnAtBoot } '*about the mod: *' "a warning of the mod while the server boots fails"
        Test-OneProblem @{ Log = "$bootLog$nl$modWarning" } '*about the mod: *' "a warning of the mod while the server stops fails"
        $stopAt = @(0..($bootLines.Count - 1) | Where-Object { $bootLines[$_] -match 'Stopping (the )?server' })[0]
        $errorAtBoot = $modWarning -replace '/WARN\]', '/ERROR]'
        $errorLog = ($bootLines[0..($doneAt - 1)] + $errorAtBoot + $bootLines[$doneAt..($bootLines.Count - 1)]) -join $nl
        Test-OneProblem @{ Log = $errorLog } '*about the mod: *ERROR*' 'an error of the mod while the server boots fails'
        $packInScenarios = ($bootLines[0..($stopAt - 1)] + $packLine + $bootLines[$stopAt..($bootLines.Count - 1)]) -join $nl
        Test-OneProblem @{ Log = $packInScenarios } '*about the mod: *Missing metadata*' 'a loader warning about the mod resources during the scenarios fails'
        $noShutdown = @($bootLines | Where-Object { $_ -notmatch 'Stopping (the )?server' }) -join $nl
        Test-OneProblem @{ Log = $noShutdown } 'did not log a clean shutdown.' 'a run without the shutdown lines fails'
        $problems = @((Get-BootVerdict @{ ScenarioError = 'S1 failed'; StopSent = $false; StopError = 'refused'; Killed = $true; ExitCode = 137 }).Problems)
        Assert-That (($problems.Count -eq 3) -and ($problems -contains 'S1 failed')) "$($boot.Name): a failed scenario stays in the report when the stop fails and the server is killed"
        # The mod's own warning counts only outside the scenarios; a warning about its resources counts anywhere.
        $misplaced = @()
        for ($at = 1; $at -lt $bootLines.Count; $at++) {
            $withLine = ($bootLines[0..($at - 1)] + $modWarning + $bootLines[$at..($bootLines.Count - 1)]) -join $nl
            $flagged = @((Get-BootVerdict @{ Log = $withLine }).Problems).Count -gt 0
            $outside = ($at -le $doneAt) -or ($at -gt $stopAt)
            if ($flagged -ne $outside) { $misplaced += $at }
            $withPack = ($bootLines[0..($at - 1)] + $packLine + $bootLines[$at..($bootLines.Count - 1)]) -join $nl
            if (@((Get-BootVerdict @{ Log = $withPack }).Problems).Count -eq 0) { $misplaced += "pack@$at" }
        }
        Assert-That ($misplaced.Count -eq 0) "$($boot.Name): warnings are checked at the right lines (wrong at: $($misplaced -join ', '))"
        Test-OneProblem @{ Log = $bootLog.Replace($boot.Loaded, '[playerdatarescue] starting') } "*has no*line." 'a boot without the loaded line fails'
        Test-OneProblem @{ WithoutMod = $true } '*still loaded the mod*' 'the run without the release JAR fails when the mod loaded'
        # The world still lists the mod's data pack once the JAR is gone. Copied from the same Forge log.
        $missingPack = '[24nov.2026 16:06:27.948] [main/WARN] [net.minecraft.server.MinecraftServer/]: Missing data pack mod:playerdatarescue'
        $withoutMod = (@($bootLines | Where-Object { -not $_.Contains($boot.Loaded) }) + $missingPack) -join $nl
        $problems = @((Get-BootVerdict @{ WithoutMod = $true; Log = $withoutMod }).Problems)
        Assert-That ($problems.Count -eq 0) "$($boot.Name): the run without the release JAR accepts the warning about its missing data pack"
        if ($problems.Count -ne 0) { Write-Host "     problems: $($problems -join ' | ')" }
        Test-OneProblem @{ StopSent = $false; StopError = 'Connection refused' } '*could not be stopped over RCON: Connection refused' 'a server RCON could not stop fails'
        Test-OneProblem @{ StopSent = $false; ExitedBeforeStop = $true } 'exited before the stop command.' 'a server that exits before the stop command fails'
        Test-OneProblem @{ Killed = $true; ExitCode = 137 } '*was killed.' 'a server killed after the timeout fails'
        Test-OneProblem @{ Killed = $true; ExitCode = 137; StopError = 'RCON connection closed.' } '*was killed. The answer to the stop command was lost: RCON connection closed.' 'a killed server keeps the error of its stop command'
        Test-OneProblem @{ Killed = $true; ExitCode = $null; StopError = 'RCON connection closed.' } '*still running after the kill. The answer to the stop command was lost: RCON connection closed.' 'a server still running after the kill keeps the error of its stop command'
        Test-OneProblem @{ ExitCode = 1; StopError = 'RCON connection closed.' } 'exited with code 1. The answer to the stop command was lost: RCON connection closed.' 'a server that exits with an error code keeps the error of its stop command'
        Test-OneProblem @{ Killed = $true; ExitCode = $null } '*still running after the kill.' 'a server the kill could not stop fails'
        Test-OneProblem @{ Killed = $true; ExitCode = $null; KillError = 'Access is denied' } '*still running after the kill (Access is denied).' 'a failed kill keeps its cause'
        Test-OneProblem @{ ExitCode = 1 } 'exited with code 1.' 'a server that exits with an error code fails'
        Test-OneProblem @{ ExitCode = $null } 'left no exit code.' 'a server whose exit code is unknown fails'
        Test-OneProblem @{ ScenarioError = 'S1 failed' } 'S1 failed' 'a failed scenario is reported'
    }
    $problems = @((Get-SmokeVerdict -Log '' -ModId 'playerdatarescue' -ExpectedLine 'x' -WithoutMod $false -Started $false -StopSent $false -ScenarioError '' -OutputTail 'Caused by: java.lang.NullPointerException').Problems)
    Assert-That (($problems.Count -eq 1) -and ($problems[0] -like '*never reached*NullPointerException')) 'a server that never started fails and shows its output'

    # A fake server answers the join client's login with bytes that end too early: the client must
    # report a truncated packet, not the server closing the connection.
    function Invoke-JoinBotAgainst {
        param([byte[]]$Answer)
        $listener = New-Object System.Net.Sockets.TcpListener -ArgumentList ([System.Net.IPAddress]::Loopback), 0
        $listener.Start()
        $fakeServer = [powershell]::Create()
        [void]$fakeServer.AddScript({
                param($Listener, $Answer)
                $client = $Listener.AcceptTcpClient()
                try {
                    $stream = $client.GetStream()
                    $buffer = New-Object byte[] 1024
                    [void]$stream.Read($buffer, 0, $buffer.Length)
                    $stream.Write($Answer, 0, $Answer.Length)
                    Start-Sleep -Seconds 2
                } finally { $client.Close() }
            }).AddArgument($listener).AddArgument($Answer)
        $fakeHandle = $fakeServer.BeginInvoke()
        try {
            $run = Invoke-NativeCapture -FilePath (Get-JavaExe -Version 21) -Arguments @((Join-Path $ProjectRoot 'testmod/join-bot/JoinBot.java'),
                '--port', "$($listener.LocalEndpoint.Port)", '--protocol', '767', '--name', 'TruncBot', '--timeout-seconds', '20')
            $global:LASTEXITCODE = 0
            return $run
        } finally {
            $listener.Stop()
            [void]$fakeServer.EndInvoke($fakeHandle)
            $fakeServer.Dispose()
        }
    }
    # A login disconnect packet whose reason says 5 bytes and holds none.
    $botRun = Invoke-JoinBotAgainst -Answer ([byte[]](2, 0, 5))
    Assert-That (($botRun.Output -match 'truncated 2-byte packet in phase LOGIN') -and ($botRun.Code -eq 4)) "the join client reports a truncated packet ($($botRun.Output.Trim()))"
    # Set Compression (login packet 3) with threshold 0, then an empty frame.
    $botRun = Invoke-JoinBotAgainst -Answer ([byte[]](2, 3, 0, 0))
    Assert-That (($botRun.Output -match 'truncated 0-byte frame in phase LOGIN') -and ($botRun.Code -eq 4)) "the join client reports a truncated compressed frame ($($botRun.Output.Trim()))"
    # Login Success, then a configuration disconnect whose NBT reason is a byte array that says 5
    # bytes and holds none.
    $botRun = Invoke-JoinBotAgainst -Answer ([byte[]](1, 2, 6, 2, 7, 0, 0, 0, 5))
    Assert-That (($botRun.Output -match 'truncated 6-byte packet in phase CONFIGURATION') -and ($botRun.Code -eq 4)) "the join client reports a truncated NBT array ($($botRun.Output.Trim()))"

    # A port nothing listens on: taken from a listener stopped right away.
    $probe = New-Object System.Net.Sockets.TcpListener -ArgumentList ([System.Net.IPAddress]::Loopback), 0
    $probe.Start()
    $closedPort = $probe.LocalEndpoint.Port
    $probe.Stop()
    Assert-That ((Get-ErrorMessage { Invoke-Rcon -Port $closedPort -Password 'p' -Command 'ping' -Retries 1 }) -like '*no login after 2 attempt(s)*') 'Invoke-Rcon gives up on a closed port after its retries'
    $closedSent = try { Invoke-Rcon -Port $closedPort -Password 'p' -Command 'ping'; 'no error' } catch { $_.Exception.Data['CommandSent'] }
    Assert-That ($closedSent -ne $true) 'Invoke-Rcon does not say a command left when it never logged in'
    $result = Test-FakeRcon -Mode 'drop-first' -Retries 3
    Assert-That (($result.Answer -eq 'pong') -and ($result.Connections -eq 2) -and ($result.Commands -eq 1)) 'Invoke-Rcon retries a login the server dropped'
    $result = Test-FakeRcon -Mode 'drop-after-command' -Retries 3
    Assert-That (($result.Error -like "RCON 'ping'*failed*") -and ($result.Connections -eq 1) -and ($result.Commands -eq 1)) 'Invoke-Rcon never sends a command twice'
    Assert-That ($result.Sent -eq $true) 'Invoke-Rcon says the command left when its answer is lost'
    $result = Test-FakeRcon -Mode 'answer' -Pattern '^pong$'
    Assert-That (($result.Answer -eq 'pong') -and ($null -eq $result.Error)) 'Invoke-Rcon returns an answer that matches the expected one'
    $result = Test-FakeRcon -Mode 'answer' -Pattern '^Made OpBot a server operator'
    Assert-That (($result.Error -like "RCON 'ping' answered 'pong', expected*") -and ($result.Commands -eq 1)) 'Invoke-Rcon fails on an unexpected answer'

    # Stop-SmokeServer against a process standing for a server: it ends 2 s after the fake RCON got
    # the stop, and after 60 s without one.
    $stopMarker = Join-Path $dir 'stop.marker'
    $serverScript = "`$end = (Get-Date).AddSeconds(60); while (-not (Test-Path -LiteralPath '$stopMarker') -and ((Get-Date) -lt `$end)) { Start-Sleep -Milliseconds 100 }; Start-Sleep -Seconds 2"
    $serverArgs = @{
        FilePath               = (Get-Process -Id $PID).Path
        ArgumentList           = @('-NoProfile', '-Command', $serverScript)
        RedirectStandardOutput = (Join-Path $dir 'server.out')
        RedirectStandardError  = (Join-Path $dir 'server.err')
    }
    if ($OnWindows) { $serverArgs.WindowStyle = 'Hidden' }
    foreach ($mode in 'answer', 'drop-after-command') {
        Remove-Item -LiteralPath $stopMarker -ErrorAction SilentlyContinue
        $server = Start-WatchedProcess $serverArgs
        try {
            $result = Test-FakeRcon -Mode $mode -StopMarker $stopMarker -Action { param($port) Stop-SmokeServer -Process $server -Port $port -Password 'p' -Retries 3 -WaitSeconds 30 }
            $stop = $result.Result
            Assert-That ($stop.StopSent -and (-not $stop.ExitedBeforeStop) -and $server.HasExited -and ($result.Commands -eq 1)) "Stop-SmokeServer sends one stop and waits for the server when the answer is $mode (sent: $($stop.StopSent), error: $($stop.StopError))"
        } finally { if (-not $server.HasExited) { $server.Kill() } }
    }
    Remove-Item -LiteralPath $stopMarker -ErrorAction SilentlyContinue
    $server = Start-WatchedProcess $serverArgs
    try {
        $stop = Stop-SmokeServer -Process $server -Port $closedPort -Password 'p' -Retries 0 -WaitSeconds 30
        Assert-That ((-not $stop.StopSent) -and ($stop.StopError -like '*no login*') -and (-not $server.HasExited)) "Stop-SmokeServer does not wait for a server it could not reach ($($stop.StopError))"
    } finally { if (-not $server.HasExited) { $server.Kill() } }
    $server.WaitForExit()
    $stop = Stop-SmokeServer -Process $server -Port $closedPort -Password 'p' -Retries 0
    Assert-That ($stop.ExitedBeforeStop -and (-not $stop.StopSent) -and ($null -eq $stop.StopError)) 'Stop-SmokeServer sees a server that exited before the stop'
    # Real answers: item, effect, summon, ride and tp copied from the smoke logs of 2026-12-11
    # (1.20.1, 1.21.1 and 26.3), save from the Fabric 1.20.1 CI log of the same day; op and game
    # mode from the en_us.json of those servers.
    & {
        . (Join-Path $PSScriptRoot 'smoke-scenarios.ps1')
        $realAnswers = @(
            @{ Kind = 'Item'; Player = 'S1Bot'; Answer = 'Replaced a slot on S1Bot with [Brick]' }
            @{ Kind = 'Item'; Player = 'S16Bot'; Answer = 'Replaced 1 slot(s) on S16Bot with [Brick]' }
            @{ Kind = 'Box'; Player = 'S17Bot'; Answer = 'Replaced a slot on S17Bot with [Shulker Box]' }
            @{ Kind = 'Box'; Player = 'S17Bot'; Answer = 'Replaced 1 slot(s) on S17Bot with [Shulker Box]' }
            @{ Kind = 'AnyItem'; Player = 'S12Bot'; Answer = 'Replaced a slot on S12Bot with [Diamond Chestplate]' }
            @{ Kind = 'AnyItem'; Player = 'S12Bot'; Answer = 'Replaced 1 slot(s) on S12Bot with [Diamond Sword]' }
            @{ Kind = 'Enchant'; Player = 'S12Bot'; Answer = "Applied enchantment Sharpness III to S12Bot's item" }
            @{ Kind = 'Effect'; Player = 'S3Bot'; Answer = 'Applied effect Speed to S3Bot' }
            @{ Kind = 'Summon'; Player = 'S4Bot'; Answer = 'Summoned new Minecart' }
            @{ Kind = 'Ride'; Player = 'S4Bot'; Answer = 'S4Bot started riding Minecart' }
            @{ Kind = 'Op'; Player = 'OpBot'; Answer = 'Made OpBot a server operator' }
            @{ Kind = 'Op'; Player = 'OpBot'; Answer = 'Nothing changed. The player already is an operator' }
            @{ Kind = 'Op'; Player = 'OpClient'; Answer = 'Nothing changed. The player is already an operator' }
            @{ Kind = 'GameMode'; Player = 'TpBot'; Answer = "Set TpBot's game mode to Creative Mode" }
            @{ Kind = 'Teleport'; Player = 'TpBot'; Answer = 'Teleported TpBot to 999.500000, 100.000000, 10.500000' }
            @{ Kind = 'Save'; Player = ''; Answer = 'Saving the game (this may take a moment!)Saved the game' }
        )
        # Answers of a command the server could not run.
        $failedAnswers = @('No entity was found', 'Unknown or incomplete command, see below for error', 'That player does not exist')
        $wrong = @()
        foreach ($real in $realAnswers) {
            $pattern = Get-RconAnswer -Kind $real.Kind -Player $real.Player
            if ($real.Answer -notmatch $pattern) { $wrong += "$($real.Kind) refuses '$($real.Answer)'" }
            foreach ($failed in $failedAnswers) { if ($failed -match $pattern) { $wrong += "$($real.Kind) accepts '$failed'" } }
        }
        Assert-That ($wrong.Count -eq 0) "the RCON answer patterns match the real answers only ($($wrong -join '; '))"
        $kinds = @($realAnswers | ForEach-Object { $_.Kind } | Sort-Object -Unique)
        $untested = @($rconAnswers.Keys | Where-Object { $_ -notin $kinds })
        Assert-That ($untested.Count -eq 0) "every RCON answer pattern has a real answer ($($untested -join ', '))"
        $unchecked = @($scenarioDefinitions | Where-Object { @($_.Setup | Where-Object { -not $_.Answer }).Count -gt 0 } | ForEach-Object { $_.Id })
        Assert-That ($unchecked.Count -eq 0) "every scenario setup command checks its answer ($($unchecked -join ', '))"
    }

    # A failed step waits once for its join client, and reports its own error even when the client
    # fails too. The client, the server log and RCON are fakes here.
    & {
        . (Join-Path $PSScriptRoot 'smoke-scenarios.ps1')
        . (Join-Path $PSScriptRoot 'smoke-restore.ps1')
        . (Join-Path $PSScriptRoot 'smoke-drops.ps1')
        $serverDir = $dir
        $ProjectRoot = $dir
        $Loader = 'fabric'
        $band = @{ compileTarget = '1.20.1' }
        $calls = @{}
        function Get-LatestLogLength { return 0 }
        function Start-JoinBot { param([string]$Player, [int]$StaySeconds) return @{ Player = $Player } }
        function Wait-JoinBot {
            param([hashtable]$Bot)
            $calls.Waits++
            if ($calls.BotFails) { throw 'join client timeout' }
            return 'left after staying'
        }
        function Wait-ForLog { param([long]$Offset, [string]$Pattern) return ($Pattern -notmatch $calls.MissingLine) }
        function Invoke-RconCommand {
            param([string]$Command, [string]$Pattern)
            if ($Command -match $calls.Refused) { throw "refused $Command" }
            return 'ok'
        }
        $scenario = @($scenarioDefinitions | Where-Object { $_.Setup })[0]
        $cases = @(
            @{ Name = 'refused setup'; Run = { Invoke-PrepareJoin -Scenario $scenario -Modes '' -RunSetup $true }; Refused = '.'; Expect = 'refused *' }
            @{ Name = 'setup login'; Run = { Invoke-PrepareJoin -Scenario $scenario -Modes '' -RunSetup $true }; MissingLine = 'logged in'; Expect = '*never logged in while preparing.' }
            @{ Name = 'refused op'; Run = { Start-Operator -StaySeconds 5 }; Refused = '^op '; Expect = 'refused op OpBot' }
            @{ Name = 'op login'; Run = { Start-Operator -StaySeconds 5 }; MissingLine = 'logged in'; Expect = 'OpBot never logged in.' }
            @{ Name = 'refused save'; Run = { Save-HostDataFixture }; Refused = '^save-all'; Expect = 'refused save-all flush' }
            @{ Name = 'no host data'; Run = { Save-HostDataFixture }; MissingLine = 'host player'; Expect = 'S8: the test mod did not write the host data.' }
            @{ Name = 'refused game mode'; Run = { Invoke-TeleportCheck }; Refused = '^gamemode '; Expect = 'refused gamemode creative TpBot' }
            @{ Name = 'restore login'; Run = { Invoke-RestoreJoin -ScenarioId 'S16' -Player 'S16Bot' -Modes '' }; MissingLine = 'logged in'; Expect = 'S16: S16Bot never logged in.' }
        )
        $wrong = @()
        foreach ($case in $cases) {
            foreach ($botFails in $false, $true) {
                $calls.Waits = 0
                $calls.BotFails = $botFails
                $calls.Refused = if ($case.Refused) { $case.Refused } else { '^none such command$' }
                $calls.MissingLine = if ($case.MissingLine) { $case.MissingLine } else { '^none such line$' }
                $message = try { & $case.Run | Out-Null; 'no error' } catch { $_.Exception.Message }
                if (($message -notlike $case.Expect) -or ($calls.Waits -ne 1)) { $wrong += "$($case.Name) (client fails: $botFails): '$message', $($calls.Waits) wait(s)" }
            }
        }
        Assert-That ($wrong.Count -eq 0) "a failed step waits for its join client and reports its own error ($($wrong -join '; '))"
        $calls.Refused = '^none such command$'
        $calls.MissingLine = '^none such line$'
        $calls.Waits = 0
        $calls.BotFails = $false
        $saved = Save-HostDataFixture
        Assert-That (($saved -eq 'S8 fixture: level.dat with the host data of S8Bot saved') -and ($calls.Waits -eq 1)) "the S8 fixture waits once for its join client ($saved, $($calls.Waits) wait(s))"
        $calls.Waits = 0
        $calls.BotFails = $true
        $message = try { Save-HostDataFixture | Out-Null; 'no error' } catch { $_.Exception.Message }
        Assert-That (($message -eq 'join client timeout') -and ($calls.Waits -eq 1)) "the S8 fixture fails when its join client fails ($message)"
        $waits = @()
        foreach ($operator in @{ Process = [pscustomobject]@{ HasExited = $false } }, @{ Process = [pscustomobject]@{ HasExited = $true } }, $null) {
            $calls.Waits = 0
            Wait-OperatorAfterFailure -Operator $operator
            $waits += $calls.Waits
        }
        Assert-That (($waits -join ',') -eq '1,0,0') "a failed scenario waits for its operator only while it runs ($($waits -join ','))"
        # The scenario loop starts each scenario without an operator and waits for it when the scenario fails.
        $scenarioAst = [System.Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot 'smoke-scenarios.ps1'), [ref]$null, [ref]$null)
        $runner = $scenarioAst.Find({ param($node) ($node -is [System.Management.Automation.Language.FunctionDefinitionAst]) -and ($node.Name -eq 'Invoke-SmokeScenarios') }, $true)
        $loop = $runner.Find({ param($node) ($node -is [System.Management.Automation.Language.ForEachStatementAst]) -and ($node.Condition.Extent.Text -eq '$scenarioDefinitions') }, $true)
        $bodyText = @($loop.Body.Statements | ForEach-Object { $_.Extent.Text })
        $resetFirst = ($bodyText -contains '$operator = $null') -and ([array]::IndexOf($bodyText, '$operator = $null') -lt @(0..($bodyText.Count - 1) | Where-Object { $bodyText[$_] -like 'try*' })[0])
        $waitInCatch = @($loop.FindAll({ param($node) ($node -is [System.Management.Automation.Language.CatchClauseAst]) -and ($node.Body.Extent.Text -match 'Wait-OperatorAfterFailure -Operator \$operator') }, $true)).Count -eq 1
        Assert-That ($resetFirst -and $waitInCatch) "the scenario loop clears the operator first and waits for it on a failure (cleared first: $resetFirst, waited in catch: $waitInCatch)"
    }

    # A command that changes the game must check its answer wherever it is sent: a refused one
    # would let a scenario go on without its data.
    $gameCommand = '^["'']?(op |gamemode |save-all|item |effect )|run (tp|summon|ride) '
    $gameCalls = @()
    $unchecked = @()
    foreach ($file in 'smoke-scenarios.ps1', 'smoke-restore.ps1', 'smoke-drops.ps1', 'real-client.ps1') {
        $ast = [System.Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot $file), [ref]$null, [ref]$null)
        $calls = $ast.FindAll({ param($node) ($node -is [System.Management.Automation.Language.CommandAst]) -and ($node.GetCommandName() -eq 'Invoke-RconCommand') }, $true)
        foreach ($call in $calls) {
            $elements = @($call.CommandElements)
            $command = ''
            $hasPattern = $false
            for ($i = 1; $i -lt $elements.Count; $i++) {
                if ($elements[$i] -isnot [System.Management.Automation.Language.CommandParameterAst]) { continue }
                if ($elements[$i].ParameterName -eq 'Pattern') { $hasPattern = $true }
                if (($elements[$i].ParameterName -eq 'Command') -and ($i + 1 -lt $elements.Count)) { $command = $elements[$i + 1].Extent.Text }
            }
            if ($command -notmatch $gameCommand) { continue }
            $gameCalls += $command
            if (-not $hasPattern) { $unchecked += "${file}:$($call.Extent.StartLineNumber)" }
        }
    }
    Assert-That (($gameCalls.Count -ge 6) -and ($unchecked.Count -eq 0)) "every RCON command that changes the game checks its answer ($($gameCalls.Count) found; unchecked: $($unchecked -join ', '))"
} finally {
    Remove-Item -LiteralPath $dir -Recurse -Force
}
if ($failures -gt 0) { throw "$failures script helper test(s) failed." }
Write-Host 'Script helpers behave as expected.' -ForegroundColor Green
