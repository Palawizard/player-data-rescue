# Functional specification

Status: draft v1. Terms in italics are defined in the glossary at the end.

## 1. Where player data comes from

| Context | Source of the joining player's data |
|---|---|
| Dedicated server, and LAN guests | `<world>/playerdata/<uuid>.dat` (gzip NBT), with `<uuid>.dat_old` as the previous save |
| Singleplayer host and LAN host | 1.20.1 and 1.21.1: the `Data.Player` compound in `<world>/level.dat`, with `level.dat_old`. 26.3: the host's own player file, as for any other player |

Both sources are handled. In every flow below, the *source file* is whichever applies.

## 2. Triggers

| Id | Situation | Vanilla outcome (verify per band) |
|---|---|---|
| T1 | Reading or decoding the player data throws while the player is loaded or placed. | Disconnect with "Invalid player data". The log shows `Couldn't place player in world`. |
| T2 | The source file exists and is not empty, but cannot be parsed (truncated or corrupted gzip or NBT). | Depends on the version. The player may be created fresh, and the next save overwrites the original. |
| T3 | Code that runs during placement throws because of the player's data, for example a mod reacting to one of its attachments on login. | Same as T1. |
| T4 | The data holds an entry that the game drops while it loads the player, without failing the join (§2, Silent drops). | The player joins. The entry is lost at the next save, and nobody in the game is told. |

T1 to T3 are handled since 0.1.0, T4 since 0.2.0. What vanilla does in each case is recorded per band in [ARCHITECTURE.md](ARCHITECTURE.md).

### Silent drops

The entries T4 covers:

