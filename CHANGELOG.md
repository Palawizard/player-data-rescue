# Changelog

All notable changes to Player Data Rescue are listed here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and versions follow [Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added

- What the game deletes without an error is now set aside too, with its own report: an item, an effect or a vehicle whose mod is gone, a container that lost an item of a removed mod (1.21.1 and 26.3), data of a removed mod (Forge capabilities, Fabric API attachments and `mod:key` entries), and on NeoForge an attachment that fails to load. Once the mod is back, `/pdrescue restore` returns them; vehicles still cannot be restored.
- A message of its own for a player whose vehicle could not be loaded.

### Changed

- Restoring an item whose mod is still missing sets it aside again in a new incident instead of losing it.

### Fixed

- A restored stack that had to drop at the player's feet kept a wrong count when it was saved by an older Minecraft version. It now goes through the game's own data fixes.
- A restored stack that the game cannot read was marked as restored and lost. The restore now fails and can be tried again.

## [0.1.0] - 2026-12-07

First release, for Minecraft 1.20.1 (Forge, Fabric), 1.21.1 and 26.3 (Forge, Fabric, NeoForge).

### Added

- Rescue of a player whose saved data fails to load or to place them in the world ("Invalid player data"): the original files are backed up, every section and slot that still loads is kept, the parts that fail are set aside, and the player joins.
- When placement still fails, a second try on the same connection with a minimal profile (position, health, food and game mode), with every other section set aside.
- Fallback to `<uuid>.dat_old` when the player file is truncated or corrupted (done by the game itself on 1.21.1 and 26.3), and a fresh player when both files are unreadable, with the originals kept.
- Singleplayer and LAN host support: the host's data in `level.dat` (1.20.1, 1.21.1) or in their own player file (26.3).
- `report.txt` and `report.json` for each rescue, with the parts set aside, the errors and the suspected mods, and a message to online operators.
- Diagnosis of failures that do not come from the saved data: the vanilla disconnect is kept and a report names the suspected mod.
- Recurring issues: a part set aside at every join becomes one record, operators are told once per server start, and the record closes by itself once the part loads again.
- `/pdrescue` commands to list, show, restore, dismiss and export rescues. A restore never gives an entry twice.
- `config/playerdatarescue.json`: a master switch, switches for the player and operator messages, the command permission level, incident retention, the `.dat_old` fallback (1.20.1 only; later versions read it themselves), rescue of placement failures, the recurring threshold and full stack traces in the log.

### Known limitations

- Entries the game drops without any error (an item or an effect whose mod is gone, a vehicle of an unknown entity type, a NeoForge attachment that fails to decode) are not caught yet: the player joins and the entry is lost at the next save.
- A vehicle that was set aside cannot be restored yet; its data is kept in the rescue folder for manual recovery.
- No NeoForge build for 1.20.1.

[Unreleased]: https://github.com/Palawizard/player-data-rescue/compare/v0.1.0...HEAD
[0.1.0]: https://github.com/Palawizard/player-data-rescue/releases/tag/v0.1.0
