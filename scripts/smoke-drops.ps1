# More checks of what the game drops while it loads a player (SPEC.md section 2, Silent drops),
# dot-sourced by prod-smoke.ps1 after smoke-scenarios.ps1 and smoke-restore.ps1.
# Works on Windows PowerShell 5.1 and on PowerShell 7.
# Uses from smoke-scenarios.ps1: Invoke-PrepareJoin, Invoke-RconCommand, Get-RconAnswer,
# Set-PlayerModes, Start-JoinBot, Wait-JoinBot, Wait-JoinBotAfterFailure, Wait-ForLog,
# Get-LatestLogLength, Get-LogSince, Get-PlayerIncidents, Get-PlayerDataFolder, Get-OfflineUuid,
# Get-PlayerPosition, $shulkerBox, $shulkerBox1201; from smoke-restore.ps1: Invoke-RestoreJoin,
# Get-IncidentReport, Get-EntryStatus; from smoke-recurring.ps1: Get-RecurringKey.

function Invoke-OlderDataCheck {
    # The player file of a 1.20.1 server, with an item of a removed mod in slot 17: the game
    # updates it to the version of the band first, and the item must still be found.
    if ($band.compileTarget -eq '1.20.1') { return 'data of an older version: not on this band' }
    $player = 'OldBot'
    $fixture = Join-Path $ProjectRoot 'core/src/test/resources/fixtures/1.20.1-fabric/S1Bot.dat'
    Copy-Item -LiteralPath $fixture -Destination (Join-Path (Get-PlayerDataFolder) "$(Get-OfflineUuid -Name $player).dat")
    Set-PlayerModes -Player $player -Modes ''
    $output = Wait-JoinBot -Bot (Start-JoinBot -Player $player -StaySeconds 4)
    if ($output -notmatch 'left after staying') { throw "data of an older version: $player could not stay: $output" }
    $incidents = @(Get-PlayerIncidents -Player $player)
    if ($incidents.Count -ne 1) { throw "data of an older version: $($incidents.Count) incident(s), expected 1." }
    $report = Get-IncidentReport -Incident $incidents[0]
    $ids = @($report.entries | ForEach-Object { $_.id }) -join ', '
    if ($report.trigger -ne 'T4' -or $ids -ne 'inv.17') { throw "data of an older version: $($report.trigger) with [$ids], expected T4 with [inv.17]." }
    return "data of 1.20.1 loaded by $($band.compileTarget): ${player} joined, inv.17 set aside (T4)"
}

function Invoke-UnwritableIncidentCheck {
    # The incident folder of the player cannot be made, because a file has its name. The player
    # must join as without the mod, with what the game kept of the shulker box, and the log must
    # hold the data of each lost item.
    $player = 'BlockedBot'
    $scenario = @{ Id = 'unwritable incident'; Player = $player; Setup = @(
            @{ Command = "item replace entity $player container.16 with minecraft:brick 12"; Answer = (Get-RconAnswer Item $player) },
            @{ Command = "item replace entity $player container.17 with $shulkerBox"; Command1201 = "item replace entity $player container.17 with $shulkerBox1201"; Answer = (Get-RconAnswer Box $player) }) }
    Invoke-PrepareJoin -Scenario $scenario -Modes 'rename-item,rename-nested-item' -RunSetup $true | Out-Null
    $blocker = Join-Path $serverDir "smokeworld/playerdatarescue/$(Get-OfflineUuid -Name $player)"
    [System.IO.File]::WriteAllText($blocker, 'not a folder')
    try {
        $join = Invoke-RestoreJoin -ScenarioId 'unwritable incident' -Player $player -Modes ''
    } finally {
        [System.IO.File]::Delete($blocker)
    }
    if ($join.Output.Contains('playerdatarescue.player')) { throw "unwritable incident: $player was told about a rescue that was not recorded." }
    if ($join.Log -notmatch "could not set aside the data the game dropped while loading $player") { throw 'unwritable incident: the log does not say that nothing was set aside.' }
    $slots = @('inv.16')
    if ($band.compileTarget -ne '1.20.1') { $slots += 'inv.17' }
    foreach ($slot in $slots) {
        if ($join.Log -notmatch "lost $([regex]::Escape($slot)) of ${player}: .*pdrtest_removed:brass_ingot") { throw "unwritable incident: the log does not hold the data lost from $slot." }
    }
    if ($join.Slot -notmatch 'minecraft:shulker_box' -or $join.Slot -notmatch 'minecraft:diamond') { throw "unwritable incident: slot 17 does not hold the shulker box with its diamonds: $($join.Slot)" }
    return "unwritable incident: $player joined with the shulker box and its diamonds, the data of $($slots -join ' and ') is in the log"
}

