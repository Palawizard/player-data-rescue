package fr.palawi.playerdatarescue.mc;

import fr.palawi.playerdatarescue.core.ModInfo;
import fr.palawi.playerdatarescue.core.data.VanillaKeys;
import fr.palawi.playerdatarescue.core.drops.SilentDrops;
import fr.palawi.playerdatarescue.core.incident.Incident;
import fr.palawi.playerdatarescue.core.incident.IncidentRecorder;
import fr.palawi.playerdatarescue.core.incident.IncidentStore;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sets aside what the game dropped while loading a player (trigger T4, ADR-PDR-015). The band
 * reports a load that looks odd; the search and the incident wait until the player is in the world.
 */
final class DropService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModInfo.MOD_ID);

    /** The last load of each player, only when it looked odd. */
    private static final Map<UUID, LoadedPlayer> ODD_LOADS = new HashMap<>();
    /** See {@link SilentDrops.Found#writtenBack}. */
    private static final Set<String> WRITTEN_BACK = new HashSet<>();

    private DropService() {}

    /** The game loaded this player; {@code odd} is empty when nothing can be missing. */
    static void loaded(UUID id, Optional<LoadedPlayer> odd) {
        if (odd.isPresent()) {
            ODD_LOADS.put(id, odd.get());
        } else if (!ODD_LOADS.isEmpty()) {
            ODD_LOADS.remove(id);
        }
    }

    /** True when one of these keys belongs to a mod that is not installed and may be lost. */
    static boolean anyOfMissingMod(String idPrefix, Set<String> keys) {
        for (String key : keys) {
            if (!VanillaKeys.isKnown(key)
                    && SilentDrops.ofMissingMod(key, RescueService.bridge().mods())
                    && !WRITTEN_BACK.contains(idPrefix + key)) {
                return true;
            }
        }
        return false;
    }

    /** Adds what the game dropped from the data a rescue placed, whose files are already backed up. */
    static RescueResult addTo(GameJoin join, RescueResult result) {
        LoadedPlayer player = ODD_LOADS.remove(join.id());
        if (player == null || !player.inWorld()) {
            return result;
        }
        try {
            List<SilentDrops.Drop> drops = find(player);
            clearSlots(player, drops);
            return drops.isEmpty() ? result : result.with(asides(drops));
        } catch (RuntimeException | LinkageError e) {
            LOGGER.error(
                    "[{}] could not look for data the game dropped while loading {}", ModInfo.MOD_ID, join.name(), e);
            return result;
        }
    }

    /**
     * The player joined without a rescue. Sets aside what the game dropped, before any save of
     * the player; true when there was something.
     */
    static boolean finish(GameJoin join) {
        LoadedPlayer player = ODD_LOADS.isEmpty() ? null : ODD_LOADS.remove(join.id());
        if (player == null || !player.inWorld()) {
            return false;
        }
        try {
            List<SilentDrops.Drop> drops = find(player);
            return !drops.isEmpty() && setAside(join, player, drops);
        } catch (IOException | RuntimeException | LinkageError e) {
            LOGGER.error(
                    "[{}] could not set aside the data the game dropped while loading {}; it is lost at the next"
                            + " save, as without this mod",
                    ModInfo.MOD_ID,
                    join.name(),
                    e);
            return false;
        }
    }

    private static boolean setAside(GameJoin join, LoadedPlayer player, List<SilentDrops.Drop> drops)
            throws IOException {
        IncidentStore store = new IncidentStore(join.worldDirectory());
        Path folder = store.create(join.id(), LocalDateTime.now());
        List<String> originals = IncidentStore.backup(folder, join.source().backupFiles());
        RescueResult result = RescueResult.dropped(asides(drops));
        Incident incident = IncidentRecorder.record(
                RescueService.context(join, folder, originals), result, Optional.of(player.dataVersion()));
        clearSlots(player, drops);
        RestoreService.rescued(join, result, folder);
        LOGGER.warn(
                "[{}] {} joined, but the game could not load {} part(s) of the saved data; set aside. Report: {}",
                ModInfo.MOD_ID,
                join.name(),
                incident.entries().size(),
                folder.resolve("report.txt"));
        RescueService.saveAndPrune(join, store);
        RescueService.notify(join, incident, RescueService.shown(join, folder));
        RecurringService.rescued(join, result);
        return true;
    }

    private static List<SilentDrops.Drop> find(LoadedPlayer player) {
        SilentDrops.Found found = SilentDrops.find(
                player.data(),
                player.dataVersion(),
                player,
                RescueService.bridge().mods(),
                WRITTEN_BACK);
        WRITTEN_BACK.addAll(found.writtenBack());
        // A stack that something moved since the load exists elsewhere: setting its data aside
        // would make a second copy of it.
        return found.drops().stream()
                .filter(drop ->
                        !drop.inPart() || player.stillInSlot(drop.aside().unit()))
                .toList();
    }

    private static void clearSlots(LoadedPlayer player, List<SilentDrops.Drop> drops) {
        drops.stream()
                .filter(SilentDrops.Drop::inPart)
                .forEach(drop -> player.clearSlot(drop.aside().unit()));
    }

    private static List<RescueResult.SetAside> asides(List<SilentDrops.Drop> drops) {
        return drops.stream().map(SilentDrops.Drop::aside).toList();
    }
}
