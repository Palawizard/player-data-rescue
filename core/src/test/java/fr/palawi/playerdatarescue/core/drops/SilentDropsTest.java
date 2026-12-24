package fr.palawi.playerdatarescue.core.drops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fr.palawi.playerdatarescue.core.Fixtures;
import fr.palawi.playerdatarescue.core.attribution.Confidence;
import fr.palawi.playerdatarescue.core.attribution.ModResolver;
import fr.palawi.playerdatarescue.core.attribution.Suspect;
import fr.palawi.playerdatarescue.core.data.PlayerData;
import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.incident.Outcome;
import fr.palawi.playerdatarescue.core.incident.Trigger;
import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import fr.palawi.playerdatarescue.core.nbt.NbtValue;
import fr.palawi.playerdatarescue.core.rescue.RescueResult;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Real player files, with a probe that answers as a game where only {@code minecraft} ids exist. */
class SilentDropsTest {
    private static final int DATA_VERSION = 3955;
    private static final String REMOVED_ITEM = "pdrtest_removed:brass_ingot";
    private static final Suspect REMOVED_MOD = new Suspect("pdrtest_removed", Suspect.NOT_INSTALLED, Confidence.HIGH);

    private static ModResolver installed(String... mods) {
        return new ModResolver() {
            @Override
            public Optional<String> modOfClass(String className) {
                return Optional.empty();
            }

            @Override
            public Optional<String> mixinOwner(StackTraceElement frame) {
                return Optional.empty();
            }

            @Override
            public boolean isInstalled(String modId) {
                return Set.of(mods).contains(modId);
            }
        };
    }

    private static final class Game implements DropProbe {
        final Map<String, Stack> stacks = new HashMap<>();
        final Map<String, Throwable> attachments = new HashMap<>();
        NbtCompound saved = new NbtCompound();
        int saves;

        @Override
        public Stack stack(Unit unit) {
            return stacks.getOrDefault(unit.id(), Stack.KEPT);
        }

        @Override
        public boolean itemExists(String id) {
            return id.startsWith("minecraft:");
        }

        @Override
        public Optional<String> effectProblem(NbtCompound effect) {
            return effect.string("id").filter(id -> !itemExists(id)).map(id -> "unknown effect " + id);
        }

        @Override
        public boolean entityTypeExists(String id) {
            return itemExists(id);
        }

        @Override
        public Optional<Throwable> attachmentFailure(String key) {
            return Optional.ofNullable(attachments.get(key));
        }

        @Override
        public NbtCompound saved() {
            saves++;
            return saved;
        }
    }

    private static List<SilentDrops.Drop> drops(NbtCompound data, Game game, String... mods) {
        return SilentDrops.find(data, DATA_VERSION, game, installed(mods), Set.of())
                .drops();
    }

    private static List<String> ids(List<SilentDrops.Drop> drops) {
        return drops.stream().map(drop -> drop.aside().unit().id()).toList();
    }

    @Test
    void anItemOfARemovedModIsFoundWithItsModAsSuspect() throws Exception {
        for (String file : List.of("1.20.1-fabric/S1Bot.dat", "1.21.1-fabric/S1Bot.dat")) {
            Game game = new Game();
            game.stacks.put("inv.17", new DropProbe.Stack(DropProbe.Fate.DROPPED, "unknown item"));

            List<SilentDrops.Drop> drops = drops(Fixtures.read(file), game, "pdrtest");

            assertEquals(List.of("inv.17"), ids(drops), file);
            assertEquals(List.of(REMOVED_MOD), drops.get(0).aside().suspects(), file);
            assertEquals(Optional.of(DATA_VERSION), drops.get(0).aside().dataVersion(), file);
            assertEquals("unknown item", drops.get(0).aside().failure().getMessage(), file);
        }
    }

    @Test
    void aStackThatKeepsItsContentIsLeftAloneWhateverElseItLost() throws Exception {
        Game game = new Game();
        game.stacks.put("inv.17", new DropProbe.Stack(DropProbe.Fate.KEPT_IN_PART, "unknown enchantment"));

        assertEquals(List.of(), ids(drops(Fixtures.read("1.21.1-fabric/S1Bot.dat"), game, "pdrtest")));
    }

    @Test
    void aContainerThatLostAnItemIsSetAsideWholeWithWhatItStillHolds() throws Exception {
        NbtCompound data = Fixtures.read("1.21.1-fabric/S17Bot.dat");
        Game game = new Game();
        game.stacks.put("inv.17", new DropProbe.Stack(DropProbe.Fate.KEPT_IN_PART, "unknown item"));

        List<SilentDrops.Drop> drops = drops(data, game, "pdrtest");

        assertEquals(List.of("inv.17", "key.pdrtest_removed:energy"), ids(drops));
        assertTrue(drops.get(0).inPart());
        assertEquals(List.of(REMOVED_MOD), drops.get(0).aside().suspects());
        assertEquals(
                "the game lost " + REMOVED_ITEM + " inside this stack: unknown item",
                drops.get(0).aside().failure().getMessage());
        assertEquals(Set.of(REMOVED_ITEM, "minecraft:diamond"), Set.copyOf(NestedItems.ids((NbtCompound)
                drops.get(0).aside().unit().payload())));
        assertEquals(List.of(REMOVED_MOD), drops.get(1).aside().suspects());
    }

