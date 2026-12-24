package fr.palawi.playerdatarescue.core.restore;

import static fr.palawi.playerdatarescue.core.restore.RestoreBench.PLAYER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.incident.EntryStatus;
import fr.palawi.playerdatarescue.core.incident.Outcome;
import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import fr.palawi.playerdatarescue.core.nbt.NbtIo;
import fr.palawi.playerdatarescue.core.nbt.NbtList;
import fr.palawi.playerdatarescue.core.nbt.NbtTag;
import fr.palawi.playerdatarescue.core.nbt.NbtValue;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The join side of a restore (SPEC.md section 7.1) on S1Bot's set-aside slot 17 ({@link
 * RestoreBench}). Every way a join can end must leave the 12 bricks restorable in one place
 * only, so that no sequence of commands and joins brings them back twice.
 */
class RestoreJoinTest {
    @TempDir
    Path world;

    private RestoreBench bench;
    private String incident;

    @BeforeEach
    void rescueSlot17() throws Exception {
        bench = new RestoreBench(world);
        incident = bench.rescueSlot17();
    }

    private static RestoreJoin.Missing missing(Unit unit, String why) {
        return new RestoreJoin.Missing(unit, false, why);
    }

    private static RestorePending.Loose loose(String id) {
        return new RestorePending.Loose(new NbtCompound().put("id", NbtValue.ofString(id)), Optional.of(3465));
    }

    private static NbtCompound brick(int slot) {
        return new NbtCompound()
                .put("Slot", NbtValue.ofByte((byte) slot))
                .put("id", NbtValue.ofString("minecraft:brick"));
    }

    /** A record of a restore that put {@code placed} into the data and has {@code drops} left. */
    private void pending(List<Placed> placed, RestorePending.Loose... drops) throws Exception {
        RestoreQueue.Item entry = new RestoreQueue.Item(incident, "inv.17");
        new RestorePending(
                        "20261124-130000",
                        "sha",
                        List.of(new RestorePending.Item(entry, placed, List.of(drops))),
                        List.of())
                .write(bench.root, PLAYER);
    }

    private List<RestorePending.Loose> carry() throws Exception {
        return RestorePending.read(bench.root, PLAYER)
                .map(RestorePending::carry)
                .orElse(List.of());
    }

    @Test
    void theJoinPutsTheStackBackOnceAndMarksItRestored() throws Exception {
        Restorer.queue(bench.root, PLAYER, incident, "all");

        RestoreJoin.Prepared prepared = bench.beforeRead().orElseThrow();
        bench.end(RestoreJoin.End.joined());

        assertEquals(1, bench.restoredStacks().size());
        assertEquals(
                17, bench.restoredStacks().get(0).number("Slot").orElseThrow().intValue());
        assertEquals(EntryStatus.RESTORED, bench.status(incident));
        assertFalse(Files.exists(RestoreQueue.file(bench.root, PLAYER)));
        assertFalse(Files.exists(RestorePending.file(bench.root, PLAYER)));
        // The file as it was before the restore is kept in the backup incident.
        assertTrue(Files.isRegularFile(prepared.backup().resolve("original").resolve(PLAYER + ".dat")));
    }

    @Test
    void aJoinThatFailsPutsTheDataBackAndTheEntryCanBeQueuedAgain() throws Exception {
        byte[] before = Files.readAllBytes(bench.playerFile);
        Restorer.queue(bench.root, PLAYER, incident, "all");
        bench.beforeRead();

        // The game side puts the data back as it was, then reports the failed join.
        Files.write(bench.playerFile, before);
        bench.end(RestoreJoin.End.notPlaced("the join failed"));

        assertEquals(EntryStatus.RESTORE_FAILED, bench.status(incident));
        assertEquals(0, bench.restoredStacks().size());
        assertEquals(
                List.of("inv.17"),
                Restorer.queue(bench.root, PLAYER, incident, "all").queued());
        bench.join();
        assertEquals(1, bench.restoredStacks().size());
        assertEquals(EntryStatus.RESTORED, bench.status(incident));
    }

