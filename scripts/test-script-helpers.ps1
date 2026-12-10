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
    if ($OnWindows) { $capture = Invoke-NativeCapture -FilePath 'cmd.exe' -Arguments @('/c', 'echo out& echo err 1>&2& exit /b 3') }
    else { $capture = Invoke-NativeCapture -FilePath 'sh' -Arguments @('-c', 'echo out; echo err >&2; exit 3') }
    Assert-That ($capture.Code -eq 3) 'Invoke-NativeCapture returns the exit code of a command that writes to stderr'
    Assert-That (($capture.Output -match 'out') -and ($capture.Output -match 'err')) 'Invoke-NativeCapture keeps stdout and stderr'
    # CI shells end with 'exit $LASTEXITCODE': the 3 above must not become the script's result.
    $global:LASTEXITCODE = 0

    # Run the way a user runs it, in a new process of the same PowerShell with -File and no -Path.
    $shellExe = (Get-Process -Id $PID).Path
    $compat = Invoke-NativeCapture -FilePath $shellExe -Arguments @('-NoProfile', '-File', (Join-Path $PSScriptRoot 'check-powershell-compat.ps1'))
    $global:LASTEXITCODE = 0
    Assert-That (($compat.Code -eq 0) -and ($compat.Output -match 'Checked [1-9][0-9]* script')) "check-powershell-compat.ps1 finds the scripts folder by itself ($($compat.Output.Trim()))"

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
                Started = $true; StopSent = $true; ScenarioError = ''; OutputTail = '' }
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
        # Seen on the Forge bands before pack.mcmeta was added (2026-11-24 smoke logs).
        $packLine = '[24nov.2026 15:32:16.277] [main/WARN] [net.minecraft.server.packs.repository.Pack/]: Missing metadata in pack mod:playerdatarescue'
        $withPack = ($bootLines[0..($doneAt - 1)] + $packLine + $bootLines[$doneAt..($bootLines.Count - 1)]) -join $nl
        Test-OneProblem @{ Log = $withPack } '*about the mod: *Missing metadata in pack mod:playerdatarescue' 'a loader warning about the mod resources fails'
        $warnAtBoot = ($bootLines[0..($doneAt - 1)] + $modWarning + $bootLines[$doneAt..($bootLines.Count - 1)]) -join $nl
        Test-OneProblem @{ Log = $warnAtBoot } '*about the mod: *' "a warning of the mod while the server boots fails"
        Test-OneProblem @{ Log = "$bootLog$modWarning" } '*about the mod: *' "a warning of the mod while the server stops fails"
        Test-OneProblem @{ Log = $bootLog.Replace($boot.Loaded, '[playerdatarescue] starting') } "*has no*line." 'a boot without the loaded line fails'
        Test-OneProblem @{ WithoutMod = $true } '*still loaded the mod*' 'the run without the release JAR fails when the mod loaded'
        Test-OneProblem @{ StopSent = $false } '*could not be stopped over RCON*' 'a server RCON could not stop fails'
        Test-OneProblem @{ ScenarioError = 'S1 failed' } 'S1 failed' 'a failed scenario is reported'
    }
    $problems = @((Get-SmokeVerdict -Log '' -ModId 'playerdatarescue' -ExpectedLine 'x' -WithoutMod $false -Started $false -StopSent $false -ScenarioError '' -OutputTail 'Caused by: java.lang.NullPointerException').Problems)
    Assert-That (($problems.Count -eq 1) -and ($problems[0] -like '*never reached*NullPointerException')) 'a server that never started fails and shows its output'

    # A fake server answers the join client's login with a disconnect packet whose reason says 5
    # bytes and holds none: the client must report a truncated packet, not the server closing.
    $listener = New-Object System.Net.Sockets.TcpListener -ArgumentList ([System.Net.IPAddress]::Loopback), 0
    $listener.Start()
    $fakeServer = [powershell]::Create()
    [void]$fakeServer.AddScript({
            param($Listener)
            $client = $Listener.AcceptTcpClient()
            try {
                $stream = $client.GetStream()
                $buffer = New-Object byte[] 1024
                [void]$stream.Read($buffer, 0, $buffer.Length)
                $stream.Write([byte[]](2, 0, 5), 0, 3)
                Start-Sleep -Seconds 2
            } finally { $client.Close() }
        }).AddArgument($listener)
    $fakeHandle = $fakeServer.BeginInvoke()
    try {
        $botRun = Invoke-NativeCapture -FilePath (Get-JavaExe -Version 21) -Arguments @((Join-Path $ProjectRoot 'testmod/join-bot/JoinBot.java'),
            '--port', "$($listener.LocalEndpoint.Port)", '--protocol', '767', '--name', 'TruncBot', '--timeout-seconds', '20')
        $global:LASTEXITCODE = 0
    } finally {
        $listener.Stop()
        [void]$fakeServer.EndInvoke($fakeHandle)
        $fakeServer.Dispose()
    }
    Assert-That (($botRun.Output -match 'truncated 2-byte packet in phase LOGIN') -and ($botRun.Code -eq 4)) "the join client reports a truncated packet ($($botRun.Output.Trim()))"
} finally {
    Remove-Item -LiteralPath $dir -Recurse -Force
}
if ($failures -gt 0) { throw "$failures script helper test(s) failed." }
Write-Host 'Script helpers behave as expected.' -ForegroundColor Green
