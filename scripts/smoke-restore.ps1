# Restore checks of the production smoke test (SPEC.md scenarios S7 and S16), dot-sourced by
# prod-smoke.ps1 after smoke-scenarios.ps1 and run once its scenarios are done.
# S7 restores the item S1 set aside: first while its mod is still missing, which must set it
# aside again in a new incident, then once the item exists again (the test mod's reinstall-item
# mode, docs/TESTING.md), which must bring it back once.
# Works on Windows PowerShell 5.1 and on PowerShell 7.
# Uses from smoke-scenarios.ps1: Invoke-PrepareJoin, Invoke-RconCommand, Get-RconAnswer,
# Set-PlayerModes, Start-JoinBot, Wait-JoinBot, Wait-JoinBotAfterFailure, Wait-ForLog,
# Get-LatestLogLength, Get-LogSince, Get-PlayerIncidents.

function Get-BrickCount {
    # The bricks a player carries, counted by the game: "clear <player> <item> 0" removes nothing.
    param([string]$Player)
    $answer = (Invoke-RconCommand -Command "clear $Player minecraft:brick 0").Trim()
    if ($answer -match 'Found (\d+) matching') { return [int]$Matches[1] }
    if ($answer -match 'No items were found') { return 0 }
    throw "unexpected answer to the brick count of ${Player}: $answer"
}

function Invoke-RestoreJoin {
    # Joins, counts the bricks while the player is in, and leaves.
    param([string]$ScenarioId, [string]$Player, [string]$Modes)
    Set-PlayerModes -Player $Player -Modes $Modes
    $offset = Get-LatestLogLength
    $bot = Start-JoinBot -Player $Player -StaySeconds 8
    try {
        if (-not (Wait-ForLog -Offset $offset -Pattern "$Player\[[^\]]*\] logged in")) { throw "${ScenarioId}: $Player never logged in." }
        Start-Sleep -Seconds 2
        $bricks = Get-BrickCount -Player $Player
        $slot = (Invoke-RconCommand -Command "data get entity $Player Inventory[{Slot:17b}]").Trim()
    } catch {
        $failure = $_
        Wait-JoinBotAfterFailure -Bot $bot
        throw $failure
    }
    $output = Wait-JoinBot -Bot $bot
    if ($output -notmatch 'left after staying') { throw "${ScenarioId}: $Player could not stay: $output" }
    Wait-ForLog -Offset $offset -Pattern "$Player left the game" | Out-Null
    Start-Sleep -Seconds 2
    return @{ Bricks = $bricks; Slot = $slot; Log = (Get-LogSince -Offset $offset); Output = $output }
}

function Get-IncidentReport {
    param([System.IO.DirectoryInfo]$Incident)
    return Get-Content -LiteralPath (Join-Path $Incident.FullName 'report.json') -Raw | ConvertFrom-Json
}

function Get-EntryStatus {
    param([System.IO.DirectoryInfo]$Incident, [string]$Entry)
    return @((Get-IncidentReport -Incident $Incident).entries | Where-Object { $_.id -eq $Entry })[0].status
}

function Assert-Restored {
    # The entry came back at the join after the restore, once: 12 bricks in slot 17, still 12
    # after a second restore, which has nothing left to do.
    param([string]$ScenarioId, [string]$Player, [string]$Modes, [System.IO.DirectoryInfo]$Incident, [string]$Entry, [string]$Target)
    $restore = "pdrescue restore $Player $($Incident.Name) $Target"
    $first = Invoke-RconCommand -Command $restore
    if ($first -notmatch 'will be restored at their next join') { throw "${ScenarioId}: the restore answered: $first" }
    $afterFirst = Invoke-RestoreJoin -ScenarioId $ScenarioId -Player $Player -Modes $Modes
    if ($afterFirst.Bricks -ne 12) { throw "${ScenarioId}: $($afterFirst.Bricks) brick(s) after the restore, expected 12." }
    if ($afterFirst.Slot -notmatch 'minecraft:brick') { throw "${ScenarioId}: slot 17 does not hold the bricks after the restore: $($afterFirst.Slot)" }
    if ($afterFirst.Output -notmatch 'set-aside part of your saved data was restored') { throw "${ScenarioId}: the player was not told about the restore." }

    $second = Invoke-RconCommand -Command $restore
    if ($second -notmatch "Already restored, nothing to do: $([regex]::Escape($Entry))") { throw "${ScenarioId}: the second restore answered: $second" }
    $afterSecond = Invoke-RestoreJoin -ScenarioId $ScenarioId -Player $Player -Modes $Modes
    if ($afterSecond.Bricks -ne 12) { throw "${ScenarioId}: $($afterSecond.Bricks) brick(s) after the second restore, expected 12." }
    $status = Get-EntryStatus -Incident $Incident -Entry $Entry
    if ($status -ne 'restored') { throw "${ScenarioId}: $Entry is '$status', expected restored." }
}