    @Test
    void aStackTheRescueSetsAsideAgainIsRestoredFromTheNewIncidentOnly() throws Exception {
        Restorer.queue(bench.root, PLAYER, incident, "all");
        bench.beforeRead();
        NbtCompound placed = bench.restoredStacks().get(0);

        bench.end(RestoreJoin.End.rescued("20261125-090000", Outcome.RESCUED, List.of(RestoreBench.stackUnit(placed))));

        assertEquals(EntryStatus.SET_ASIDE_AGAIN, bench.status(incident));
        assertTrue(bench.entry(incident).statusReason().orElseThrow().contains("20261125-090000"));
        Restorer.Queued again = Restorer.queue(bench.root, PLAYER, incident, "all");
        assertTrue(again.queued().isEmpty());
        assertTrue(again.notRestorable().get("inv.17").contains("restore it from there"));
    }

    @Test
    void aMinimalProfileSetsEveryRestoredEntryAsideAgain() throws Exception {
        Restorer.queue(bench.root, PLAYER, incident, "all");
        bench.beforeRead();
        NbtTag inventory = NbtIo.read(bench.playerFile).get("Inventory");

        bench.end(RestoreJoin.End.rescued(
                "20261125-090000",
                Outcome.MINIMAL_PROFILE,
                List.of(RestoreBench.unit("section.Inventory", inventory))));

        assertEquals(EntryStatus.SET_ASIDE_AGAIN, bench.status(incident));
    }

    @Test
    void aRescueOfAnotherStackLeavesTheRestoredOneRestored() throws Exception {
        NbtCompound data = NbtIo.read(bench.playerFile);
        NbtCompound stone = new NbtCompound()
                .put("Slot", NbtValue.ofByte((byte) 3))
                .put("id", NbtValue.ofString("minecraft:stone"))
                .put("Count", NbtValue.ofByte((byte) 1));
        data.list("Inventory").orElseThrow().add(stone);
        bench.write(data);
        Restorer.queue(bench.root, PLAYER, incident, "all");
        bench.beforeRead();

        bench.end(RestoreJoin.End.rescued("20261125-090000", Outcome.RESCUED, List.of(RestoreBench.stackUnit(stone))));

        assertEquals(EntryStatus.RESTORED, bench.status(incident));
    }

    @Test
    void twoIncidentsWithTheSameEntryAreDecidedApart() throws Exception {
        String second = bench.rescueSlot17();
        Restorer.queue(bench.root, PLAYER, incident, "all");
        Restorer.queue(bench.root, PLAYER, second, "all");
        bench.beforeRead();
        List<NbtCompound> stacks = bench.restoredStacks();
        assertEquals(2, stacks.size());
        // The first incident's stack takes slot 17; the second one goes to the first free slot.
        NbtCompound secondStack = stacks.stream()
                .filter(s -> s.number("Slot").orElseThrow().intValue() != 17)
                .findFirst()
                .orElseThrow();

        bench.end(RestoreJoin.End.rescued(
                "20261125-090000", Outcome.RESCUED, List.of(RestoreBench.stackUnit(secondStack))));

        assertEquals(EntryStatus.RESTORED, bench.status(incident));
        assertEquals(EntryStatus.SET_ASIDE_AGAIN, bench.status(second));
    }

    @Test
    void aJoinThatNeverWroteTheDataQueuesTheEntriesAgain() throws Exception {
        Restorer.queue(bench.root, PLAYER, incident, "all");
        // The record is written, then the server stops before the merged data is.
        RestoreJoin.prepare(
                bench.root,
                bench.context(world, List.of()),
                NbtIo.read(bench.playerFile),
                List.of(bench.playerFile),
                bench.sha(),
                "ForgeCaps");

        bench.join();

        assertEquals(1, bench.restoredStacks().size());
        assertEquals(EntryStatus.RESTORED, bench.status(incident));
    }

