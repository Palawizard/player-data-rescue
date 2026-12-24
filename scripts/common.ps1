# Helpers dot-sourced by the build, smoke and artifact scripts. Works on Windows
# PowerShell 5.1 and on PowerShell 7 (Windows, Linux, macOS).

$ErrorActionPreference = 'Stop'
$ProjectRoot = Split-Path -Parent $PSScriptRoot
$OnWindows = ($PSVersionTable.PSEdition -eq 'Desktop') -or $IsWindows

function Get-VersionMatrix {
    Get-Content -LiteralPath (Join-Path $ProjectRoot 'versions/version-matrix.json') -Raw | ConvertFrom-Json
}

function Get-LoaderNames {
    param([object]$Band)
    @('forge', 'fabric', 'neoforge') | Where-Object { $Band.loaders.$_ }
}

function Assert-BandSelection {
    # A filter that matches nothing would check nothing and still report success, and an empty
    # name (-OnlyBands '') is falsy, so it would silently select every band.
    param([string[]]$OnlyBands, [string[]]$OnlyLoaders)
    $bands = @((Get-VersionMatrix).bands)
    foreach ($id in $OnlyBands) {
        if (-not ($bands | Where-Object { $_.id -eq $id })) {
            throw "Unknown band '$id'. Bands: $(@($bands | ForEach-Object { $_.id }) -join ', ')."
        }
    }
    $selected = @($bands | Where-Object { -not $OnlyBands -or $_.id -in $OnlyBands } | ForEach-Object {
            Get-LoaderNames $_ | Where-Object { -not $OnlyLoaders -or $_ -in $OnlyLoaders }
        })
    if ($selected.Count -eq 0) {
        throw "No band and loader match -OnlyBands '$($OnlyBands -join ',')' and -OnlyLoaders '$($OnlyLoaders -join ',')'."
    }
}

function Read-PassedSmokeKeys {
    # Returns band/loader -> smoke key for the PASS entries of results.json. Windows PowerShell 5.1
    # passes a parsed JSON array down the pipeline as one object, so it is stored, then enumerated.
    param([string]$Path)
    $passed = @{}
    $entries = Get-Content -LiteralPath $Path -Raw | ConvertFrom-Json
    foreach ($r in $entries) {
        if ($r.Status -eq 'PASS' -and $r.SmokeKey) { $passed["$($r.Band)/$($r.Loader)"] = $r.SmokeKey }
    }
    return $passed
}

function Read-Properties {
    param([string]$Path)
    $result = @{}
    foreach ($line in Get-Content -LiteralPath $Path) {
        if ($line -match '^\s*([^#!=\s][^=]*?)\s*=(.*)$') { $result[$Matches[1]] = $Matches[2].Trim() }
    }
    return $result
}

function Get-ModProperties {
    Read-Properties (Join-Path $ProjectRoot 'gradle.properties')
}

function Get-BandDirectory {
    param([object]$LoaderConfig)
    Join-Path $ProjectRoot $LoaderConfig.path
}

function Get-BandProperties {
    param([object]$LoaderConfig)
    Read-Properties (Join-Path (Get-BandDirectory $LoaderConfig) 'gradle.properties')
}

function Get-JdkHome {
    # CI first (actions/setup-java exports JAVA_HOME_<v>_X64), then usual install folders.
    param([int]$Version, [switch]$Optional)
    foreach ($arch in 'X64', 'ARM64') {
        $ciHome = [Environment]::GetEnvironmentVariable("JAVA_HOME_${Version}_${arch}")
        if ($ciHome -and (Test-Path -LiteralPath $ciHome)) { return $ciHome }
    }
    $patterns = if ($OnWindows) {
        @("C:\Program Files\Eclipse Adoptium\jdk-$Version*", "C:\Program Files\Microsoft\jdk-$Version*", "C:\Program Files\Java\jdk-$Version*")
    } else {
        @("/usr/lib/jvm/java-$Version-openjdk*", "/usr/lib/jvm/temurin-$Version*", "/usr/lib/jvm/jdk-$Version*", "/Library/Java/JavaVirtualMachines/*-$Version*/Contents/Home")
    }
    foreach ($pattern in $patterns) {
        $found = Get-Item -Path $pattern -ErrorAction SilentlyContinue |
            Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'bin') } |
            Sort-Object FullName -Descending | Select-Object -First 1
        if ($found) { return $found.FullName }
    }
    if ($Optional) { return $null }
    throw "No JDK $Version found. Install it or set JAVA_HOME_${Version}_X64."
}

function Get-JavaExe {
    param([int]$Version)
    $name = if ($OnWindows) { 'java.exe' } else { 'java' }
    Join-Path (Join-Path (Get-JdkHome -Version $Version) 'bin') $name
}

function Get-WrapperGradleVersion {
    param([string]$ProjectDirectory)
    $props = Read-Properties (Join-Path $ProjectDirectory 'gradle/wrapper/gradle-wrapper.properties')
    if ($props['distributionUrl'] -match 'gradle-([0-9.]+)-(bin|all)\.zip') { return [version]$Matches[1] }
    throw "Cannot read the Gradle version of the wrapper in $ProjectDirectory."
}

