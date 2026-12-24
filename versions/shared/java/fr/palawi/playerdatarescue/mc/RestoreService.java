package fr.palawi.playerdatarescue.mc;

import fr.palawi.playerdatarescue.core.ModInfo;
import fr.palawi.playerdatarescue.core.incident.Incident;
import fr.palawi.playerdatarescue.core.incident.IncidentFiles;
import fr.palawi.playerdatarescue.core.incident.IncidentRecorder;
import fr.palawi.playerdatarescue.core.incident.IncidentStore;
import fr.palawi.playerdatarescue.core.incident.Outcome;
import fr.palawi.playerdatarescue.core.io.AtomicFiles;
import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import fr.palawi.playerdatarescue.core.nbt.Snbt;
import fr.palawi.playerdatarescue.core.rescue.RescueResult;
import fr.palawi.playerdatarescue.core.restore.RestoreJoin;
import fr.palawi.playerdatarescue.core.restore.RestorePending;
import fr.palawi.playerdatarescue.core.restore.RestoreQueue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The join side of a restore (SPEC.md section 7.1, ADR-PDR-013), around {@link RestoreJoin}: at
 * the start of a join, before the game reads the player's data, the entries an operator queued go
 * into that data; where the join ends decides each one. Called on the server thread.
 */
public final class RestoreService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModInfo.MOD_ID);

    /** Joins of this process with a restore record on disk, waiting for their result. */
    private static final Map<UUID, Active> ACTIVE = new HashMap<>();
    /**
     * Players with a queue or a restore record, per world (an integrated server can open several
     * worlds), read from disk at the first join into that world.
     */
    private static final Map<Path, Set<UUID>> WAITING = new HashMap<>();

    /**
     * A join with a restore record: the source it wrote the merged data to, if it did, the
     * incident it made, and what is neither in the world nor in that incident.
     */
    private static final class Active {
        final DataSource written;
        RescueResult rescue;
        Path incident;
        final List<RestoreJoin.Missing> missing = new ArrayList<>();
        String unknown;

        Active(DataSource written) {
            this.written = written;
        }
    }

    private RestoreService() {}

    /** A command queued entries for this player. */
    static void queued(Path world, UUID player) throws IOException {
        players(world).add(player);
    }

    /**
     * At the start of a join, before the game reads the data. {@code source} is only asked for
     * when this player has entries waiting, so a normal join does no IO here.
     */
    public static void beforeRead(
            UUID id, String name, Path world, String minecraftVersion, Supplier<DataSource> source) {
        long start = Timing.start();
        try {
            if (!RescueService.active()) {
                return;
            }
            // A join of this player that never reported its result: its record is settled from disk.
            ACTIVE.remove(id);
            if (!players(world).contains(id)) {
                return;
            }
            Path root = new IncidentStore(world).root();
            DataSource data = source.get();
            RestoreJoin.recover(root, id, sha(data));
            DataSource written = null;
            if (Files.isRegularFile(RestoreQueue.file(root, id))) {
                written = apply(id, name, world, minecraftVersion, data) ? data : null;
            }
            if (Files.isRegularFile(RestorePending.file(root, id))) {
                ACTIVE.put(id, new Active(written));
            }
            forgetIfDone(world, id);
        } catch (IOException | RuntimeException e) {
            LOGGER.error("[{}] the queued restore of {} failed; the player joins without it", ModInfo.MOD_ID, name, e);
        } finally {
            Timing.stop(id, start);
        }
    }

    /** Puts the queue into the data; true when merged data was written. */
    private static boolean apply(UUID id, String name, Path world, String minecraftVersion, DataSource source)
            throws IOException {
        Optional<NbtCompound> current = source.read();
        if (current.isEmpty()) {
            LOGGER.warn(
                    "[{}] {} has entries to restore, but no readable saved data to put them in; they stay queued",
                    ModInfo.MOD_ID,
                    name);
            return false;
        }
        Path root = new IncidentStore(world).root();
        IncidentRecorder.Context context = new IncidentRecorder.Context(
                id,
                name,
                root,
                Instant.now(),
                new Incident.Versions(
                        minecraftVersion,
                        RescueService.bridge().loaderName(),
                        RescueService.bridge().loaderVersion(),
                        RescueService.bridge().modVersion()),
                List.of());
        Optional<RestoreJoin.Prepared> prepared = RestoreJoin.prepare(
                root, context, current.get(), source.backupFiles(), sha(source), attachmentContainer());
        if (prepared.isEmpty()) {
            return false;
        }
        try {
            source.write(prepared.get().data());
        } catch (RuntimeException e) {
            try {
                RestoreJoin.abort(root, id);
            } catch (IOException | RuntimeException again) {
                // Without the record, the entries stay set aside in their incident: nothing reached the data.
                Files.deleteIfExists(RestorePending.file(root, id));
            }
            throw e;
        }
        LOGGER.warn(
                "[{}] restoring {} entr{} for {}; the data before is backed up in {}",
                ModInfo.MOD_ID,
                prepared.get().applied(),
                prepared.get().applied() == 1 ? "y" : "ies",
                name,
                prepared.get().backup());
        return true;
    }

    /**
     * The game placed the player itself. What it dropped from the data (T4) counts as set aside
     * by a rescue.
     */
    static void joined(GameJoin join) {
        Active active = ACTIVE.remove(join.id());
        if (active != null) {
            finish(join, inWorld(active));
        }
    }

    private static RestoreJoin.End inWorld(Active active) {
        RescueResult rescue = active.rescue;
        RestoreJoin.End end = rescue == null || active.incident == null
                ? RestoreJoin.End.joined()
                : RestoreJoin.End.rescued(
                        active.incident.getFileName().toString(),
                        rescue.outcome(),
                        rescue.aside().stream().map(RescueResult.SetAside::unit).toList());
        end = end.missing(active.missing);
        return active.unknown == null ? end : end.unknown(active.unknown);
    }

    /** The rescue of this join ran; where the join ends is decided once the rescue returns. */
    static void rescued(GameJoin join, RescueResult result, Path incident) {
        Active active = ACTIVE.get(join.id());
        if (active != null) {
            active.rescue = result;
            active.incident = incident;
        }
    }

    /**
     * The report of this join's rescue could not be written, so no restore can read that incident.
     * {@link #missing} takes what it would have held.
     */
    static void unrecorded(GameJoin join, RescueResult result) {
        Active active = ACTIVE.get(join.id());
        if (active == null) {
            return;
        }
        active.incident = null;
        if (result.outcome() != Outcome.RESCUED) {
            unknown(join, "it was set aside again, but that report could not be written (see the server log)");
        }
    }

    /** Neither the world nor an incident of this join is sure to hold these. */
    static void missing(GameJoin join, List<RestoreJoin.Missing> missing) {
        Active active = ACTIVE.get(join.id());
        if (active != null) {
            active.missing.addAll(missing);
        }
    }

    /** The player is in the world, but what the game loaded could not be checked. */
    static void unknown(GameJoin join, String reason) {
        Active active = ACTIVE.get(join.id());
        if (active != null) {
            active.unknown = reason;
        }
    }

    /**
     * The placement of this join failed, and the rescue, if any, has returned. When it placed the
     * player, its result decides each entry. Otherwise the data is put back as it was before the
     * restore (after the rescue put back what it read, the merged data), and the half-placed
     * player, loaded from the merged data, is removed without a save, so the entries are back in
     * their incident only.
     */
    static void afterPlacementFailure(GameJoin join, boolean rescued) {
        Active active = ACTIVE.remove(join.id());
        if (active == null) {
            return;
        }
        if (rescued) {
            finish(join, inWorld(active));
            return;
        }
        try {
            if (active.written != null) {
                join.discardHalfPlaced();
                active.written.restore();
            }
            String reason = active.incident == null
                    ? "the join failed; the data was put back as it was before the restore (see the server log)"
                    : "the join failed (incident " + active.incident.getFileName()
                            + "); the data was put back as it was before the restore";
            RestoreJoin.afterJoin(root(join), join.id(), RestoreJoin.End.notPlaced(reason));
        } catch (IOException | RuntimeException e) {
            // The record stays on disk: the next join settles it from what the player file holds.
            LOGGER.error(
                    "[{}] could not put back the data of {} as it was before the restore",
                    ModInfo.MOD_ID,
                    join.name(),
                    e);
        }
    }

    private static void finish(GameJoin join, RestoreJoin.End end) {
        try {
            RestoreJoin.Delivery delivery = RestoreJoin.afterJoin(root(join), join.id(), end);
            List<RestoreJoin.Drop> unread = new ArrayList<>();
            List<RestoreJoin.Drop> refused = new ArrayList<>();
            dropAtFeet(join, delivery.drops(), unread, refused);
            int restored = RestoreJoin.delivered(root(join), join.id(), delivery, unread, refused);
            if (restored > 0) {
                join.tellRestored(restored);
            }
            if (restored + delivery.setAsideAgain() > 0) {
                LOGGER.warn(
                        "[{}] {} joined with {} restored entr{}, {} set aside again",
                        ModInfo.MOD_ID,
                        join.name(),
                        restored,
                        restored == 1 ? "y" : "ies",
                        delivery.setAsideAgain());
            }
            forgetIfDone(join.worldDirectory(), join.id());
        } catch (IOException | RuntimeException e) {
            LOGGER.error("[{}] could not record the restore of {}", ModInfo.MOD_ID, join.name(), e);
        }
    }

    /** Fills {@code unread} with the stacks the game could not read, {@code refused} with those another mod stopped. */
    private static void dropAtFeet(
            GameJoin join,
            List<RestoreJoin.Drop> drops,
            List<RestoreJoin.Drop> unread,
            List<RestoreJoin.Drop> refused) {
        int dropped = 0;
        for (RestoreJoin.Drop drop : drops) {
            switch (join.dropAtFeet(drop.loose().stack(), drop.loose().dataVersion())) {
                case DROPPED -> dropped++;
                case UNREAD -> {
                    unread.add(drop);
                    LOGGER.error(
                            "[{}] the game could not read a restored stack of {}, so it was not dropped and is kept: {}",
                            ModInfo.MOD_ID,
                            join.name(),
                            Snbt.write(drop.loose().stack()));
                }
                case REFUSED -> {
                    refused.add(drop);
                    LOGGER.warn(
                            "[{}] a restored stack of {} had no free slot, and another mod stopped or replaced its drop;"
                                    + " check that the player got it: {}",
                            ModInfo.MOD_ID,
                            join.name(),
                            Snbt.write(drop.loose().stack()));
                }
            }
        }
        if (dropped > 0) {
            LOGGER.warn(
                    "[{}] {} had no free slot for {} restored stack(s); dropped at their feet",
                    ModInfo.MOD_ID,
                    join.name(),
                    dropped);
        }
    }

    private static void forgetIfDone(Path world, UUID id) throws IOException {
        Path root = new IncidentStore(world).root();
        if (!Files.isRegularFile(RestoreQueue.file(root, id)) && !Files.isRegularFile(RestorePending.file(root, id))) {
            players(world).remove(id);
        }
    }

    /** The SHA-256 of the file the game reads this player from, as it is on disk now. */
    private static String sha(DataSource source) throws IOException {
        Path file = source.backupFiles().get(0);
        return Files.isRegularFile(file) ? AtomicFiles.sha256(Files.readAllBytes(file)) : "absent";
    }

    private static Path root(GameJoin join) {
        return new IncidentStore(join.worldDirectory()).root();
    }

    private static Set<UUID> players(Path world) throws IOException {
        Path key = world.toAbsolutePath().normalize();
        Set<UUID> players = WAITING.get(key);
        if (players == null) {
            players = new HashSet<>();
            Path root = new IncidentStore(world).root();
            for (UUID player : IncidentFiles.players(root)) {
                if (Files.isRegularFile(RestoreQueue.file(root, player))
                        || Files.isRegularFile(RestorePending.file(root, player))) {
                    players.add(player);
                }
            }
            WAITING.put(key, players);
        }
        return players;
    }

    private static String attachmentContainer() {
        return switch (RescueService.bridge().loaderName()) {
            case "neoforge" -> "neoforge:attachments";
            case "fabric" -> "fabric:attachments";
            default -> "ForgeCaps";
        };
    }
}