    @Test
    void aJoinThatWroteTheDataButNeverEndedCountsAsRestored() throws Exception {
        Restorer.queue(bench.root, PLAYER, incident, "all");
        // The merged data is written, then the client leaves before the placement.
        bench.beforeRead();

        bench.join();

        assertEquals(1, bench.restoredStacks().size());
        assertEquals(EntryStatus.RESTORED, bench.status(incident));
        assertTrue(Restorer.queue(bench.root, PLAYER, incident, "all").queued().isEmpty());
        assertFalse(Files.exists(RestorePending.file(bench.root, PLAYER)));
    }

    @Test
    void aStackWithNoFreeSlotIsDroppedOnce() throws Exception {
        bench.fillInventory();
        Restorer.queue(bench.root, PLAYER, incident, "all");

        List<NbtCompound> drops = bench.join();
        List<NbtCompound> later = bench.join();

        assertEquals(1, drops.size());
        assertEquals(Optional.of(RestoreBench.ITEM), drops.get(0).string("id"));
        assertTrue(later.isEmpty());
        assertEquals(EntryStatus.RESTORED, bench.status(incident));
    }

    @Test
    void aStackTheGameCannotReadIsNotLostWhenThereIsNoFreeSlot() throws Exception {
        bench.fillInventory();
        Restorer.queue(bench.root, PLAYER, incident, "all");
        bench.beforeRead();

        bench.end(RestoreJoin.End.joined(), false);

        assertEquals(EntryStatus.RESTORE_FAILED, bench.status(incident));
        assertEquals(0, bench.restored);
        assertFalse(Files.exists(RestorePending.file(bench.root, PLAYER)));
        // The mod is back: the next restore gives the stack once.
        Restorer.queue(bench.root, PLAYER, incident, "all");
        assertEquals(1, bench.join().size());
        assertEquals(1, bench.restored);
        assertEquals(EntryStatus.RESTORED, bench.status(incident));
    }

    @Test
    void anUnreadStackOfAnEntrySettledEarlierIsTriedAgainAtTheNextJoin() throws Exception {
        bench.fillInventory();
        Restorer.queue(bench.root, PLAYER, incident, "all");
        bench.beforeRead();
        // The server stops before the drop: the entry is settled, its stack is still to drop.
        RestoreJoin.afterJoin(bench.root, PLAYER, RestoreJoin.End.joined());

        assertEquals(1, bench.end(RestoreJoin.End.joined(), false).size());
        assertEquals(1, bench.end(RestoreJoin.End.joined(), true).size());
        assertEquals(0, bench.end(RestoreJoin.End.joined(), true).size());
    }

    @Test
    void aStackLostAgainWithNoIncidentToHoldItCanBeQueuedAgain() throws Exception {
        Restorer.queue(bench.root, PLAYER, incident, "all");
        bench.beforeRead();
        NbtCompound placed = bench.restoredStacks().get(0);

        bench.end(
                RestoreJoin.End.joined().missing(List.of(missing(RestoreBench.stackUnit(placed), "the disk is full"))));

        assertEquals(EntryStatus.RESTORE_FAILED, bench.status(incident));
        assertEquals("the disk is full", bench.entry(incident).statusReason().orElseThrow());
        assertEquals(
                List.of("inv.17"),
                Restorer.queue(bench.root, PLAYER, incident, "all").queued());
    }

    @Test
    void nothingIsCalledRestoredWhenTheLoadCouldNotBeChecked() throws Exception {
        Restorer.queue(bench.root, PLAYER, incident, "all");
        bench.beforeRead();

        bench.end(RestoreJoin.End.joined().unknown("not checked"));

        assertEquals(EntryStatus.RESTORE_FAILED, bench.status(incident));
        assertEquals(0, bench.restored);
    }

    @Test
    void anEntryTheIncidentHoldsIsNotRestorableTwiceWhenOthersAreUnknown() throws Exception {
        Restorer.queue(bench.root, PLAYER, incident, "all");
        bench.beforeRead();
        NbtCompound placed = bench.restoredStacks().get(0);

        bench.end(RestoreJoin.End.rescued("20261125-090000", Outcome.RESCUED, List.of(RestoreBench.stackUnit(placed)))
                .unknown("not checked"));

        assertEquals(EntryStatus.SET_ASIDE_AGAIN, bench.status(incident));
    }

