package fr.palawi.playerdatarescue.mc;

import fr.palawi.playerdatarescue.core.ModInfo;
import fr.palawi.playerdatarescue.core.data.PlayerData;
import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.data.VanillaKeys;
import fr.palawi.playerdatarescue.core.drops.SilentDrops;
import fr.palawi.playerdatarescue.core.incident.Incident;
import fr.palawi.playerdatarescue.core.incident.IncidentRecorder;
import fr.palawi.playerdatarescue.core.incident.IncidentStore;
import fr.palawi.playerdatarescue.core.nbt.Snbt;
import fr.palawi.playerdatarescue.core.rescue.RescueResult;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sets aside what the game dropped while loading a player (trigger T4, ADR-PDR-015). The band
 * reports a load that looks odd; the search and the incident wait until the player is in the world.
 */
final class DropService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModInfo.MOD_ID);

    private static final String UNCHECKED_REASON =
            "it could not be checked after the join; look at what the player has before restoring it again";

    /** The last load of each player who is joining, only when it looked odd; empty when that check failed. */
    private static final Map<UUID, Optional<LoadedPlayer>> ODD_LOADS = new HashMap<>();
    /** See {@link SilentDrops.Found#writtenBack}. The installed mods decide it, so it holds as long as the process. */
    private static final Set<String> WRITTEN_BACK = new HashSet<>();

    /**
     * What the game dropped during one load.
     *
     * @param complete false when part of the data could not be checked
     */
    record Search(LoadedPlayer player, List<SilentDrops.Drop> drops, boolean complete) {
        private static final Search NOTHING = new Search(null, List.of(), true);
        private static final Search UNCHECKED = new Search(null, List.of(), false);

        List<RescueResult.SetAside> asides() {
            return drops.stream().map(SilentDrops.Drop::aside).toList();
        }
    }

    private DropService() {}

    /** The game loaded this player; {@code odd} is empty when nothing can be missing. */
    static void loaded(UUID id, Optional<LoadedPlayer> odd) {
        if (odd.isPresent()) {
            ODD_LOADS.put(id, odd);
        } else if (!ODD_LOADS.isEmpty()) {
            ODD_LOADS.remove(id);
        }
    }

    /** The band could not tell whether this load looks odd; it logged why. */
    static void unchecked(UUID id) {
        ODD_LOADS.put(id, Optional.empty());
    }

    /**
     * True when a key of mod data belongs to a mod that is not installed and may be lost.
     *
     * @param rootKeys the top-level keys of the player's data
     * @param keysIn the keys of one of its compounds, by name; none when it is absent
     */
    static boolean anyOfMissingMod(Set<String> rootKeys, Function<String, Set<String>> keysIn) {
        for (String container : PlayerData.ATTACHMENT_CONTAINERS) {
            if (rootKeys.contains(container) && anyOfMissingMod("attachment.", keysIn.apply(container))) {
                return true;
            }
        }
        return anyOfMissingMod("key.", rootKeys);
    }

    private static boolean anyOfMissingMod(String idPrefix, Set<String> keys) {
        for (String key : keys) {
            if (!VanillaKeys.isKnown(key)
                    && SilentDrops.ofMissingMod(key, RescueService.bridge().mods())
                    && !WRITTEN_BACK.contains(idPrefix + key)) {
                return true;
            }
        }
        return false;
    }

    /** The login of this player ended, one way or another. */
    static void forget(UUID id) {
        if (!ODD_LOADS.isEmpty()) {
            ODD_LOADS.remove(id);
        }
    }

    /**
     * Looks for what the game dropped from the data it placed this player with. Changes nothing;
     * tells {@link RestoreService} when an entry it follows cannot be decided.
     */
    static Search search(GameJoin join) {
        Optional<LoadedPlayer> odd = ODD_LOADS.isEmpty() ? null : ODD_LOADS.remove(join.id());
        if (odd == null) {
            return Search.NOTHING;
        }
        if (odd.isEmpty()) {
            RestoreService.unknown(join, UNCHECKED_REASON);
            return Search.UNCHECKED;
        }
        LoadedPlayer player = odd.get();
        SilentDrops.Found found;
        try {
            if (!player.inWorld()) {
                LOGGER.warn(
                        "[{}] the player instance of {} was replaced after the load, so what the game dropped from"
                                + " the saved data is not checked",
                        ModInfo.MOD_ID,
                        join.name());
                RestoreService.unknown(join, UNCHECKED_REASON);
                return Search.UNCHECKED;
            }
            found = SilentDrops.find(
                    player.data(),
                    player.dataVersion(),
                    player,
                    RescueService.bridge().mods(),
                    WRITTEN_BACK);
        } catch (RuntimeException | LinkageError e) {
            LOGGER.error(
                    "[{}] could not look for data the game dropped while loading {}; anything it dropped is lost at"
                            + " the next save, as without this mod",
                    ModInfo.MOD_ID,
                    join.name(),
                    e);
            RestoreService.unknown(join, UNCHECKED_REASON);
            return Search.UNCHECKED;
        }
        WRITTEN_BACK.addAll(found.writtenBack());
        found.unchecked()
                .forEach((unit, failure) -> LOGGER.error(
                        "[{}] could not check whether the game loaded {} of {}: {}",
                        ModInfo.MOD_ID,
                        unit.id(),
                        join.name(),
                        Snbt.write(unit.payload()),
                        failure));
        found.unchecked().keySet().forEach(unit -> RestoreService.missing(join, unit, false, UNCHECKED_REASON));
        for (SilentDrops.Drop moved : found.moved()) {
            LOGGER.warn(
                    "[{}] {} joined, and {} ({}), but something moved that stack out of its slot already, so it is"
                            + " not set aside. Its saved data: {}",
                    ModInfo.MOD_ID,
                    join.name(),
                    moved.aside().failure().getMessage(),
                    moved.aside().unit().id(),
                    Snbt.write(moved.aside().unit().payload()));
            RestoreService.missing(
                    join,
                    moved.aside().unit(),
                    true,
                    "the game lost an item inside this stack, which only the server log and this incident hold");
        }
        return new Search(player, found.drops(), found.unchecked().isEmpty());
    }

    /**
     * The player joined without a rescue. Sets aside what the game dropped, before any save of
     * the player; true when the game loaded everything.
     */
    static boolean finish(GameJoin join) {
        Search search = search(join);
        if (search.drops().isEmpty()) {
            return search.complete();
        }
        RescueResult result = RescueResult.dropped(search.asides());
        IncidentStore store = new IncidentStore(join.worldDirectory());
        Path folder;
        Incident incident;
        try {
            folder = store.create(join.id(), LocalDateTime.now());
            List<String> originals = IncidentStore.backup(folder, join.source().backupFiles());
            incident = IncidentRecorder.record(
                    RescueService.context(join, folder, originals),
                    result,
                    Optional.of(search.player().dataVersion()));
        } catch (IOException | RuntimeException e) {
            LOGGER.error(
                    "[{}] could not set aside the data the game dropped while loading {}; it is lost at the next"
                            + " save, as without this mod",
                    ModInfo.MOD_ID,
                    join.name(),
                    e);
            lost(join, search.asides(), search);
            return false;
        }
        RestoreService.rescued(join, result, folder);
        clearSlots(join, search, incident, folder);
        LOGGER.warn(
                "[{}] {} joined, but the game could not load {} part(s) of the saved data; set aside. Report: {}",
                ModInfo.MOD_ID,
                join.name(),
                incident.entries().size(),
                folder.resolve("report.txt"));
        RescueService.saveAndPrune(join, store);
        RescueService.notify(join, incident, RescueService.shown(join, folder));
        RecurringService.rescued(join, result);
        return false;
    }

    /** No incident holds what was taken out of the data, so the log does. */
    static void lost(GameJoin join, List<RescueResult.SetAside> asides, Search search) {
        for (RescueResult.SetAside aside : asides) {
            Unit unit = aside.unit();
            LOGGER.error("[{}] lost {} of {}: {}", ModInfo.MOD_ID, unit.id(), join.name(), Snbt.write(unit.payload()));
            boolean inPart = search.drops().stream().anyMatch(drop -> drop.inPart() && drop.aside() == aside);
            RestoreService.missing(
                    join, unit, inPart, "the game lost it again, and it could not be set aside (see the server log)");
        }
    }

    /**
     * Takes what the game kept of each stack out of its slot, once the incident that holds the
     * whole stack is written.
     */
    static void clearSlots(GameJoin join, Search search, Incident incident, Path folder) {
        for (SilentDrops.Drop drop : search.drops()) {
            if (!drop.inPart()) {
                continue;
            }
            Unit unit = drop.aside().unit();
            if (incident.entries().stream()
                    .anyMatch(entry -> entry.tooLarge() && entry.id().equals(unit.id()))) {
                LOGGER.warn(
                        "[{}] {} of {} is too large to be restored from {}, so what the game kept of it stays in its"
                                + " slot; the whole stack is only in original/",
                        ModInfo.MOD_ID,
                        unit.id(),
                        join.name(),
                        folder);
                continue;
            }
            try {
                search.player().clearSlot(unit);
            } catch (RuntimeException | LinkageError e) {
                LOGGER.error(
                        "[{}] {} is set aside in {}, but what is left of it could not be taken from {}: restoring it"
                                + " gives that part a second time",
                        ModInfo.MOD_ID,
                        unit.id(),
                        folder,
                        join.name(),
                        e);
            }
        }
    }
}
