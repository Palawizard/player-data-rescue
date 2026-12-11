# Script test fixtures

Server logs of real smoke runs (`scripts/prod-smoke.ps1`, 2026-11-24), cut down for `scripts/test-script-helpers.ps1`. Each file keeps the boot up to the "Done" line, a few lines around the mod's first scenario warning and the shutdown. Lines holding a local path or describing the machine (JVM, operating system) were removed.

| File | Run |
|---|---|
| `neoforge-1.21.1-boot.log` | NeoForge 21.1.266 on Minecraft 1.21.1, band `1.21-1.21.4`, `logs/with-mod.log` |
| `fabric-26.3-boot.log` | Fabric Loader 0.20.1 on Minecraft 26.3, band `26.3`, `logs/with-mod.log` |
