package fr.palawi.playerdatarescue.core.incident;

import static org.junit.jupiter.api.Assertions.assertEquals;

import fr.palawi.playerdatarescue.core.Fixtures;
import fr.palawi.playerdatarescue.core.data.PlayerData;
import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.drops.DroppedException;
import fr.palawi.playerdatarescue.core.nbt.NbtIo;
import fr.palawi.playerdatarescue.core.nbt.NbtValue;
import fr.palawi.playerdatarescue.core.rescue.RescueResult;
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
}
