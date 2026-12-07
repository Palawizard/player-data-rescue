# Player Data Rescue

### Gets players past "Invalid player data" without deleting their save

[![Minecraft](https://img.shields.io/badge/Minecraft-1.20.1%20%7C%201.21.1%20%7C%2026.3-62B47A?logo=minecraft&logoColor=white)](docs/SUPPORT.md)
[![Loaders](https://img.shields.io/badge/Loaders-Forge%20%7C%20Fabric%20%7C%20NeoForge-2d6a4f)](docs/SUPPORT.md)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

![Chat after a rescue: the player's saved data failed to load, one part was set aside with restore and dismiss buttons, and the next step names the mod to update](https://cdn.modrinth.com/data/zjYsTx33/images/1c08cde29dcbfe506909a77526bb168128e219b8.png)

Player Data Rescue is a server-side mod for Forge, NeoForge and Fabric. When a player's saved data no longer loads, it backs up their file, keeps everything that still loads, sets the broken parts aside and lets the player join. Status: beta, first release 0.1.0.

## The problem

After a mod is updated, removed or rolled back, a player's save can hold mod data that throws while it loads, for example a Forge capability or a Fabric mod's own key. The server then refuses the player, and the log shows:

```
Couldn't place player in world
...
<player> lost connection: Invalid player data
```

The usual fix is to delete the player's file in `playerdata` (`players/data` on 26.3), which wipes their inventory, ender chest and position.

A save truncated after a crash fails differently. On 1.20.1 the player starts from scratch, and the next saves replace the broken file. On 1.21.1 and 26.3 the game tries `<uuid>.dat_old` first.

## What it does

- Backs up the player's file before touching anything.
- Loads the player data section by section and inventories slot by slot, sets aside each part that fails with its error, and lets the player in with the rest.
- Falls back to the previous save (`<uuid>.dat_old`) when the file is truncated or corrupted. On 1.21.1 and 26.3 the game already does this, and the mod keeps both files and reports it.
- Writes a plain-text and a JSON report that list what was set aside and the mods that most likely caused it, and tells online operators.
- Restores the set-aside parts later with a command, for example once the missing mod is back. A restore never gives an item twice. A vehicle cannot be restored yet: its data stays in the rescue folder.
- When the failure does not come from the saved data (a mod that fails on every login, even for a new player), it rescues nothing: the player is refused as before, and a diagnosis report names the likely mod.
- A part set aside at every join becomes one recurring issue, reported to operators once per server start and closed by itself once the part loads again.

Server-side only: clients do not need it, and it also works in singleplayer. It adds no blocks, items or registry entries, so it can be added to or removed from an existing world, and it has no dependency beyond the loader.

## What it does not do

- Some entries are dropped by the game itself without any error: an item or an effect whose mod is gone, a vehicle of an entity type that no longer exists, and on NeoForge an attachment that fails to decode. The player joins and the entry is lost. Version 0.1.0 does not see these entries yet; catching them is planned for a later version.
- It does not repair chunks, entities or block entities, and it does not fix the other mod's bug. It keeps the player's data safe until that mod is fixed or removed.
- It does not repair a corrupted file byte by byte. It only falls back to `<uuid>.dat_old`.

## Installation

1. Download the file for your Minecraft version and loader from the [releases page](https://github.com/Palawizard/player-data-rescue/releases):

   | Minecraft | Forge | Fabric | NeoForge |
   | --- | --- | --- | --- |
   | 1.20.1 | yes | yes | no |
   | 1.21.1 | yes | yes | yes |
   | 26.3 | yes | yes | yes |

2. Put it in the server's `mods` folder (in singleplayer, the client's `mods` folder).
3. Start the server once to create `config/playerdatarescue.json`.

Java 17 for 1.20.1, 21 for 1.21.1 and 25 for 26.3, as Minecraft itself requires. Support for more Minecraft versions is planned in [docs/SUPPORT.md](docs/SUPPORT.md).

## Usage

Rescues happen automatically. Each rescue writes a folder under `<world>/playerdatarescue/<player uuid>/` with the original files, the set-aside parts, `report.txt` and `report.json`.

| Command | Purpose |
| --- | --- |
| `/pdrescue list [player]` | List rescues and recurring issues |
| `/pdrescue show <player> <incident>` | Show what was set aside and why |
| `/pdrescue restore <player> <incident> [entry\|all]` | Put set-aside parts back at the player's next join |
| `/pdrescue dismiss <player> <incident> [entry\|all]` | Mark parts as handled |
| `/pdrescue dismiss recurring <key>` | Close a recurring issue |
| `/pdrescue export <player> <incident>` | Print the folder path for a bug report |

Commands require permission level 3 by default (`commandPermissionLevel` in the config). The exact behaviour is in [docs/SPEC.md](docs/SPEC.md).

## Status

Beta. Every file is built and tested on its own, and CI runs each release JAR on a real dedicated server of its loader and Minecraft version before it ships ([docs/TESTING.md](docs/TESTING.md)). Please report a problem in the [issues](https://github.com/Palawizard/player-data-rescue/issues), with the `report.txt` of the rescue.

## Documentation

- [docs/SPEC.md](docs/SPEC.md): behaviour and acceptance scenarios
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): code layout and hook points
- [docs/SUPPORT.md](docs/SUPPORT.md): supported versions and loaders
- [docs/TESTING.md](docs/TESTING.md): test strategy
- [docs/DECISIONS.md](docs/DECISIONS.md): decision records
- [CONTRIBUTING.md](CONTRIBUTING.md), [CHANGELOG.md](CHANGELOG.md) and [docs/release-checklist.md](docs/release-checklist.md)

## License

Distributed under the [MIT License](LICENSE).
