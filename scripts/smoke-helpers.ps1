# Helpers of the production smoke test that take everything they need as parameters, so that
# scripts/test-script-helpers.ps1 can test them without a server. Dot-sourced by prod-smoke.ps1.
# Works on Windows PowerShell 5.1 and on PowerShell 7.

function Get-SmokeServerProperties {
    param([int]$ServerPort, [int]$RconPort, [string]$RconPassword)
    return @(
        'online-mode=false'
        'white-list=false'
        # Only this machine can join the offline-mode server or reach RCON, whose password is public.
        'server-ip=127.0.0.1'
        "server-port=$ServerPort"
        'enable-rcon=true'
        "rcon.port=$RconPort"
        "rcon.password=$RconPassword"
        'view-distance=4'
        'simulation-distance=4'
        'spawn-protection=0'
        # The join client never falls: on a world whose spawn is above the ground, the server
        # would kick it for flying before a scenario ends.
        'allow-flight=true'
        'level-name=smokeworld'
    )
}

function Start-WatchedProcess {
    # Start-Process -PassThru with the process handle opened right away: Windows PowerShell 5.1
    # only reads ExitCode for a process whose handle was opened while it ran.
    param([hashtable]$StartArgs)
    $process = Start-Process @StartArgs -PassThru
    $null = $process.Handle
    return $process
}

function Stop-SmokeServer {
    # Asks a started server to stop over RCON and waits for it. A stop whose answer was lost still
    # left (the server can close RCON while it shuts down), so the server is waited for, not killed.
    param([System.Diagnostics.Process]$Process, [int]$Port, [string]$Password, [int]$Retries = 30, [int]$WaitSeconds = 60)
    $result = @{ ExitedBeforeStop = $false; StopSent = $false; StopError = $null }
    if ($Process.HasExited) {
        $result.ExitedBeforeStop = $true
        return $result
    }
    try {
        Invoke-Rcon -Port $Port -Password $Password -Command 'stop' -Retries $Retries | Out-Null
        $result.StopSent = $true
    } catch {
        $result.StopError = $_.Exception.Message
        $result.StopSent = [bool]$_.Exception.Data['CommandSent']
    }
    if ($result.StopSent -and -not $Process.HasExited) { $Process.WaitForExit($WaitSeconds * 1000) | Out-Null }
    return $result
}

function Copy-SmokeJars {
    # Copies the JARs into the server's mods folder and writes the hash of the copies, which
    # prod-smoke-all.ps1 records a pass for: build/libs can be replaced while the server runs.
    # Hashed now: the S10 run removes the release JAR afterwards.
    param([string[]]$Jars, [string]$ModsDir, [string]$HashFile)
    $loaded = @()
    foreach ($jar in $Jars) {
        Copy-Item -LiteralPath $jar -Destination $ModsDir
        $loaded += Join-Path $ModsDir (Split-Path -Leaf $jar)
    }
    Set-Content -LiteralPath $HashFile -Value (Get-FilesHash $loaded) -Encoding ascii
}

function Get-ModWarnings {
    # Loader and Mixin warnings about the mod's resources anywhere in the log, and the mod's own
    # warnings and errors while the server boots (up to the "Done" line) or stops. In between,
    # the scenarios make the mod warn on purpose and check those lines themselves.
    param([string[]]$Lines, [string]$ModId)
    $id = [regex]::Escape($ModId)
    $done = -1
    $stop = -1
    for ($i = 0; $i -lt $Lines.Count; $i++) {
        if ($done -lt 0 -and $Lines[$i] -match 'Done \([^)]+\)! For help') { $done = $i }
        elseif ($done -ge 0 -and $stop -lt 0 -and $Lines[$i] -match 'Stopping (the )?server') { $stop = $i }
    }
    for ($i = 0; $i -lt $Lines.Count; $i++) {
        $line = $Lines[$i]
        if ($line -notmatch '/(WARN|ERROR)\]') { continue }
        $aboutResources = $line -match "(mod:$id\b|$id\.mixins\.json|$id\.refmap\.json)"
        $outsideScenarios = ($done -lt 0) -or ($i -le $done) -or ($stop -ge 0 -and $i -ge $stop)
        $fromMod = $line -match "(\[$id/|\[$id\])"
        if ($aboutResources -or ($outsideScenarios -and $fromMod)) { $line.Trim() }
    }
}