function Invoke-AttachmentRestoreCheck {
    # The player's attachment has a value that nothing else writes. While its reader throws, the mod
    # sets it aside and the player is saved without that value. A first restore with the reader still
    # throwing must set it aside again; the second one, with the reader fixed, must bring the value back.
    $player = 'MarkBot'
    $entry = Get-RecurringKey
    $marked = "saved attachment pdrtest:broken of $player as int 77"
    $offset = Invoke-PrepareJoin -Scenario @{ Id = "restore of $entry"; Player = $player; Setup = @() } -Modes 'attach-marked' -RunSetup $false
    if ((Get-LogSince -Offset $offset) -notmatch $marked) { throw "restore of ${entry}: the marked attachment of $player was never saved." }
    $join = Invoke-RestoreJoin -ScenarioId "restore of $entry" -Player $player -Modes 'attachment-throws'
    if ($join.Log -match $marked) { throw "restore of ${entry}: $player still has the attachment before the restore." }
    foreach ($step in @{ Modes = 'attachment-throws'; Status = 'set_aside_again' }, @{ Modes = ''; Status = 'restored' }) {
        $incident = @(Get-PlayerIncidents -Player $player | Where-Object { @((Get-IncidentReport -Incident $_).entries | Where-Object { $_.id -eq $entry -and $_.status -eq 'quarantined' }).Count -gt 0 -and (Get-IncidentReport -Incident $_).trigger -ne 'RESTORE' }) | Select-Object -Last 1
        if (-not $incident) { throw "restore of ${entry}: no incident of $player holds it." }
        $answer = Invoke-RconCommand -Command "pdrescue restore $player $($incident.Name) $entry"
        if ($answer -notmatch 'will be restored at their next join') { throw "restore of ${entry}: answered $answer" }
        $join = Invoke-RestoreJoin -ScenarioId "restore of $entry" -Player $player -Modes $step.Modes
        $status = Get-EntryStatus -Incident $incident -Entry $entry
        if ($status -ne $step.Status) { throw "restore of ${entry}: '$status' with the modes '$($step.Modes)', expected $($step.Status)." }
        if ($join.Log -match "Couldn't place player in world") { throw "restore of ${entry}: the join failed." }
        if (($join.Log -match $marked) -ne ($step.Status -eq 'restored')) { throw "restore of ${entry}: '$status', but the log says otherwise about the value of $player." }
    }
    return "restore of $entry of ${player}: set aside again while its reader throws, its value back once it does not"
}

