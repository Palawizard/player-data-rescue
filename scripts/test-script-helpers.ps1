# Tests the script helpers that the build and the smoke test rely on, starting with those whose
# behaviour differs between Windows PowerShell 5.1 and PowerShell 7. CI runs it with both.

. (Join-Path $PSScriptRoot 'common.ps1')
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
} finally {
    Remove-Item -LiteralPath $dir -Recurse -Force
}
if ($failures -gt 0) { throw "$failures script helper test(s) failed." }
Write-Host 'Script helpers behave as expected.' -ForegroundColor Green
