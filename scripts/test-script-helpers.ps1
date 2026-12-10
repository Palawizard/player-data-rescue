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
} finally {
    Remove-Item -LiteralPath $dir -Recurse -Force
}
if ($failures -gt 0) { throw "$failures script helper test(s) failed." }
Write-Host 'Script helpers behave as expected.' -ForegroundColor Green