function Invoke-FullInventoryJoin {
    # S17Bot joins and gets a full inventory. Returns slot 17 as it was before, and the items on the ground.
    param([bool]$Fill)
    $player = 'S17Bot'
    Set-PlayerModes -Player $player -Modes ''
    $offset = Get-LatestLogLength
    $bot = Start-JoinBot -Player $player -StaySeconds 8
    try {
        if (-not (Wait-ForLog -Offset $offset -Pattern "$player\[[^\]]*\] logged in")) { throw "S17: $player never logged in." }
        Start-Sleep -Seconds 1
        $slot = (Invoke-RconCommand -Command "data get entity $player Inventory[{Slot:17b}]").Trim()
        # Selectors want a point in every locale.
        $at = Get-PlayerPosition -Player $player
        $x, $y, $z = $at.X, $at.Y, $at.Z | ForEach-Object { $_.ToString([Globalization.CultureInfo]::InvariantCulture) }
        $dropped = @{}
        $content = @{ 'minecraft:brick' = ''; 'minecraft:shulker_box' = '' }
        if ($band.compileTarget -ne '1.20.1') {
            $content['minecraft:shulker_box'] = ',components:{"minecraft:container":[{slot:0,item:{id:"minecraft:brick",count:12}},{slot:1,item:{id:"minecraft:diamond",count:3}}]}'
        }
        foreach ($item in 'minecraft:brick', 'minecraft:shulker_box') {
            $answer = (Invoke-RconCommand -Command "execute if entity @e[type=minecraft:item,x=$x,y=$y,z=$z,distance=..6,nbt={Item:{id:`"$item`"$($content[$item])}}]" -Pattern 'count: \d+|Test failed').Trim()
            $dropped[$item] = $(if ($answer -match 'count: (\d+)') { [int]$Matches[1] } else { 0 })
        }
        if ($Fill) {
            # A closed room around the player: on a slope, a dropped stack slides out of the reach of
            # the count above (seen on 26.3 next to a cliff over water).
            $bx, $by, $bz = $at.X, $at.Y, $at.Z | ForEach-Object { [int][Math]::Floor($_) }
            Invoke-RconCommand -Command "fill $($bx - 2) $($by - 1) $($bz - 2) $($bx + 2) $($by + 3) $($bz + 2) minecraft:glass hollow" -Pattern 'Successfully filled' | Out-Null
            Invoke-RconCommand -Command "item replace entity $player weapon.offhand with minecraft:dirt 64" -Pattern (Get-RconAnswer AnyItem $player) | Out-Null
            # 36 stacks fill what is left of the main inventory; the rest lands on the ground.
            Invoke-RconCommand -Command "give $player minecraft:dirt 2304" -Pattern "^Gave 2304 \[Dirt\] to $player" | Out-Null
        }
    } catch {
        $failure = $_
        Wait-JoinBotAfterFailure -Bot $bot
        throw $failure
    }
    $output = Wait-JoinBot -Bot $bot
    if ($output -notmatch 'left after staying') { throw "S17: $player could not stay: $output" }
    Wait-ForLog -Offset $offset -Pattern "$player left the game" | Out-Null
    Start-Sleep -Seconds 2
    return @{ Slot = $slot; Dropped = $dropped; Log = (Get-LogSince -Offset $offset) }
}

function Invoke-DropAtFeetCheck {
    # What S17 set aside, once the item exists again. The slot of the shulker box must be empty on
    # 1.21.1 and 26.3, or the restore would make a second one; 1.20.1 lost nothing of it. Its
    # content must come back whole.
    $player = 'S17Bot'
    $incident = @(Get-PlayerIncidents -Player $player)[0]
    $boxAside = $band.compileTarget -ne '1.20.1'
    $entries = @($(if ($band.compileTarget -eq '26.3') { 'equip.offhand' } else { 'inv.150' }))
    if ($boxAside) { $entries += 'inv.17' }
    $before = Invoke-FullInventoryJoin -Fill $true
    if (($before.Slot -match 'shulker_box') -eq $boxAside) { throw "S17: slot 17 holds the wrong thing after the join: $($before.Slot)" }
    foreach ($entry in $entries) {
        $answer = Invoke-RconCommand -Command "pdrescue restore $player $($incident.Name) $entry"
        if ($answer -notmatch 'will be restored at their next join') { throw "S17: the restore of $entry answered: $answer" }
    }
    $after = Invoke-FullInventoryJoin -Fill $false
    $boxes = [int]$boxAside
    if ($after.Dropped['minecraft:brick'] -ne 1 -or $after.Dropped['minecraft:shulker_box'] -ne $boxes) {
        throw "S17: $($after.Dropped['minecraft:brick']) brick stack(s) and $($after.Dropped['minecraft:shulker_box']) shulker box(es) at the player's feet, expected 1 and $boxes."
    }
    if ($after.Log -notmatch "had no free slot for $($entries.Count) restored stack") { throw 'S17: the log does not say that the stacks were dropped.' }
    foreach ($entry in $entries) {
        $status = Get-EntryStatus -Incident $incident -Entry $entry
        if ($status -ne 'restored') { throw "S17: $entry is '$status', expected restored." }
    }
    return "S17 ${player}: with a full inventory, $($entries -join ' and ') dropped at the player's feet once; slot 17 before: $(if ($boxAside) { 'empty' } else { 'the shulker box' })"
}
