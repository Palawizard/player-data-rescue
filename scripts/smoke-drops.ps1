# More checks of what the game drops while it loads a player (SPEC.md section 2, Silent drops),
# dot-sourced by prod-smoke.ps1 after smoke-scenarios.ps1 and smoke-restore.ps1.
# Works on Windows PowerShell 5.1 and on PowerShell 7.
# Uses from smoke-scenarios.ps1: Invoke-PrepareJoin, Invoke-RconCommand, Get-RconAnswer,
# Set-PlayerModes, Start-JoinBot, Wait-JoinBot, Wait-JoinBotAfterFailure, Wait-ForLog,
# Get-LatestLogLength, Get-LogSince, Get-PlayerIncidents, Get-PlayerDataFolder, Get-OfflineUuid;
# from smoke-restore.ps1: Get-IncidentReport, Get-EntryStatus.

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
    # must join as without the mod, and the log must hold the data of the lost item.
    $player = 'BlockedBot'
    $scenario = @{ Id = 'unwritable incident'; Player = $player; Setup = @(@{ Command = "item replace entity $player container.17 with minecraft:brick 12"; Answer = (Get-RconAnswer Item $player) }) }
    Invoke-PrepareJoin -Scenario $scenario -Modes 'rename-item' -RunSetup $true | Out-Null
    Set-PlayerModes -Player $player -Modes ''
    $blocker = Join-Path $serverDir "smokeworld/playerdatarescue/$(Get-OfflineUuid -Name $player)"
    [System.IO.File]::WriteAllText($blocker, 'not a folder')
    try {
        $offset = Get-LatestLogLength
        $output = Wait-JoinBot -Bot (Start-JoinBot -Player $player -StaySeconds 4)
        Start-Sleep -Seconds 2
        $log = Get-LogSince -Offset $offset
    } finally {
        [System.IO.File]::Delete($blocker)
    }
    if ($output -notmatch 'left after staying') { throw "unwritable incident: $player could not stay: $output" }
    if ($output.Contains('playerdatarescue.player')) { throw "unwritable incident: $player was told about a rescue that was not recorded." }
    if ($log -notmatch "could not set aside the data the game dropped while loading $player") { throw 'unwritable incident: the log does not say that nothing was set aside.' }
    if ($log -notmatch "lost inv\.17 of ${player}: .*pdrtest_removed:brass_ingot") { throw 'unwritable incident: the log does not hold the data of the lost item.' }
    return "unwritable incident: $player joined, the data of inv.17 is in the log"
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
        $dropped = @{}
        foreach ($item in 'minecraft:brick', 'minecraft:shulker_box') {
            # An "execute if" that does not match answers "Test failed".
            $answer = (Invoke-RconCommand -Command "execute at $player if entity @e[type=minecraft:item,distance=..6,nbt={Item:{id:`"$item`"}}]").Trim()
            $dropped[$item] = $(if ($answer -match 'count: (\d+)') { [int]$Matches[1] } else { 0 })
        }
        if ($Fill) {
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
    # 1.21.1 and 26.3, or the restore would make a second one; 1.20.1 lost nothing of it.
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