function Invoke-Gradle {
    # Gradle itself runs on the project's gradleJava from versions/version-matrix.json
    # (21 for the Gradle 8.14 bands, 25 for the Gradle 9.x ones); each band compiles
    # through its own toolchain, found through the installation paths.
    param([string]$ProjectDirectory, [int]$GradleJava, [string[]]$Arguments)
    $wrapper = if ($OnWindows) { Join-Path $ProjectDirectory 'gradlew.bat' } else { Join-Path $ProjectDirectory 'gradlew' }
    if (-not (Test-Path -LiteralPath $wrapper)) { throw "No Gradle wrapper in $ProjectDirectory." }
    if (-not $GradleJava) { throw "No gradleJava given for $ProjectDirectory." }
    $gradleVersion = Get-WrapperGradleVersion $ProjectDirectory
    if ($gradleVersion.Major -lt 9 -and $GradleJava -gt 24) {
        throw "Gradle $gradleVersion cannot run on Java $GradleJava ($ProjectDirectory). Set gradleJava to 24 or lower."
    }
    $paths = @(17, 21, 25 | ForEach-Object { Get-JdkHome -Version $_ -Optional } | Where-Object { $_ })
    $previousJavaHome = $env:JAVA_HOME
    $env:JAVA_HOME = Get-JdkHome -Version $GradleJava
    Push-Location -LiteralPath $ProjectDirectory
    try {
        & $wrapper @Arguments '--no-daemon' "-Dorg.gradle.java.installations.paths=$($paths -join ',')"
        if ($LASTEXITCODE -ne 0) { throw "Gradle failed in $ProjectDirectory (exit code $LASTEXITCODE)." }
    } finally {
        Pop-Location
        $env:JAVA_HOME = $previousJavaHome
    }
}

function Invoke-NativeCapture {
    # Runs a native command and returns its exit code and output (stdout and stderr). Windows
    # PowerShell 5.1 turns each stderr line of a redirected native command into an error record,
    # which stops a script running with $ErrorActionPreference = 'Stop', so it is relaxed here.
    # -LogPath gets each line as it comes, so a command that hangs or is cancelled leaves its log.
    param([string]$FilePath, [string[]]$Arguments, [string]$LogPath)
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $writer = $null
    if ($LogPath) {
        $writer = New-Object System.IO.StreamWriter -ArgumentList $LogPath, $false, (New-Object System.Text.UTF8Encoding -ArgumentList $false)
        $writer.AutoFlush = $true
    }
    try {
        $output = @(& $FilePath @Arguments 2>&1 | ForEach-Object {
                $line = "$_"
                if ($writer) { $writer.WriteLine($line) }
                $line
            })
        return @{ Code = $LASTEXITCODE; Output = ($output -join [Environment]::NewLine) }
    } finally {
        if ($writer) { $writer.Dispose() }
        $ErrorActionPreference = $previous
    }
}

function Get-SmokeInputFiles {
    # Every file besides the JARs that decides a smoke result: all the scripts (the smoke test
    # dot-sources several of them), the join client, the band's gradle.properties (loader
    # version), the root gradle.properties and the version matrix.
    param([object]$LoaderConfig)
    $scripts = @(Get-ChildItem -LiteralPath (Join-Path $ProjectRoot 'scripts') -Filter '*.ps1' -File | Sort-Object Name | ForEach-Object { $_.FullName })
    return $scripts + @(
        (Join-Path $ProjectRoot 'testmod/join-bot/JoinBot.java')
        (Join-Path (Get-BandDirectory $LoaderConfig) 'gradle.properties')
        (Join-Path $ProjectRoot 'gradle.properties')
        (Join-Path $ProjectRoot 'versions/version-matrix.json')
    )
}

function Get-SmokeKey {
    # Key of a passed smoke run: the hash of the JARs the server loaded (Get-FilesHash) and the
    # hash of the files that drive the run (Get-SmokeInputFiles), or $null when one is missing.
    param([string]$JarHash, [string]$InputHash)
    if (-not $JarHash -or -not $InputHash) { return $null }
    return "$JarHash-$InputHash"
}

function Get-BuiltSmokeJars {
    # The release JAR and the test mod JAR of a band, in the order a smoke run copies and hashes
    # them (Copy-SmokeJars), so that prod-smoke-all.ps1 finds the key of a passed run.
    param([object]$Band, [string]$LoaderName, [string]$ModVersion)
    $loaderConfig = $Band.loaders.$LoaderName
    $bandDir = Get-BandDirectory $loaderConfig
    return @(
        (Join-Path $bandDir "build/libs/$($loaderConfig.artifact)-$ModVersion.jar")
        (Join-Path $bandDir "build/testmod/pdrtest-$($Band.compileTarget)-$LoaderName.jar")
    )
}

function Read-LogText {
    # The text of a file that another process may be writing. When the file grows during the read,
    # Get-Content -Raw returns several strings, and their Length is then how many there are.
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path)) { return '' }
    return (@(Get-Content -LiteralPath $Path -Raw) -join '')
}

function Read-SmokeJarHash {
    # Reads the hash that prod-smoke.ps1 wrote for the JARs it copied into the server: empty when
    # one of them was missing. Get-Content -Raw gives $null for an empty file.
    param([string]$Path)
    return "$(Get-Content -LiteralPath $Path -Raw -ErrorAction Stop)".Trim()
}

function Get-FilesHash {
    # One key for a list of files, or $null when one of them is missing.
    param([string[]]$Paths)
    $hashes = @()
    foreach ($path in $Paths) {
        if (-not (Test-Path -LiteralPath $path)) { return $null }
        $hashes += (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash
    }
    return ($hashes -join '-')
}

function Write-ResultLine {
    param([string]$Status, [string]$Text)
    $color = switch ($Status) { 'PASS' { 'Green' } 'FAIL' { 'Red' } default { 'Yellow' } }
    Write-Host "[$Status] $Text" -ForegroundColor $color
}