| Entry | Dropped when |
|---|---|
| A stack in an inventory, equipment or ender chest slot | the game's decoder gives nothing for it (unknown item id, or data it refuses), and the slot is empty once the player is loaded |
| A stack that holds other items (shulker box, bundle, a mod's bag that keeps its content in the stack) | the game keeps the stack but loses an item inside it, because that item's id is unknown or its data is refused. The whole stack is set aside with all its content, and what the game kept of it leaves the slot. On 1.20.1 the game leaves the content of a carried container as it is, so nothing is lost and nothing is set aside |
| An effect | the game's decoder gives nothing for it |
| The vehicle | its entity type is unknown |
| A NeoForge attachment | its type is unknown, or its reader throws |
| A Forge capability (a key of `ForgeCaps`), a Fabric API attachment (a key of `fabric:attachments`), or a top-level key written as `mod:key` | no installed mod has that id, and the game would not write the key back at the next save |

Left out, because the entry is not lost or cannot be told apart:

- Slots outside the ones vanilla has. A mod that adds slots loads them itself.
- A stack that stays in its slot but loses something other than an item, for example an enchantment of a removed mod. Setting it aside would take a usable item from the player.
- On 1.21.1, a stack whose saved count is outside what the game accepts (1 to 99), for example after a mod that allows larger stacks is removed. The game reads it as a single item and reports nothing. 26.3 refuses such a stack, so there it is a drop.
- A top-level key without a namespace, since nothing says which mod it belongs to.
- A Fabric API attachment of an installed mod whose data that mod can no longer read. Fabric API skips it with a warning in the log.
- A stack that lost an item inside it and that something moved out of its slot before the check. It stays where it is, and the log gives its saved data.
- A passenger of an unknown type on a vehicle whose own type is known.
- On 1.20.1 without Forge, effects are saved as numbers. When a mod is removed, its number may belong to another effect, which the game then gives. Only a number that belongs to no effect is a drop.

### Failures that do not come from the data

Some "Invalid player data" errors happen with any data, even for a brand new player. A mod's own login or serialization code fails every time. Saved data cannot fix that, so the mod treats it differently:

- When placement still fails with the *minimal profile* (§4.3), the failure is classified as *not data-related*.
- The mod restores the vanilla outcome (disconnect), keeps the incident and its backups, and writes a *diagnosis report* (§6) that says the saved data is not the cause and names the suspects (§5).
- No rescue is attempted on the next join for that player until the server restarts or the mod list changes. This avoids a rescue loop.

## 3. Rescue flow

When T1, T2 or T3 occurs for player P (T4 is described after the steps):

1. Backup. Copy the source file and its `_old` counterpart, unchanged, into the *incident* folder. If the copy fails, stop and fall back to vanilla behaviour, with an error in the log. The mod never continues without a backup.
2. Parse. Read the raw NBT root. If parsing fails (T2), try the `_old` file. If both fail, P starts as a new player, and the incident records "unreadable file".
3. Salvage. Rebuild P section by section (§4). Each section loads on its own. A failure quarantines that section or that single entry, and salvage continues.
4. Place. Place P in the world with the salvaged data. If placement fails, retry once with the minimal profile. If that fails too, the failure is not data-related (§2). A retry after a failed placement runs on the same connection: the client only gets the packets of the placement that worked, and stays connected (ADR-PDR-012).
5. Persist. Save P's new state through the normal save path straight away, so the broken data is not read again on the next join. The original file is already in the incident folder.
6. Report. Write `report.txt` and `report.json` (§6), and log a one-line summary with the incident path.
7. Notify, if enabled (§8). P sees "Some of your saved data could not be loaded and was set aside. An admin can restore it." Online operators see the player, the number of quarantined parts, the suspects and a clickable `/pdrescue show` command.

A player is rescued at most once per join attempt.

T4 does not fail the join, so there is nothing to retry. The mod looks for dropped entries right after the game's own read, in memory. When it finds some and P is in the world, and before any save of P:

1. Backup, as in step 1. If the copy fails, nothing is changed and vanilla's outcome stands, with an error in the log.
2. Each dropped entry becomes a quarantine entry with its original data. Once the incident is written, a stack the game kept in part leaves its slot, unless the whole stack is too large for quarantine: then nothing can restore it, so P keeps what is left.
3. Persist, report and notify, as in steps 5 to 7. The incident has the trigger T4 and the outcome `rescued`.

When the incident cannot be written, nothing of P changes and the log gives the data of each dropped entry. An entry whose check fails is logged with its data too, and does not stop the check of the others. When another mod replaced the player object after the load, the check is skipped and the log says so.

Entries dropped from the data a T1 or T3 rescue placed go into the incident of that rescue. After a T2, they get an incident of their own next to the one of the unreadable file.

## 4. Salvage model

### 4.1 Sections

| Section | Granularity | Notes |
|---|---|---|
| Core | whole | UUID, position, rotation, dimension, game mode, health, food, saturation, XP, air, fire, fall distance, abilities, spawn point. Invalid values are clamped to safe defaults and never quarantined. An unknown dimension sends P to the overworld spawn (1.20.1 and 1.21.1; on 26.3 the spawn is chosen during configuration, before the rescue). |
| Inventory | per slot | Main inventory, armor, offhand, and equipment slots on versions that store them separately. |
| Ender chest | per slot | |
| Effects | per effect | |
| Recipe book, advancements, stats | whole | Advancements and stats live in their own files on most versions. Optional and isolated. |
| Attachments, capabilities, components | per key | NeoForge data attachments, Forge capabilities, Fabric data attachments, and third-party component systems stored on the player. |
| Vehicle and passengers | whole | On failure, P is placed alone at the stored position. |
| Unknown top-level keys | per key | Top-level keys that vanilla does not read and whose load throws. |

### 4.2 Quarantine entry

A failing unit (a slot, an effect, an attachment key or a whole section) becomes a quarantine entry:

- `id`: short and stable, for example `inv.17`, `ender.3`, `effect.examplemod:poison_cloud`, `attachment.examplemod:mana`.
- `section`, and `slot` when relevant.
- `raw`: the original NBT of the unit, as SNBT and as binary NBT.
- `error`: exception class, message, the first 15 stack frames and the "Caused by" chain. An entry the game dropped without an exception (T4) has the reason the game gave, and no frames.
- `suspects`: a list of `{ modId, reason, confidence }` (§5).
- `status`: `quarantined`, `restored`, `dismissed` or `restore_failed`.

### 4.3 Minimal profile

The vanilla core only: position (world spawn if invalid), health 20, food 20 and the stored game mode. Every other section is quarantined whole. It is used only when salvage followed by placement fails.

### 4.4 Recurring failures

A mod that saves data it cannot read back breaks every login, and each join then sets the same key aside again. To keep this readable, the joins of one key are grouped in a record. The record only groups: every join keeps its own incident as usual (backup in `original/`, report, restorable entries, retention of §6), so nothing is lost.

- Only mod data counts: an attachment or capability (`attachment.<key>`) or an unknown top-level key (`key.<key>`), which a mod writes again at every save. A slot, an effect or the vehicle is gone from the data once set aside. Only the units of a rescue that ends with the salvaged data count; a minimal profile sets whole sections aside, not one key. A key counts only when the rescue singled out its mod: when one failed load made it set aside the data of several mods at once, because no suspect matched, none of those keys counts. A top-level key without a namespace counts as a mod of its own. A key the game itself drops, because no installed mod reads it, does not count: no mod writes it again, so it is gone from the data.
- A key set aside for the same player on `recurringThreshold` consecutive joins (default 3, at least 2), or for `recurringThreshold` different players that each have a streak on it, becomes a *recurring issue*. A join of that player where the key does not fail ends the streak. Streaks are kept in `<world>/playerdatarescue/<uuid>/streaks.json` with the player's name, so a restart does not reset them.
- A recurring issue has one record under `<world>/playerdatarescue/recurring/`, holding the key, the suspected mod, the players concerned (every player with a streak on the key when it is made, and those who fail on it later), the first and last occurrence, a counter (the failed joins of every streak on that key when the record is made, then one per join), and the first and the latest payload, as SNBT in the record and as binary NBT next to it. File names are the key with unsafe characters replaced and a hash of the exact key, so two keys never share a file.
- Later failures of that key are counted in the record; each of them still has its incident.
- Operators are told once per server start: "Mod X saves player data it cannot load back. That data is set aside at every login until X is fixed. Report it to X with the file below." When no mod stands out, the message asks them to report it to the mod that owns the data. The usual incident message of §7 is sent at every join as well.
- The record is closed by `/pdrescue dismiss recurring <key>`, or automatically when the key loads successfully again: a player of the record joins without a failure and their saved data holds the key. A closed record moves to `recurring/closed/` with its payloads; nothing is deleted. After a dismiss, or once a record closes on its own, a new record of the same key tells operators again.
- A record file that cannot be read is left as it is: it is not counted, closed or replaced, and `/pdrescue list` names it, as does the server log at the first join after a start that reads the records. A `streaks.json` that cannot be read counts as no streak and is replaced at the next failure.

## 5. Suspected mod attribution

| Signal | Confidence |
|---|---|
| The namespace of the failing registry id (item, effect, attachment key, entity type), when no installed mod has that namespace | High: "mod not installed" |
| The same namespace, when the mod is installed | High: "the mod's data failed to load" |
| The first stack frame whose class belongs to an installed mod JAR, skipping this mod, the loader, Minecraft and the JDK | Medium |
| A Minecraft frame changed by a mixin whose owning mod can be found | Low |

At most three suspects, without duplicates. Reports say "most likely", never "caused by".

## 6. Incident storage and reports

```
<world>/playerdatarescue/
  <uuid>/
    <yyyyMMdd-HHmmss>/          one incident
      original/                 untouched copies of the source files
      quarantine.json           entries (§4.2) without binary payloads
      quarantine/<entry-id>.nbt binary payload of each entry
      report.txt
      report.json
    restore-queue.json          entries queued by /pdrescue restore (§7.1)
    restore-pending.dat         entries on their way into the data at a join (§7.1)
    streaks.json                consecutive failures of each mod data key (§4.4)
  recurring/
    <key>-<hash>.json           one recurring issue (§4.4)
    <key>-<hash>.first.nbt      first payload of that key
    <key>-<hash>.latest.nbt     latest payload of that key
    closed/                     closed records, with their payloads
```

- The folder lives inside the world, so world backups include it.
- `report.txt` starts with one sentence saying what happened. It then gives the player name and UUID, the date, the Minecraft, loader and mod versions, and the trigger. Next comes the list of kept and set-aside parts in plain words (for example "Slot 17: 12 brass ingots (create)"), followed by the suspects and the next step (for example "reinstall create, then run `/pdrescue restore <player> <incident>`"). The raw errors are in an appendix.
- A *diagnosis report* (not data-related failures, §2) has the same layout, but says that the saved data is not the cause and that nothing was changed.
- `report.json` holds the same content with a schema version.
- Retention keeps the latest `maxIncidentsPerPlayer` incidents (default 20). Incidents that still have an entry that can be restored (`quarantined` or `restore_failed`) are never pruned automatically.
- An entry's status is `quarantined`, `restored`, `dismissed`, `restore_failed` or `set_aside_again` (§7.1).

## 7. Commands

The root command is `/pdrescue`. The permission level is configurable (default 3). The console can run every command.

| Command | Effect |
|---|---|
| `/pdrescue list [player]` | List incidents and recurring issues, with counts and status. |
| `/pdrescue show <player> <incident>` | Print the summary and the entries, each with a clickable restore action. |
| `/pdrescue restore <player> <incident> [entry\|all]` | Re-apply entries (§7.1). |
| `/pdrescue dismiss <player> <incident> [entry\|all]` | Mark entries as dismissed. The data stays on disk. |
| `/pdrescue dismiss recurring <key>` | Close a recurring issue. For a player named `recurring`, `dismiss` takes their UUID. |
| `/pdrescue export <player> <incident>` | Print the incident folder path for bug reports. |

Player arguments accept an online player's name, and the name or UUID of a player who has incidents, online or not. `restore all` and `dismiss all` leave dismissed entries alone; a dismissed entry can still be restored by its id. Clickable actions use the player's UUID.

### 7.1 Restore

Decided on 2026-11-24 (ADR-PDR-013): a restore always goes through the game's own read at the player's next join, online or not.

- The command queues the entries in `<world>/playerdatarescue/<uuid>/restore-queue.json`. An online player is told to leave and join again to get them back.
- At the next join, before the game reads P's data, the mod copies the source files into a new incident (trigger `RESTORE`, outcome `restore_backup`), then puts the entries into the data. The game's read then decodes each entry, as it decodes the rest. Without that backup nothing is changed, and the entries stay queued.
- Inventory and ender chest entries go back into their original slot if it is empty, otherwise into the first free slot of the same container, otherwise they drop at P's feet with no pickup delay once P is in the world, and the drop is logged.
- Effects come back with their saved remaining duration.
- Attachments, mod keys, effects and the recipe book replace what P has under the same key. The value they replace is kept as a quarantine entry of the backup incident, so it can be restored in turn. Entries are never merged, and two queued entries on the same key do not go back at the same join: the second becomes `restore_failed` and can be queued again after that join.
- Vehicles cannot be restored in v1. The payload is kept for manual recovery. When the vehicle is all an incident set aside, the message to P and the next step of the report say so instead of promising a restore.
- An entry saved with another data version than P's current data is refused, since the game would read it with the wrong data fixes.
- The entries on their way into the data are recorded in `<world>/playerdatarescue/<uuid>/restore-pending.dat` before the data changes, with a hash of P's file as it was. Until the join's result settles them, they are neither queued nor dismissed again.
- Where the join ends decides each entry. An entry's payload is restorable from one place at a time, so no restore brings the same items back twice.
  - P is in the world without a rescue: each entry becomes `restored`, and restoring it again does nothing. Queuing the same entry twice before the join restores it once.
  - P is in the world after a rescue of that join: an entry the rescue set aside again, or every entry when P did not join with the salvaged data, becomes `set_aside_again`, with the new incident in its reason. It is restored from that incident, and never queued again from this one. The other entries become `restored`.
  - P is in the world, but the game dropped the entry again and it could not be set aside, or the check for dropped entries failed: the entry becomes `restore_failed` with the reason, and can be queued again. When only the check failed, the reason says to look at what P has first.
  - P is in the world with a part of the entry, for example a shulker box without one of its items, or an inventory without one of its stacks, and the rest could not be set aside: the entry becomes `restored`, with a reason that says what may be missing and why. Its data is in the server log.
  - P is not in the world (the failure is not data-related, the rescue is off or did not run): P's data is put back as it was before the restore, the half-placed player is removed without a save, and each entry becomes `restore_failed`. It can be queued again. The values the backup incident kept as replaced are in P's data again, so they become `restored` there.
  - The join never reports its result (the server stops, or P leaves between the read and the placement): the next join of P settles it. If P's file is still the one from before the restore, the entries are queued again and the replaced values of the backup become `restored`; otherwise the data holds the entries, and they become `restored`.
- Stacks that drop at P's feet are not part of the data, so they drop whenever P gets in, even after a rescue or at a later join. They go through the game's data fixes from the version they were saved with. A stack the game cannot read is logged with its data and not dropped: an entry whose stacks all fail this way becomes `restore_failed`, any other such stack is tried again at P's next join. When another mod cancels or replaces the drop, the log says so with the stack's data, and the stack is not tried again, since that mod may have given it itself: the status of the entry stays as it is, with a reason that says to check that P got it, and the message to P does not count an entry whose stacks all ended this way.
- An entry that cannot go back (missing payload, another data version, a section with an element that is not a stack or an effect) becomes `restore_failed` with the reason and keeps its payload; vehicles are refused by the command already. When no entry of a join goes into the data, no backup incident is made.
- Naming a dismissed entry in `restore` sets it aside again (`quarantined`) before it is queued, so retention keeps its incident.

## 8. Configuration (`config/playerdatarescue.json`)

| Key | Default | Meaning |
|---|---|---|
| `enabled` | `true` | Master switch. |
| `notifyPlayer` | `true` | Message to the rescued player. |
| `notifyOperators` | `true` | Summary to online operators. |
| `commandPermissionLevel` | `3` | Permission level for `/pdrescue`. |
| `maxIncidentsPerPlayer` | `20` | Retention for fully handled incidents. |
| `useDatOldFallback` | `true` | Try the `_old` file when the main file cannot be parsed. On 1.21.1 and 26.3 the game itself reads `.dat_old` whatever this setting says (checked in their sources), and the report says so; on 1.20.1 the mod does it. |
| `rescuePlacementFailures` | `true` | Handle T3. When `false`, the player is still disconnected as without the mod, but a half-placed player is removed without being saved, so the data on disk stays the original. |
| `recurringThreshold` | `3` | Joins or players before a failure becomes a recurring issue (§4.4). At least 2. |
| `logFullStackTraces` | `false` | Put full traces in the log. They are always in `report.txt`. |

## 9. Acceptance scenarios

Each scenario maps to automated tests: fixture tests, or the production-JAR smoke test with the dev-only test mod (see [TESTING.md](TESTING.md)).

| Id | Given | When | Then |
|---|---|---|---|
| S1 | P has an item from mod X in slot 17, and X is removed. | P joins. | P joins with every other slot intact. Slot 17 is quarantined with the suspect X (not installed). The original files are backed up and a report is written. |
| S2 | P has an attachment whose decoder throws (test mod). | P joins. | P joins. Only that attachment is quarantined, with the test mod as suspect. |
| S3 | P has an effect with an unknown id. | P joins. | P joins without that effect, and the entry is quarantined. |
| S4 | P logged out riding an entity type that no longer exists. | P joins. | P is placed at the stored position, not mounted. The vehicle section is quarantined. |
| S5 | `<uuid>.dat` is truncated and `.dat_old` is valid. | P joins. | P joins with the `.dat_old` data. Both originals are backed up. The trigger is T2. |
| S6 | Both files are unreadable. | P joins. | P joins as a new player. The originals are kept and the report says "unreadable file". |
| S7 | S1 happened, then X is reinstalled. | An operator runs `restore all`. | The slot 17 item comes back once. A second `restore all` changes nothing. A `restore all` before X is back sets the item aside again in a new incident. |
| S8 | Singleplayer world whose host data has S2's broken attachment (Forge or Fabric). | The world opens. | Same as S2, with copies of the host data in `original/` (`level.dat` and `level.dat_old` on 1.20.1 and 1.21.1, the player file and its `.dat_old` on 26.3). |
| S9 | Dedicated server with the mod, client without it. | Any scenario. | The client connects normally. Messages use vanilla text components only. |
| S10 | The mod is removed after incidents were recorded. | The world loads. | The world loads normally, and the `playerdatarescue/` folder is ignored. |
| S11 | The test mod throws on every placement, whatever the data. | P joins twice. | Both joins end with the vanilla disconnect. One incident and one diagnosis report are written, saying the data is not the cause and naming the test mod. The second join does not retry a rescue. Nothing loops or crashes. |
| S12 | Valid player data, with items, effects and a filled shulker box. | P joins. | No incident and no file written. The extra work on the normal path is under 1 ms (median of three joins). |
| S13 | The test mod saves an attachment it cannot read back. | P joins and leaves four times. | Every join creates an incident. From the third consecutive failure the key becomes a recurring issue: one record, created at the third join with a counter of 3, and at 4 after the fourth; operators get the recurring notice once. |
| S14 | S13, then the test mod is switched to a fixed behaviour. | P joins. | The attachment loads, and the recurring record is closed automatically. |
| S15 | The test mod's placement fails only when P's saved data holds its attachment (a data-related T3). | P joins with the vanilla client. | P joins with the minimal profile on the same connection, the client stays connected and moves its player. One incident: T3, minimal profile, the attachment set aside with the other sections, the test mod as suspect. |
| S16 | S15, then the test mod's placement accepts the attachment again. | An operator runs `restore` for the whole inventory twice, and P joins after each. | The stacks come back once, in their slots, and the second restore says the entry is already restored. The data before the restore is backed up in a new incident. |
| S17 | P has a shulker box in slot 17 that holds an item from mod X and a vanilla item, and X is removed. | P joins. | 1.21.1 and 26.3: slot 17 is empty, and the shulker box is quarantined with both items, with the suspect X (not installed). 1.20.1: the shulker box stays in its slot with its content unchanged, and there is no entry for it. |
| S18 | P's data holds a capability, an attachment (NeoForge or Fabric API) or a `mod:key` of mod X, and X is removed. | P joins. | That key is quarantined with the suspect X (not installed). Everything else stays. |

## Glossary

- *Source file*: the file that holds P's saved data (§1).
- *Incident*: one rescue or diagnosis for one player, stored in its own folder.
- *Quarantine entry*: a unit of data that failed to load or was dropped, kept raw with its error.
- *Silent drop*: an entry the game drops while loading, without failing the join (§2).
- *Salvage*: loading data section by section and keeping every unit that loads.
- *Minimal profile*: the vanilla core only (§4.3).
- *Not data-related*: a failure that happens even with the minimal profile (§2).
- *Diagnosis report*: the report written for a failure that is not data-related.
- *Recurring issue*: one key failing again and again (§4.4).