    @Test
    void theStacksToDropKeepTheVersionOfTheDataTheyCameFrom() throws Exception {
        bench.fillInventory();
        Restorer.queue(bench.root, PLAYER, incident, "all");
        bench.beforeRead();

        List<RestoreJoin.Drop> drops = RestoreJoin.afterJoin(bench.root, PLAYER, RestoreJoin.End.joined())
                .drops();

        assertEquals(1, drops.size());
        assertEquals(Optional.of(3465), drops.get(0).loose().dataVersion());
        assertEquals(
                List.of(drops.get(0).loose()),
                RestorePending.read(bench.root, PLAYER).orElseThrow().carry());
    }

    @Test
    void aRecordOfVersion010WithBareStacksIsRead() throws Exception {
        NbtCompound bare = new NbtCompound().put("id", NbtValue.ofString("minecraft:brick"));
        NbtCompound record = new NbtCompound()
                .put("backup", NbtValue.ofString("20261207-120000"))
                .put("originalSha", NbtValue.ofString("absent"))
                .put("carry", new NbtList(NbtTag.COMPOUND));
        record.list("carry").orElseThrow().add(bare);
        Files.write(RestorePending.file(bench.root, PLAYER), NbtIo.write(record, true));

        assertEquals(
                List.of(new RestorePending.Loose(bare, Optional.empty())),
                RestorePending.read(bench.root, PLAYER).orElseThrow().carry());
    }

    @Test
    void aStackWithNoFreeSlotSurvivesAJoinThatNeverEnded() throws Exception {
        bench.fillInventory();
        Restorer.queue(bench.root, PLAYER, incident, "all");
        bench.beforeRead();

        List<NbtCompound> drops = bench.join();

        assertEquals(1, drops.size());
        assertEquals(EntryStatus.RESTORED, bench.status(incident));
    }

    @Test
    void anEntryThatCannotGoBackMakesNoBackup() throws Exception {
        Restorer.queue(bench.root, PLAYER, incident, "all");
        Path payload = bench.root
                .resolve(PLAYER.toString())
                .resolve(incident)
                .resolve(bench.entry(incident).payload().orElseThrow());
        Files.delete(payload);

        assertTrue(bench.beforeRead().isEmpty());

        assertEquals(EntryStatus.RESTORE_FAILED, bench.status(incident));
        assertEquals(1, bench.incidents());
        assertFalse(Files.exists(RestoreQueue.file(bench.root, PLAYER)));
        assertFalse(Files.exists(RestorePending.file(bench.root, PLAYER)));
    }

    @Test
    void anEntryOfWhichOnlyAPartIsLostIsNotRestorableTwice() throws Exception {
        pending(List.of(new Placed("inv.3", brick(3)), new Placed("inv.4", brick(4))));

        bench.end(RestoreJoin.End.joined()
                .missing(List.of(missing(RestoreBench.stackUnit(brick(4)), "the disk is full"))));

        assertEquals(EntryStatus.RESTORED, bench.status(incident));
        assertEquals(1, bench.restored);
        assertEquals(
                "part of it may be missing: the disk is full",
                bench.entry(incident).statusReason().orElseThrow());
        assertTrue(Restorer.queue(bench.root, PLAYER, incident, "all").queued().isEmpty());
    }

    @Test
    void aContainerThatStayedWithoutOneOfItsItemsIsNotRestorableTwice() throws Exception {
        Restorer.queue(bench.root, PLAYER, incident, "all");
        bench.beforeRead();
        Unit placed = RestoreBench.stackUnit(bench.restoredStacks().get(0));

        bench.end(RestoreJoin.End.joined().missing(List.of(new RestoreJoin.Missing(placed, true, "the disk is full"))));

        assertEquals(EntryStatus.RESTORED, bench.status(incident));
        assertTrue(Restorer.queue(bench.root, PLAYER, incident, "all").queued().isEmpty());
    }