function Assert-IncidentTriggers {
    # The incidents of the player by trigger, each restore backup with the files it backed up.
    param([string]$ScenarioId, [string]$Player, [string]$Expected)
    $all = @(Get-PlayerIncidents -Player $Player)
    $triggers = @($all | ForEach-Object { (Get-IncidentReport -Incident $_).trigger }) -join ', '
    if ($triggers -ne $Expected) { throw "${ScenarioId}: incidents [$triggers], expected [$Expected]." }
    foreach ($incident in $all) {
        if (-not (Test-Path -LiteralPath (Join-Path $incident.FullName 'original'))) { throw "${ScenarioId}: $($incident.Name) has no original/ folder." }
    }
}

function Invoke-ReinstallCheck {
    # SPEC.md scenario S7, on what S1 left: S1Bot without the item of slot 17, and one incident.
    $player = 'S1Bot'
    $first = @(Get-PlayerIncidents -Player $player)
    if ($first.Count -ne 1) { throw "S7: $($first.Count) incident(s) of $player before the restore, expected the one of S1." }
    $answer = Invoke-RconCommand -Command "pdrescue restore $player $($first[0].Name) all"
    if ($answer -notmatch 'will be restored at their next join') { throw "S7: the restore before the reinstall answered: $answer" }
    $early = Invoke-RestoreJoin -ScenarioId 'S7' -Player $player -Modes 'reinstall-item'
    if ($early.Bricks -ne 0) { throw "S7: $($early.Bricks) brick(s) although the item was still missing at that join." }
    if ($early.Log -notmatch 'pdrtest_removed:brass_ingot exists again') { throw 'S7: the test mod did not bring the item back.' }
    $status = Get-EntryStatus -Incident $first[0] -Entry 'inv.17'
    if ($status -ne 'set_aside_again') { throw "S7: inv.17 of the first incident is '$status', expected set_aside_again." }
    Assert-IncidentTriggers -ScenarioId 'S7' -Player $player -Expected 'T4, RESTORE, T4'

    $again = @(Get-PlayerIncidents -Player $player)[2]
    Assert-Restored -ScenarioId 'S7' -Player $player -Modes '' -Incident $again -Entry 'inv.17' -Target 'all'
    Assert-IncidentTriggers -ScenarioId 'S7' -Player $player -Expected 'T4, RESTORE, T4, RESTORE'
    return "S7 ${player}: restore all before the reinstall set the item aside again; after it, 12 bricks back in slot 17, second restore refused, still 12 bricks"
}

function Invoke-RestoreCheck {
    # SPEC.md scenario S16: S15's minimal profile set the whole inventory aside; an operator
    # restores it while the player is offline, the next join brings the 12 bricks back once, and a
    # second restore of the same entry changes nothing.
    $player = 'S16Bot'
    $scenario = @{ Id = 'S16'; Player = $player; Setup = @(@{ Command = "item replace entity $player container.17 with minecraft:brick 12"; Answer = (Get-RconAnswer Item $player) }) }
    Invoke-PrepareJoin -Scenario $scenario -Modes 'attach' -RunSetup $true | Out-Null
    Set-PlayerModes -Player $player -Modes 'attach,placement-rejects-attachment'
    $rescue = Wait-JoinBot -Bot (Start-JoinBot -Player $player -StaySeconds 4)
    if ($rescue -notmatch 'left after staying') { throw "S16: the rescue join did not end in the world: $rescue" }
    $incidents = @(Get-PlayerIncidents -Player $player)
    if ($incidents.Count -ne 1) { throw "S16: $($incidents.Count) incident(s) after the rescue, expected 1." }
    $incident = $incidents[0].Name
    $listed = Invoke-RconCommand -Command "pdrescue list $player"
    if (-not $listed.Contains($incident)) { throw "S16: /pdrescue list does not show $incident`: $listed" }
    $shown = Invoke-RconCommand -Command "pdrescue show $player $incident"
    if (-not $shown.Contains('section.Inventory')) { throw "S16: /pdrescue show does not list section.Inventory: $shown" }

    Assert-Restored -ScenarioId 'S16' -Player $player -Modes 'attach' -Incident $incidents[0] -Entry 'section.Inventory' -Target 'section.Inventory'
    Assert-IncidentTriggers -ScenarioId 'S16' -Player $player -Expected 'T3, RESTORE'
    return "S16 ${player}: restore queued offline, 12 bricks back in slot 17 after the next join, second restore refused ('Already restored'), still 12 bricks; entry restored; one backup incident"
}