    @Test
    void aSlotOutsideTheOnesOfTheGameIsLeftToTheModThatAddedIt() throws Exception {
        NbtCompound data = Fixtures.read("1.21.1-fabric/S1Bot.dat");
        ((NbtCompound) data.list("Inventory").orElseThrow().get(0)).put("Slot", NbtValue.ofByte((byte) 60));
        Game game = new Game();
        game.stacks.put("inv.60", new DropProbe.Stack(DropProbe.Fate.DROPPED, "unknown item"));

        assertEquals(List.of(), ids(drops(data, game, "pdrtest")));
    }

    @Test
    void anUnknownEffectAndAnUnknownVehicleAreFound() throws Exception {
        List<SilentDrops.Drop> effect = drops(Fixtures.read("1.21.1-fabric/S3Bot.dat"), new Game(), "pdrtest");
        List<SilentDrops.Drop> vehicle = drops(Fixtures.read("1.21.1-forge/S4Bot.dat"), new Game(), "pdrtest");

        assertEquals(List.of("effect.pdrtest_removed:poison_cloud"), ids(effect));
        assertEquals(List.of(REMOVED_MOD), effect.get(0).aside().suspects());
        assertEquals(List.of("vehicle"), ids(vehicle));
        assertEquals(
                "unknown entity type pdrtest_removed:cart",
                vehicle.get(0).aside().failure().getMessage());
    }

    @Test
    void anAttachmentTheLoaderSkippedKeepsItsOwnFailure() throws Exception {
        Game game = new Game();
        Throwable failure = new IllegalStateException("reader failed");
        game.attachments.put("pdrtest:broken", failure);

        List<SilentDrops.Drop> drops = drops(Fixtures.read("1.21.1-neoforge/S2Bot.dat"), game, "pdrtest");

        assertEquals(List.of("attachment.pdrtest:broken"), ids(drops));
        assertSame(failure, drops.get(0).aside().failure());
        assertEquals(Suspect.DATA_FAILED, drops.get(0).aside().suspects().get(0).reason());
    }

    @Test
    void aKeyOfAMissingModIsFoundOnlyWhenTheGameDoesNotWriteItBack() throws Exception {
        for (Map.Entry<String, String> file : Map.of(
                        "1.20.1-forge/S2Bot.dat", "attachment.pdrtest:broken",
                        "1.20.1-fabric/S2Bot.dat", "key.pdrtest:broken")
                .entrySet()) {
            NbtCompound data = Fixtures.read(file.getKey());
            Game lost = new Game();
            Game read = new Game();
            read.saved = data;

            SilentDrops.Found kept = SilentDrops.find(data, DATA_VERSION, read, installed(), Set.of());

            assertEquals(List.of(file.getValue()), ids(drops(data, lost)));
            assertEquals(List.of(), ids(kept.drops()));
            assertEquals(Set.of(file.getValue()), kept.writtenBack());
        }
    }

    @Test
    void aKeyKnownToBeWrittenBackIsNotCheckedAgain() throws Exception {
        Game game = new Game();

        SilentDrops.Found found = SilentDrops.find(
                Fixtures.read("1.20.1-fabric/S2Bot.dat"),
                DATA_VERSION,
                game,
                installed(),
                Set.of("key.pdrtest:broken"));

        assertEquals(List.of(), ids(found.drops()));
        assertEquals(0, game.saves);
    }

    @Test
    void dataTheGameReadsWholeHasNoDrop() throws Exception {
        for (String file : List.of(
                "1.20.1-forge/S12Bot.dat",
                "1.21.1-forge/S12Bot.dat",
                "1.21.1-neoforge/S12Bot.dat",
                "26.3-forge/S12Bot.dat",
                "26.3-neoforge/S12Bot.dat")) {
            Game game = new Game();
            assertEquals(List.of(), ids(drops(Fixtures.read(file), game, "pdrtest")), file);
            assertEquals(0, game.saves, file);
        }
    }

    @Test
    void dropsJoinTheResultOfARescueAndNameTheirMods() throws Exception {
        List<RescueResult.SetAside> drops =
                drops(Fixtures.read("1.21.1-fabric/S3Bot.dat"), new Game(), "pdrtest").stream()
                        .map(SilentDrops.Drop::aside)
                        .toList();
        Unit broken = PlayerData.of(Fixtures.read("1.20.1-fabric/S2Bot.dat")).units().stream()
                .filter(unit -> unit.id().equals("key.pdrtest:broken"))
                .findFirst()
                .orElseThrow();
        Suspect pdrtest = new Suspect("pdrtest", Suspect.DATA_FAILED, Confidence.HIGH);
        RescueResult rescue = new RescueResult(
                Trigger.T1,
                Outcome.RESCUED,
                List.of(new RescueResult.SetAside(broken, new IllegalStateException(), List.of(pdrtest))),
                List.of(),
                List.of(pdrtest),
                new IllegalStateException(),
                2);

        RescueResult merged = rescue.with(drops);
        RescueResult alone = RescueResult.dropped(drops);

        assertEquals(Trigger.T1, merged.trigger());
        assertEquals(2, merged.aside().size());
        assertEquals(List.of(pdrtest, REMOVED_MOD), merged.suspects());
        assertEquals(Trigger.T4, alone.trigger());
        assertEquals(Outcome.RESCUED, alone.outcome());
        assertEquals(List.of(REMOVED_MOD), alone.suspects());
        assertTrue(alone.lastFailure() == null);
    }
}