    @Test
    void whatIsMissingAddsUp() throws Exception {
        pending(List.of(new Placed("inv.3", brick(3)), new Placed("inv.4", brick(4))));

        bench.end(RestoreJoin.End.joined()
                .missing(List.of(missing(RestoreBench.stackUnit(brick(3)), "not checked")))
                .missing(List.of(missing(RestoreBench.stackUnit(brick(4)), "the disk is full"))));

        assertEquals(EntryStatus.RESTORE_FAILED, bench.status(incident));
        assertEquals(
                "not checked; the disk is full",
                bench.entry(incident).statusReason().orElseThrow());
    }

    @Test
    void aLostEntryDoesNotDropItsOtherStacks() throws Exception {
        pending(List.of(new Placed("inv.3", brick(3))), loose("minecraft:stone"));

        List<NbtCompound> drops = bench.end(RestoreJoin.End.joined()
                .missing(List.of(missing(RestoreBench.stackUnit(brick(3)), "the disk is full"))));

        assertEquals(List.of(), drops);
        assertEquals(List.of(), carry());
        assertEquals(EntryStatus.RESTORE_FAILED, bench.status(incident));
    }

    @Test
    void anEntryIsRecognizedByItsSlotWhenTheGameUpdatedTheStack() throws Exception {
        pending(List.of(new Placed("inv.103", brick(103))));
        NbtCompound updated = new NbtCompound()
                .put("id", NbtValue.ofString("minecraft:brick"))
                .put("count", NbtValue.ofInt(1));

        bench.end(RestoreJoin.End.rescued(
                "20261125-090000", Outcome.RESCUED, List.of(RestoreBench.unit("equip.head", updated))));

        assertEquals(EntryStatus.SET_ASIDE_AGAIN, bench.status(incident));
    }

    @Test
    void anEntryTheIncidentHoldsStaysThereWhenAnotherIsLost() throws Exception {
        pending(List.of(new Placed("inv.3", brick(3))));

        bench.end(RestoreJoin.End.rescued("20261125-090000", Outcome.RESCUED, List.of(RestoreBench.stackUnit(brick(3))))
                .missing(List.of(missing(RestoreBench.stackUnit(brick(4)), "the disk is full"))));

        assertEquals(EntryStatus.SET_ASIDE_AGAIN, bench.status(incident));
        assertEquals(
                "it was set aside again in incident 20261125-090000",
                bench.entry(incident).statusReason().orElseThrow());
    }

    @Test
    void anEntryOfWhichTheGameReadsOneStackStaysRestoredAndKeepsTheOther() throws Exception {
        for (List<Placed> placed : List.of(List.<Placed>of(), List.of(new Placed("inv.3", brick(3))))) {
            pending(placed, loose("minecraft:brick"), loose("removed:x"));
            RestoreJoin.Delivery delivery = RestoreJoin.afterJoin(bench.root, PLAYER, RestoreJoin.End.joined());

            int restored = RestoreJoin.delivered(
                    bench.root, PLAYER, delivery, List.of(delivery.drops().get(1)), List.of());

            assertEquals(1, restored);
            assertEquals(EntryStatus.RESTORED, bench.status(incident));
            assertEquals(List.of(loose("removed:x").of(new RestoreQueue.Item(incident, "inv.17"))), carry());
        }
    }

    @Test
    void anEntryPartlyInTheDataStaysRestoredWhenTheGameReadsNoneOfItsDrops() throws Exception {
        pending(List.of(new Placed("inv.3", brick(3))), loose("removed:x"));
        RestoreJoin.Delivery delivery = RestoreJoin.afterJoin(bench.root, PLAYER, RestoreJoin.End.joined());

        assertEquals(1, RestoreJoin.delivered(bench.root, PLAYER, delivery, delivery.drops(), List.of()));

        assertEquals(EntryStatus.RESTORED, bench.status(incident));
        assertEquals(List.of(loose("removed:x").of(new RestoreQueue.Item(incident, "inv.17"))), carry());
    }

