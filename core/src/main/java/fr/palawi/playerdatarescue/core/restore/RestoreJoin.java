package fr.palawi.playerdatarescue.core.restore;

import fr.palawi.playerdatarescue.core.attribution.Suspect;
import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.incident.EntryStatus;
import fr.palawi.playerdatarescue.core.incident.IncidentFiles;
import fr.palawi.playerdatarescue.core.incident.IncidentRecorder;
import fr.palawi.playerdatarescue.core.incident.IncidentStore;
import fr.palawi.playerdatarescue.core.incident.Outcome;
import fr.palawi.playerdatarescue.core.incident.QuarantineEntry;
import fr.palawi.playerdatarescue.core.incident.Trigger;
import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import fr.palawi.playerdatarescue.core.nbt.Snbt;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The join side of a restore (SPEC.md section 7.1, ADR-PDR-013). Before the game reads the data,
 * {@link #prepare} backs up the source files, records the entries on their way in ({@link
 * RestorePending}) and returns the merged data to write. After the join, {@link #afterJoin}
 * decides each entry from where the join ended. A join that never reports its result is settled
 * by {@link #recover} at the next one. At every step an entry's payload is restorable in one place
 * only: its own incident, or the data of the player (or the incident of a rescue that took it).
 */
public final class RestoreJoin {
    private RestoreJoin() {}

    /** The merged data to write where the game reads, before the read. */
    public record Prepared(NbtCompound data, int applied, int replaced, Path backup) {}

    /**
     * A stack to drop at the player's feet.
     *
     * @param entry the entry it belongs to when this drop decides its status; null when another part
     *     of that entry is in the data, or when an earlier join settled it
     */
    public record Drop(RestoreQueue.Item entry, RestorePending.Loose loose) {}

    /** What the join left to do: stacks to drop at the player's feet, and what to tell the player. */
    public record Delivery(List<Drop> drops, int restored, int setAsideAgain) {
        static final Delivery NOTHING = new Delivery(List.of(), 0, 0);
    }

    /**
     * Something the game loaded from the data that is neither in the world nor in the incident of
     * the join.
     *
     * @param inPart true when the rest of it is in the world
     */
    public record Missing(Unit unit, boolean inPart, String why) {}

    /**
     * How the join ended.
     *
     * @param placed true when the player is in the world
     * @param incident the incident of this join; null when it made none
     * @param everything true when that incident holds the data of every entry
     * @param setAside what that incident holds
     * @param missing what nothing holds any more
     * @param failure why the player is not in the world, or why nothing says which of the entries
     *     outside the incident are in the world; null when both are known
     */
    public record End(
            boolean placed,
            String incident,
            boolean everything,
            List<Unit> setAside,
            List<Missing> missing,
            String failure) {
        public static End joined() {
            return new End(true, null, false, List.of(), List.of(), null);
        }

        public static End rescued(String incident, Outcome outcome, List<Unit> setAside) {
            return new End(true, incident, outcome != Outcome.RESCUED, List.copyOf(setAside), List.of(), null);
        }

        /** The player did not get in, and the data was put back as it was before the restore. */
        public static End notPlaced(String why) {
            return new End(false, null, false, List.of(), List.of(), why);
        }

        /** Adds to what is already missing. */
        public End missing(List<Missing> more) {
            List<Missing> all = new ArrayList<>(missing);
            all.addAll(more);
            return new End(placed, incident, everything, setAside, List.copyOf(all), failure);
        }

        public End unknown(String why) {
            return new End(placed, incident, everything, setAside, missing, why);
        }

        private boolean setAside(RestorePending.Item item) {
            return incident != null
                    && (everything
                            || item.placed().stream()
                                    .anyMatch(tag -> setAside.stream().anyMatch(tag::isIn)));
        }

        private Optional<Missing> missing(Placed tag) {
            return missing.stream().filter(one -> tag.isIn(one.unit())).findFirst();
        }
    }

    /**
     * Settles entries a past join put into the data without reporting its result (the server
     * stopped, or the client left between the read and the placement). If the player file is still
     * the one from before the restore, the data was never written and the entries are queued
     * again; otherwise the data holds them, so they are restored. Call it before {@link #prepare}.
     */
    public static void recover(Path root, UUID player, String currentSha) throws IOException {
        Optional<RestorePending> pending = RestorePending.read(root, player);
        if (pending.isEmpty() || pending.get().items().isEmpty()) {
            return;
        }
        if (currentSha.equals(pending.get().originalSha())) {
            abort(root, player);
            return;
        }
        List<RestorePending.Loose> carry = new ArrayList<>(pending.get().carry());
        for (RestorePending.Item item : pending.get().items()) {
            Restorer.mark(root, player, item.entry(), EntryStatus.RESTORED, null);
            item.drops().forEach(loose -> carry.add(loose.of(item.entry())));
        }
        pending.get().settled(carry).write(root, player);
    }

    /** The merged data could not be written: the entries in it go back to the queue. */
    public static void abort(Path root, UUID player) throws IOException {
        Optional<RestorePending> pending = RestorePending.read(root, player);
        if (pending.isEmpty() || pending.get().items().isEmpty()) {
            return;
        }
        RestoreQueue.add(
                root,
                player,
                pending.get().items().stream().map(RestorePending.Item::entry).toList());
        keptInTheData(
                root, player, pending.get().backup(), "the restore never reached the data, so this value stayed there");
        pending.get().settled(pending.get().carry()).write(root, player);
    }

    /**
     * Puts the queued entries into {@code current}. The source files are backed up first into a
     * new incident, which also keeps the values the restore replaced; without that backup nothing
     * changes. Entries that cannot go back are marked {@code restore_failed} at once. Returns empty
     * when no entry goes into the data.
     *
     * @param currentSha the SHA-256 of the player file as it is now, before the merged data
     */
    public static Optional<Prepared> prepare(
            Path root,
            IncidentRecorder.Context context,
            NbtCompound current,
            List<Path> sourceFiles,
            String currentSha,
            String attachmentContainer)
            throws IOException {
        UUID player = context.playerId();
        List<RestoreQueue.Item> queue = RestoreQueue.read(root, player);
        if (queue.isEmpty()) {
            return Optional.empty();
        }
        Map<String, RestoreQueue.Item> byKey = new LinkedHashMap<>();
        List<RestoreMerge.Piece> pieces = new ArrayList<>();
        Map<RestoreQueue.Item, String> failed = new LinkedHashMap<>();
        for (RestoreQueue.Item item : queue) {
            Optional<IncidentFiles.Entry> entry = entry(root, player, item);
            if (entry.isPresent() && !entry.get().status().restorable()) {
                continue;
            }
            Path folder = root.resolve(player.toString()).resolve(item.incident());
            Optional<RestoreMerge.Piece> piece =
                    entry.isPresent() ? IncidentFiles.piece(folder, entry.get()) : Optional.empty();
            if (piece.isEmpty()) {
                failed.put(item, "its payload file is missing");
                continue;
            }
            String key = item.incident() + "/" + item.entry();
            byKey.put(key, item);
            pieces.add(new RestoreMerge.Piece(
                    key, item.entry(), piece.get().data(), piece.get().dataVersion()));
        }
        RestoreMerge.Result merged = RestoreMerge.apply(current, pieces, attachmentContainer);
        merged.refused().forEach((key, reason) -> failed.put(byKey.get(key), reason));
        for (Map.Entry<RestoreQueue.Item, String> e : failed.entrySet()) {
            Restorer.mark(root, player, e.getKey(), EntryStatus.RESTORE_FAILED, e.getValue());
        }
        if (merged.applied().isEmpty()) {
            RestoreQueue.remove(root, player, queue);
            return Optional.empty();
        }

        Path backup = new IncidentStore(root.getParent()).create(player, LocalDateTime.now());
        List<String> originals = IncidentStore.backup(backup, sourceFiles);
        List<RestoreQueue.Item> applied =
                merged.applied().stream().map(byKey::get).toList();
        recordBackup(context.withFolder(backup, originals), merged, applied, current);

        Optional<Integer> dataVersion = current.number("DataVersion").map(Number::intValue);
        List<RestorePending.Item> items = new ArrayList<>();
        for (String key : merged.applied()) {
            List<RestorePending.Loose> drops = merged.drops().get(key).stream()
                    .map(stack -> new RestorePending.Loose(stack, dataVersion))
                    .toList();
            items.add(new RestorePending.Item(byKey.get(key), merged.placed().get(key), drops));
        }
        List<RestorePending.Loose> carry =
                RestorePending.read(root, player).map(RestorePending::carry).orElse(List.of());
        // Out of the queue first: if the record cannot be written, the entries are still set aside
        // in their incident, and only the queue line is lost.
        RestoreQueue.remove(root, player, queue);
        new RestorePending(backup.getFileName().toString(), currentSha, items, carry).write(root, player);
        return Optional.of(
                new Prepared(merged.data(), applied.size(), merged.replaced().size(), backup));
    }

    /**
     * Decides each entry of the join from where it ended, and returns what is left to drop. Call
     * {@link #delivered} once the drops are in the world.
     *
     * <ul>
     *   <li>In the world with the whole data: every entry is restored.
     *   <li>In the world after something was set aside: an entry whose tags were, or every entry
     *       when the player did not join with the salvaged data, is {@code set_aside_again}, since
     *       the incident of this join now holds it; the others are restored.
     *   <li>In the world, but nothing of an entry is, or nothing says where it is: {@code
     *       restore_failed}, since only its own incident is sure to hold it.
     *   <li>In the world without a part of an entry: {@code restored}, with a reason that names what
     *       is missing. Restoring it again would give the other part twice.
     *   <li>Not in the world: the caller has put the data back as it was, so every entry is {@code
     *       restore_failed} and can be queued again.
     * </ul>
     *
     * Stacks with no free slot are never part of the data, so they are dropped whenever the
     * player gets in.
     */
    public static Delivery afterJoin(Path root, UUID player, End end) throws IOException {
        Optional<RestorePending> pending = RestorePending.read(root, player);
        if (pending.isEmpty()) {
            return Delivery.NOTHING;
        }
        RestorePending p = pending.get();
        if (!end.placed()) {
            for (RestorePending.Item item : p.items()) {
                Restorer.mark(root, player, item.entry(), EntryStatus.RESTORE_FAILED, end.failure());
            }
            if (!p.items().isEmpty()) {
                keptInTheData(
                        root, player, p.backup(), "the data was put back as it was, so this value is there again");
            }
            p.settled(p.carry()).write(root, player);
            return Delivery.NOTHING;
        }
        List<Drop> drops = new ArrayList<>();
        p.carry().forEach(loose -> drops.add(new Drop(null, loose)));
        int restored = 0;
        int again = 0;
        for (RestorePending.Item item : p.items()) {
            boolean inData = !item.placed().isEmpty();
            boolean aside = inData && end.setAside(item);
            List<Missing> missing = item.placed().stream()
                    .flatMap(tag -> end.missing(tag).stream())
                    .toList();
            if (inData && !aside) {
                String failure = end.failure();
                if (failure == null
                        && missing.size() == item.placed().size()
                        && missing.stream().noneMatch(Missing::inPart)) {
                    failure = reasons(missing);
                }
                if (failure != null) {
                    // The whole entry can be queued again, so its stacks with no free slot do not drop now.
                    Restorer.mark(root, player, item.entry(), EntryStatus.RESTORE_FAILED, failure);
                    continue;
                }
            }
            item.drops().forEach(loose -> drops.add(new Drop(inData ? null : item.entry(), loose.of(item.entry()))));
            String partly = missing.isEmpty() ? null : "part of it may be missing: " + reasons(missing);
            if (aside) {
                String reason = "it was set aside again in incident " + end.incident();
                Restorer.mark(
                        root,
                        player,
                        item.entry(),
                        EntryStatus.SET_ASIDE_AGAIN,
                        partly == null ? reason : reason + ", and " + partly);
                again++;
            } else {
                Restorer.mark(root, player, item.entry(), EntryStatus.RESTORED, partly);
                restored++;
            }
        }
        p.settled(drops.stream().map(Drop::loose).toList()).write(root, player);
        return new Delivery(drops, restored, again);
    }

    /**
     * The drops of {@code delivery} are in the world, except {@code unread}, which the game could
     * not read. An entry whose stacks are all unread is {@code restore_failed}: its incident still
     * holds them. Any other unread stack stays in the record, and the next join tries it again.
     * Another mod stopped or replaced the drops in {@code refused}: they are not tried again, since
     * that mod may have given the stack itself, and the status of the entry says to look.
     * Returns how many entries did come back.
     */
    public static int delivered(Path root, UUID player, Delivery delivery, List<Drop> unread, List<Drop> refused)
            throws IOException {
        List<RestorePending.Loose> left = new ArrayList<>();
        Set<RestoreQueue.Item> failed = new LinkedHashSet<>();
        for (Drop drop : unread) {
            if (drop.entry() != null && count(unread, drop.entry()) == count(delivery.drops(), drop.entry())) {
                failed.add(drop.entry());
            } else {
                left.add(drop.loose());
            }
        }
        for (RestoreQueue.Item entry : failed) {
            Restorer.mark(
                    root,
                    player,
                    entry,
                    EntryStatus.RESTORE_FAILED,
                    "the game could not read it, so it was not dropped");
        }
        Set<RestoreQueue.Item> unsure = refused.stream()
                .flatMap(drop -> drop.loose().entry().stream())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        for (RestoreQueue.Item entry : unsure) {
            Restorer.note(
                    root,
                    player,
                    entry,
                    "another mod stopped or replaced a drop of it at the player's feet; check that the player got it");
        }
        long notGiven = refused.stream()
                .map(Drop::entry)
                .filter(Objects::nonNull)
                .distinct()
                .filter(entry -> count(unread, entry) + count(refused, entry) == count(delivery.drops(), entry))
                .count();
        Optional<RestorePending> pending = RestorePending.read(root, player);
        if (pending.isPresent() && pending.get().items().isEmpty()) {
            pending.get().settled(left).write(root, player);
        }
        return delivery.restored() - failed.size() - (int) notGiven;
    }

    private static long count(List<Drop> drops, RestoreQueue.Item entry) {
        return drops.stream().filter(drop -> entry.equals(drop.entry())).count();
    }

    /**
     * The values the backup incident kept as replaced are in the player's data after all: they
     * must not be restorable from the backup too.
     */
    private static void keptInTheData(Path root, UUID player, String backup, String reason) throws IOException {
        if (!Restorer.isIncidentName(backup)) {
            return;
        }
        Path folder = root.resolve(player.toString()).resolve(backup);
        if (!Files.isRegularFile(folder.resolve("report.json"))) {
            return;
        }
        Map<String, EntryStatus> statuses = new LinkedHashMap<>();
        Map<String, String> reasons = new LinkedHashMap<>();
        for (IncidentFiles.Entry entry : IncidentFiles.read(folder).entries()) {
            statuses.put(entry.id(), EntryStatus.RESTORED);
            reasons.put(entry.id(), reason);
        }
        IncidentFiles.setStatus(folder, statuses, reasons);
    }

    private static String reasons(List<Missing> missing) {
        return missing.stream().map(Missing::why).distinct().collect(Collectors.joining("; "));
    }

    private static Optional<IncidentFiles.Entry> entry(Path root, UUID player, RestoreQueue.Item item)
            throws IOException {
        if (!Restorer.isIncidentName(item.incident())) {
            return Optional.empty();
        }
        Path folder = root.resolve(player.toString()).resolve(item.incident());
        if (!Files.isRegularFile(folder.resolve("report.json"))) {
            return Optional.empty();
        }
        return IncidentFiles.read(folder).entries().stream()
                .filter(e -> e.id().equals(item.entry()))
                .findFirst();
    }

    /** The backup incident: the source files as they were, and what the restore replaced. */
    private static void recordBackup(
            IncidentRecorder.Context context,
            RestoreMerge.Result merged,
            List<RestoreQueue.Item> applied,
            NbtCompound current)
            throws IOException {
        List<QuarantineEntry> entries = new ArrayList<>();
        List<String> payloadNames = new ArrayList<>();
        Optional<Integer> dataVersion = current.number("DataVersion").map(Number::intValue);
        String from = String.join(
                ", ",
                applied.stream().map(RestoreQueue.Item::incident).distinct().toList());
        for (RestoreMerge.Replaced replaced : merged.replaced()) {
            Optional<String> payload = IncidentStore.writePayload(
                    context.folder(), replaced.id(), replaced.payload(), dataVersion, payloadNames);
            entries.add(new QuarantineEntry(
                    replaced.id(),
                    replaced.section(),
                    replaced.slot(),
                    "Replaced by the restore from " + from + ": " + replaced.id(),
                    payload.isPresent() ? Snbt.write(replaced.payload()) : "",
                    null,
                    List.<Suspect>of(),
                    EntryStatus.QUARANTINED,
                    payload,
                    payload.isEmpty()));
        }
        IncidentRecorder.recordBackup(context, Trigger.RESTORE, Outcome.RESTORE_BACKUP, entries);
    }
}
