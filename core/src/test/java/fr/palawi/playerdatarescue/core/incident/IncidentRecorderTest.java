package fr.palawi.playerdatarescue.core.incident;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fr.palawi.playerdatarescue.core.Fixtures;
import fr.palawi.playerdatarescue.core.data.PlayerData;
import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.drops.DroppedException;
import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import fr.palawi.playerdatarescue.core.nbt.NbtIo;
import fr.palawi.playerdatarescue.core.nbt.NbtList;
import fr.palawi.playerdatarescue.core.nbt.NbtTag;
import fr.palawi.playerdatarescue.core.nbt.NbtValue;
import fr.palawi.playerdatarescue.core.rescue.RescueResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The expected texts come from the fixture notes (fixtures/README.md), not from the code. */
class IncidentRecorderTest {
    private static Unit find(List<Unit> units, String id) {
        return units.stream()
                .filter(unit -> unit.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "no unit " + id + " in " + units.stream().map(Unit::id).toList()));
    }

    @Test
    void anItemIsDescribedBySlotCountAndId() throws Exception {
        // S1Bot got 12 bricks in slot 17, renamed to pdrtest_removed:brass_ingot.
        List<Unit> units =
                PlayerData.of(Fixtures.read("1.21.1-fabric/S1Bot.dat")).units();

        assertEquals(
                "Inventory slot 17: 12 x pdrtest_removed:brass_ingot",
                IncidentRecorder.describe(find(units, "inv.17")));
    }

    @Test
    void aWholeInventoryIsDescribedByItsStackCount() throws Exception {
        // A new player whose only items are the 12 bricks given through RCON, in one stack.
        List<Unit> sections = PlayerData.wholeSections(Fixtures.read("1.21.1-fabric/S1Bot.dat"));

        assertEquals("Whole inventory: 1 stack", IncidentRecorder.describe(find(sections, "section.Inventory")));
    }

    @Test
    void wholeEffectsAreDescribedByTheirCount() throws Exception {
        // S3Bot got one effect, speed, renamed to pdrtest_removed:poison_cloud.
        List<Unit> sections = PlayerData.wholeSections(Fixtures.read("1.21.1-fabric/S3Bot.dat"));

        assertEquals("All effects: 1 effect", IncidentRecorder.describe(find(sections, "section.active_effects")));
    }

    @Test
    void aDroppedPartKeepsTheDataVersionItWasReadAt(@TempDir Path world) throws Exception {
        Unit item = find(PlayerData.of(Fixtures.read("1.21.1-fabric/S1Bot.dat")).units(), "inv.17");
        UUID player = UUID.fromString("422e1f9b-773c-337f-ba88-76d471030d8a");
        Path folder = new IncidentStore(world).create(player, LocalDateTime.of(2026, 12, 24, 18, 0));
        RescueResult result = RescueResult.dropped(List.of(
                new RescueResult.SetAside(item, new DroppedException("unknown item"), List.of(), Optional.of(4790))));

        IncidentRecorder.record(
                new IncidentRecorder.Context(
                        player,
                        "S1Bot",
                        folder,
                        Instant.parse("2026-12-24T17:00:00Z"),
                        new Incident.Versions("26.3", "fabric", "0.20.1", "0.2.0"),
                        List.of()),
                result,
                Optional.of(3955));

        assertEquals(
                NbtValue.ofInt(4790),
                NbtIo.read(folder.resolve("quarantine/inv.17.nbt")).get("DataVersion"));
    }

    @Test
    void aStackTooLargeToKeepIsNamedAndItsReportDoesNotAdviseARestore(@TempDir Path world) throws Exception {
        Unit box = find(PlayerData.of(Fixtures.read("1.21.1-fabric/S17Bot.dat")).units(), "inv.17");
        Unit head =
                find(PlayerData.of(Fixtures.read("1.21.1-fabric/S17Bot.dat")).units(), "inv.103");
        ((NbtCompound) box.payload()).put("padding", padding());
        UUID player = UUID.fromString("422e1f9b-773c-337f-ba88-76d471030d8a");
        Path folder = new IncidentStore(world).create(player, LocalDateTime.of(2026, 12, 24, 18, 0));

        Incident incident = IncidentRecorder.record(
                new IncidentRecorder.Context(
                        player,
                        "S17Bot",
                        folder,
                        Instant.parse("2026-12-24T17:00:00Z"),
                        new Incident.Versions("1.21.1", "fabric", "0.20.1", "0.2.0"),
                        List.of()),
                RescueResult.dropped(
                        List.of(new RescueResult.SetAside(box, new DroppedException("unknown item"), List.of()))),
                Optional.of(3955));

        assertTrue(incident.tooLarge(box));
        assertFalse(incident.tooLarge(head));
        String report = Files.readString(folder.resolve("report.txt"));
        assertTrue(report.contains("the player may still have a part of it"), report);
        assertTrue(report.contains("this is too large for /pdrescue restore"), report);
        assertFalse(report.contains("then run /pdrescue restore"), report);
    }

    private static NbtList padding() {
        NbtList list = new NbtList(NbtTag.STRING);
        for (int i = 0; i < 40; i++) {
            list.add(NbtValue.ofString("x".repeat(60_000)));
        }
        return list;
    }
}