    @Test
    void aRecordWithoutUnitIdsIsMatchedByItsTags() throws Exception {
        pending(List.of(new Placed(Optional.empty(), brick(3))));
        assertEquals(
                List.of(new Placed(Optional.empty(), brick(3))),
                RestorePending.read(bench.root, PLAYER)
                        .orElseThrow()
                        .items()
                        .get(0)
                        .placed());

        bench.end(
                RestoreJoin.End.rescued("20261125-090000", Outcome.RESCUED, List.of(RestoreBench.stackUnit(brick(3)))));

        assertEquals(EntryStatus.SET_ASIDE_AGAIN, bench.status(incident));
    }

    @Test
    void aMinimalProfileHoldsAnEntryWhateverItsIncidentLists() throws Exception {
        pending(List.of(new Placed("inv.3", brick(3))));

        bench.end(RestoreJoin.End.rescued("20261125-090000", Outcome.MINIMAL_PROFILE, List.of())
                .missing(List.of()));

        assertEquals(EntryStatus.SET_ASIDE_AGAIN, bench.status(incident));
    }

    @Test
    void anEntryWithOneStackSetAsideAgainIsNotRestorableWhenTheOthersAreUnknown() throws Exception {
        pending(List.of(new Placed("inv.3", brick(3)), new Placed("inv.4", brick(4))));

        bench.end(RestoreJoin.End.rescued("20261125-090000", Outcome.RESCUED, List.of(RestoreBench.stackUnit(brick(4))))
                .unknown("not checked"));

        assertEquals(EntryStatus.SET_ASIDE_AGAIN, bench.status(incident));
    }

    @Test
    void aDropAnotherModStoppedIsNotTriedAgainAndTheStatusSaysToLook() throws Exception {
        Restorer.queue(bench.root, PLAYER, incident, "all");
        bench.fillInventory();
        bench.beforeRead();

        bench.endWithRefusedDrops();

        assertEquals(EntryStatus.RESTORED, bench.status(incident));
        assertTrue(bench.entry(incident).statusReason().orElseThrow().contains("check that the player got it"));
        assertEquals(0, bench.restored);
        assertEquals(List.of(), carry());
    }

    /** The entry has another part in the data, so the drop does not decide its status. */
    @Test
    void aStoppedDropIsAddedToTheStatusOfAnEntryPartlyInTheData() throws Exception {
        pending(List.of(new Placed("inv.3", brick(3))), loose("minecraft:brick"));

        bench.endWithRefusedDrops();

        assertEquals(EntryStatus.RESTORED, bench.status(incident));
        assertEquals(1, bench.restored);
        assertTrue(bench.entry(incident).statusReason().orElseThrow().contains("check that the player got it"));
    }

    @Test
    void aStoppedDropOfAnEntryAnEarlierJoinSettledIsAddedToItsStatus() throws Exception {
        pending(List.of(new Placed("inv.3", brick(3))), loose("minecraft:brick"));
        RestoreJoin.recover(bench.root, PLAYER, "the data was written since");

        bench.endWithRefusedDrops();

        assertEquals(EntryStatus.RESTORED, bench.status(incident));
        assertTrue(bench.entry(incident).statusReason().orElseThrow().contains("check that the player got it"));
        assertEquals(List.of(), carry());
    }

    @Test
    void aStoppedDropLeavesAnEntrySetAsideAgainInItsNewIncident() throws Exception {
        pending(List.of(new Placed("inv.3", brick(3))), loose("minecraft:brick"));
        RestoreJoin.Delivery delivery = RestoreJoin.afterJoin(
                bench.root,
                PLAYER,
                RestoreJoin.End.rescued("20261125-090000", Outcome.RESCUED, List.of(RestoreBench.stackUnit(brick(3)))));

        RestoreJoin.delivered(bench.root, PLAYER, delivery, List.of(), delivery.drops());

        assertEquals(EntryStatus.SET_ASIDE_AGAIN, bench.status(incident));
        String reason = bench.entry(incident).statusReason().orElseThrow();
        assertTrue(reason.contains("set aside again in incident 20261125-090000"), reason);
        assertTrue(reason.contains("check that the player got it"), reason);
    }
}