function Get-SmokeVerdict {
    # Decides one boot of the smoke server from its log and from what the run saw. Returns the
    # problems found (none for a pass) and the mod's loaded line.
    param(
        [string]$Log,
        [string]$ModId,
        [string]$ExpectedLine,
        [bool]$WithoutMod,
        [bool]$Started,
        [bool]$StopSent,
        [bool]$ExitedBeforeStop,
        [string]$StopError,
        [bool]$Killed,
        [string]$KillError,
        $ExitCode,
        [string]$ScenarioError,
        [string]$OutputTail
    )
    $problems = New-Object System.Collections.Generic.List[string]
    $lines = @($Log -split "`r?`n")
    $loadedLine = $lines | Where-Object { $_.Contains($ExpectedLine) } | Select-Object -First 1
    if (-not $Started) {
        $problems.Add("never reached 'Done! For help'.$([Environment]::NewLine)$OutputTail")
        return @{ Problems = $problems.ToArray(); LoadedLine = $loadedLine }
    }
    if ($ScenarioError) { $problems.Add($ScenarioError) }
    if ($WithoutMod) {
        if ($loadedLine) { $problems.Add('still loaded the mod after its JAR was removed.') }
    } elseif (-not $loadedLine) {
        $problems.Add("started, but the log has no '$ExpectedLine' line.")
    }
    if ($ExitedBeforeStop) { $problems.Add('exited before the stop command.') }
    elseif (-not $StopSent) { $problems.Add("could not be stopped over RCON: $StopError") }
    elseif ($Log -notmatch 'Stopping (the )?server') { $problems.Add('did not log a clean shutdown.') }
    if ($Killed -and $null -eq $ExitCode) {
        $cause = if ($KillError) { " ($KillError)" } else { '' }
        $problems.Add("did not exit on its own, and is still running after the kill$cause.")
    }
    elseif ($Killed) {
        $lost = if ($StopSent -and $StopError) { " The answer to the stop command was lost: $StopError" } else { '' }
        $problems.Add("did not exit on its own and was killed.$lost")
    }
    elseif ($null -eq $ExitCode) { $problems.Add('left no exit code.') }
    elseif ($ExitCode -ne 0) { $problems.Add("exited with code $ExitCode.") }
    # Without the JAR, Forge warns that the world's data pack of the removed mod is missing: the
    # warnings only matter when the mod is loaded.
    if (-not $WithoutMod) {
        foreach ($warning in @(Get-ModWarnings -Lines $lines -ModId $ModId)) {
            $problems.Add("logged a warning or an error about the mod: $warning")
        }
    }
    return @{ Problems = $problems.ToArray(); LoadedLine = $loadedLine }
}

function Read-ExactBytes {
    param([System.IO.Stream]$Stream, [int]$Count)
    $buffer = New-Object byte[] $Count
    $offset = 0
    while ($offset -lt $Count) {
        $read = $Stream.Read($buffer, $offset, $Count - $offset)
        if ($read -le 0) { throw 'RCON connection closed.' }
        $offset += $read
    }
    return , $buffer
}

function Send-RconPacket {
    param([System.IO.Stream]$Stream, [int]$RequestId, [int]$Type, [string]$Body)
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($Body)
    $length = 4 + 4 + $bytes.Length + 2
    $packet = New-Object byte[] (4 + $length)
    [Array]::Copy([BitConverter]::GetBytes([int]$length), 0, $packet, 0, 4)
    [Array]::Copy([BitConverter]::GetBytes($RequestId), 0, $packet, 4, 4)
    [Array]::Copy([BitConverter]::GetBytes($Type), 0, $packet, 8, 4)
    [Array]::Copy($bytes, 0, $packet, 12, $bytes.Length)
    $Stream.Write($packet, 0, $packet.Length)
    $Stream.Flush()
}

function Read-RconPacket {
    param([System.IO.Stream]$Stream)
    $lengthBytes = Read-ExactBytes -Stream $Stream -Count 4
    $payload = Read-ExactBytes -Stream $Stream -Count ([BitConverter]::ToInt32($lengthBytes, 0))
    return @{
        Id   = [BitConverter]::ToInt32($payload, 0)
        Body = [System.Text.Encoding]::UTF8.GetString($payload, 8, $payload.Length - 10)
    }
}

function Invoke-Rcon {
    # Sends one command and returns the server's answer. The listener opens a little after the
    # "Done" line, so the connection and the login can be retried; the command is sent once
    # only, since sending it again could run it twice.
    # -Pattern is a regex the answer must match: the server answers a command it could not run
    # with an error message, not with an RCON error.
    # A failure after the command left sets Data['CommandSent'] on the exception: a server can
    # close the connection while it runs 'stop', before it answers.
    param([int]$Port, [string]$Password, [string]$Command, [int]$Retries = 0, [string]$Pattern)
    $attempt = 0
    while ($true) {
        $client = New-Object System.Net.Sockets.TcpClient
        try {
            $client.Connect('127.0.0.1', $Port)
            $stream = $client.GetStream()
            $stream.ReadTimeout = 10000
            Send-RconPacket -Stream $stream -RequestId 1 -Type 3 -Body $Password
            $loginId = (Read-RconPacket -Stream $stream).Id
            break
        } catch {
            $client.Dispose()
            $attempt++
            if ($attempt -gt $Retries) {
                throw "RCON on port ${Port}: no login after $attempt attempt(s): $($_.Exception.Message)"
            }
            Start-Sleep -Seconds 1
        }
    }
    $sent = $false
    try {
        if ($loginId -ne 1) { throw 'wrong password.' }
        Send-RconPacket -Stream $stream -RequestId 2 -Type 2 -Body $Command
        $sent = $true
        $answer = (Read-RconPacket -Stream $stream).Body
    } catch {
        $failure = New-Object System.Exception -ArgumentList "RCON '$Command' on port ${Port} failed: $($_.Exception.Message)"
        $failure.Data['CommandSent'] = $sent
        throw $failure
    } finally {
        $client.Dispose()
    }
    if ($Pattern -and $answer -notmatch $Pattern) {
        throw "RCON '$Command' answered '$($answer.Trim())', expected a match for '$Pattern'."
    }
    return $answer
}
