[CmdletBinding()]
param(
    [string[]]$OnlyBands,
    [ValidateSet('forge', 'fabric', 'neoforge')]
    [string[]]$OnlyLoaders,
    [switch]$SkipBuild,
    [switch]$Fresh
)

# Runs the production-JAR smoke test for every band and loader in the version matrix.
# Server installs are cached under build/prod-smoke. Passing combinations are recorded
# in results.json with a key made of the hashes of the JARs the server loaded and of the
# files that decide the result (Get-SmokeInputFiles: scripts, join client, gradle.properties,
# version matrix), so an interrupted run resumes instead of restarting, and any change to
# one of them is tested again.

. (Join-Path $PSScriptRoot 'common.ps1')
Assert-BandSelection -OnlyBands $OnlyBands -OnlyLoaders $OnlyLoaders

$bandScript = Join-Path $PSScriptRoot 'prod-smoke.ps1'
$resultsPath = Join-Path $ProjectRoot 'build/prod-smoke/results.json'
$modVersion = (Get-ModProperties)['mod_version']

$prior = @{}
if ((Test-Path -LiteralPath $resultsPath) -and -not $Fresh) { $prior = Read-PassedSmokeKeys $resultsPath }

$results = New-Object System.Collections.Generic.List[object]
function Add-Result {
    param([string]$Band, [string]$Loader, [string]$Status, [string]$Detail, [string]$SmokeKey)
    $results.Add([pscustomobject]@{ Band = $Band; Loader = $Loader; Status = $Status; Detail = $Detail; SmokeKey = $SmokeKey })
    Write-ResultLine -Status $Status -Text "$Band / $Loader - $Detail"
    New-Item -ItemType Directory -Path (Split-Path -Parent $resultsPath) -Force | Out-Null
    ConvertTo-Json -InputObject $results.ToArray() | Set-Content -LiteralPath $resultsPath -Encoding utf8
}

foreach ($band in (Get-VersionMatrix).bands) {
    if ($OnlyBands -and ($band.id -notin $OnlyBands)) { continue }
    foreach ($loaderName in (Get-LoaderNames $band)) {
        if ($OnlyLoaders -and ($loaderName -notin $OnlyLoaders)) { continue }
        $loader = $band.loaders.$loaderName
        $key = "$($band.id)/$loaderName"

        # Taken before the run: a file edited while the server runs must not count as tested.
        $inputHash = Get-FilesHash (Get-SmokeInputFiles $loader)
        if ($SkipBuild -and -not $Fresh) {
            $bandDir = Get-BandDirectory $loader
            $smokeKey = Get-SmokeKey -InputHash $inputHash -JarHash (Get-FilesHash @(
                    (Join-Path $bandDir "build/libs/$($loader.artifact)-$modVersion.jar")
                    (Join-Path $bandDir "build/testmod/pdrtest-$($band.compileTarget)-$loaderName.jar")
                ))
            if ($smokeKey -and $prior[$key] -eq $smokeKey) {
                Add-Result -Band $band.id -Loader $loaderName -Status 'PASS' -Detail 'same JARs and scripts passed in a previous run' -SmokeKey $prior[$key]
                continue
            }
        }

        $smokeArgs = @{ BandId = $band.id; Loader = $loaderName }
        if ($SkipBuild) { $smokeArgs.SkipBuild = $true }
        if ($Fresh) { $smokeArgs.Fresh = $true }
        try {
            & $bandScript @smokeArgs
            # Written by prod-smoke.ps1 when it copies the JARs into the server's mods folder.
            $jarsFile = Join-Path $ProjectRoot "build/prod-smoke/$($band.id)-$loaderName/smoke-jars.txt"
            $smokeKey = Get-SmokeKey -JarHash "$(Get-Content -LiteralPath $jarsFile -Raw -ErrorAction Stop)".Trim() -InputHash $inputHash
            if (-not $smokeKey) { Write-Host "  $key passed, but its JAR hash or its input hash is empty: the next run smokes it again." -ForegroundColor Yellow }
            Add-Result -Band $band.id -Loader $loaderName -Status 'PASS' -Detail 'real dedicated server' -SmokeKey $smokeKey
        } catch {
            Add-Result -Band $band.id -Loader $loaderName -Status 'FAIL' -Detail $_.Exception.Message
        }
    }
}

Write-Host ''
$results | Select-Object Band, Loader, Status, Detail | Format-Table -AutoSize | Out-String -Width 200 | Write-Host
$failures = @($results | Where-Object Status -eq 'FAIL')
if ($failures.Count -gt 0) { throw "$($failures.Count) production smoke test(s) failed." }
Write-Host 'All production smoke tests passed.' -ForegroundColor Green
