package fr.palawi.playerdatarescue.core.drops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import fr.palawi.playerdatarescue.core.nbt.NbtList;
import fr.palawi.playerdatarescue.core.nbt.NbtTag;
import fr.palawi.playerdatarescue.core.nbt.NbtValue;
import fr.palawi.playerdatarescue.core.rescue.RescueResult;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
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
        final Set<String> moved = new HashSet<>();
        final Set<String> failing = new HashSet<>();
        /** A key the test mod writes back under a name of its own. */
        NbtCompound saved = new NbtCompound().put("pdrtest_alias:kept", NbtValue.ofInt(1));

        int saves;

        @Override
        public Stack stack(Unit unit) {
            if (failing.contains(unit.id())) {
                throw new IllegalStateException("a mod's decoder failed");
            }
            return stacks.getOrDefault(unit.id(), Stack.KEPT);
        }

        @Override
        public boolean stillInSlot(Unit unit) {
            return !moved.contains(unit.id());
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
            game.stacks.put("inv.17", DropProbe.Stack.dropped("unknown item"));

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
        game.stacks.put("inv.17", DropProbe.Stack.keptInPart("unknown enchantment", Optional.empty()));

        assertEquals(List.of(), ids(drops(Fixtures.read("1.21.1-fabric/S1Bot.dat"), game, "pdrtest")));
    }

    @Test
    void aContainerThatLostAnItemIsSetAsideWholeWithWhatItStillHolds() throws Exception {
        NbtCompound data = Fixtures.read("1.21.1-fabric/S17Bot.dat");
        NbtCompound kept = boxWithout(data, REMOVED_ITEM);
        Game game = new Game();
        game.stacks.put("inv.17", DropProbe.Stack.keptInPart("unknown item", Optional.of(kept)));

        List<SilentDrops.Drop> drops = drops(data, game, "pdrtest");

        assertEquals(List.of("inv.17", "attachment.pdrtest_removed:energy", "key.pdrtest_removed:energy"), ids(drops));
        assertTrue(drops.get(0).inPart());
        assertEquals(List.of(REMOVED_MOD), drops.get(0).aside().suspects());
        assertEquals(
                "the game lost " + REMOVED_ITEM + " inside this stack: unknown item",
                drops.get(0).aside().failure().getMessage());
        assertEquals(
                Set.of(REMOVED_ITEM, "minecraft:diamond"),
                NestedItems.counts((NbtCompound) drops.get(0).aside().unit().payload())
                        .keySet());
        assertEquals(List.of(REMOVED_MOD), drops.get(1).aside().suspects());
    }

    @Test
    void aContainerIsAlsoSetAsideWhenItLostAnItemTheGameKnows() throws Exception {
        NbtCompound data = Fixtures.read("1.21.1-fabric/S17Bot.dat");
        Game game = new Game();
        game.stacks.put(
                "inv.17",
                DropProbe.Stack.keptInPart("bad components", Optional.of(boxWithout(data, "minecraft:diamond"))));

        List<SilentDrops.Drop> drops = drops(data, game, "pdrtest", "pdrtest_removed");

        assertEquals(List.of("inv.17"), ids(drops));
        assertEquals(
                "the game lost minecraft:diamond inside this stack: bad components",
                drops.get(0).aside().failure().getMessage());
    }

    @Test
    void aContainerThatKeptEveryItemStaysInItsSlot() throws Exception {
        NbtCompound data = Fixtures.read("1.21.1-fabric/S17Bot.dat");
        Game game = new Game();
        game.stacks.put("inv.17", DropProbe.Stack.keptInPart("unknown enchantment", Optional.of(box(data))));

        assertEquals(List.of(), ids(drops(data, game, "pdrtest", "pdrtest_removed")));
    }

    @Test
    void aContainerThatMovedSinceTheLoadIsReportedButNotSetAside() throws Exception {
        NbtCompound data = Fixtures.read("1.21.1-fabric/S17Bot.dat");
        Game game = new Game();
        game.stacks.put(
                "inv.17", DropProbe.Stack.keptInPart("unknown item", Optional.of(boxWithout(data, REMOVED_ITEM))));
        game.moved.add("inv.17");

        SilentDrops.Found found =
                SilentDrops.find(data, DATA_VERSION, game, installed("pdrtest", "pdrtest_removed"), Set.of());

        assertEquals(List.of(), ids(found.drops()));
        assertEquals(List.of("inv.17"), ids(found.moved()));
    }

    @Test
    void aUnitWhoseCheckFailsDoesNotHideTheOthers() throws Exception {
        Game game = new Game();
        game.failing.add("inv.17");

        SilentDrops.Found found = SilentDrops.find(
                Fixtures.read("1.21.1-fabric/S17Bot.dat"), DATA_VERSION, game, installed("pdrtest"), Set.of());

        assertEquals(
                List.of("inv.17"),
                found.unchecked().keySet().stream().map(Unit::id).toList());
        assertEquals(List.of("attachment.pdrtest_removed:energy", "key.pdrtest_removed:energy"), ids(found.drops()));
    }

    /** The shulker box of S17Bot, as saved in slot 17. */
    private static NbtCompound box(NbtCompound data) {
        return data.list("Inventory").orElseThrow().elements().stream()
                .map(NbtCompound.class::cast)
                .filter(stack -> stack.number("Slot").orElseThrow().intValue() == 17)
                .findFirst()
                .orElseThrow()
                .copy();
    }

    private static NbtCompound boxWithout(NbtCompound data, String item) {
        NbtCompound box = box(data);
        NbtList content = box.compound("components")
                .flatMap(components -> components.list("minecraft:container"))
                .orElseThrow();
        for (int i = content.size() - 1; i >= 0; i--) {
            NbtCompound nested = ((NbtCompound) content.get(i)).compound("item").orElseThrow();
            if (nested.string("id").equals(Optional.of(item))) {
                content.remove(i);
            }
        }
        return box;
    }

    @Test
    void onlyTheSlotsOfTheGameAreChecked() throws Exception {
        for (int slot : new int[] {0, 35, 100, 103, 150}) {
            assertEquals(List.of("inv." + slot), droppedFrom("Inventory", "inv.", slot));
        }
        for (int slot : new int[] {36, 60, 99, 104, 149, 151}) {
            assertEquals(List.of(), droppedFrom("Inventory", "inv.", slot), "slot " + slot);
        }
        assertEquals(List.of("ender.26"), droppedFrom("EnderItems", "ender.", 26));
        assertEquals(List.of(), droppedFrom("EnderItems", "ender.", 27));
    }

    /** The drops when S1Bot's first stack sits in this slot, and the game drops it. */
    private static List<String> droppedFrom(String container, String prefix, int slot) throws Exception {
        NbtCompound data = Fixtures.read("1.21.1-fabric/S1Bot.dat");
        NbtList inventory = data.list("Inventory").orElseThrow();
        ((NbtCompound) inventory.get(0)).put("Slot", NbtValue.ofByte((byte) slot));
        data.remove("Inventory");
        data.put(container, inventory);
        Game game = new Game();
        game.stacks.put(prefix + slot, DropProbe.Stack.dropped("unknown item"));
        return ids(drops(data, game, "pdrtest"));
    }

    @Test
    void anAttachmentOfARemovedFabricModIsFound() throws Exception {
        NbtCompound data = Fixtures.read("1.21.1-fabric/S1Bot.dat");
        data.put(
                "fabric:attachments",
                new NbtCompound()
                        .put("pdrtest_removed:energy", NbtValue.ofInt(5))
                        .put("pdrtest:broken", NbtValue.ofInt(5)));

        assertEquals(List.of("attachment.pdrtest_removed:energy"), ids(drops(data, new Game(), "pdrtest")));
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

    @Test
    void aContainerTheGameCannotSaveIsJudgedByTheItemsItHeld() throws Exception {
        Game game = new Game();
        game.stacks.put("inv.17", DropProbe.Stack.keptInPart("unknown item", Optional.empty()));

        List<SilentDrops.Drop> drops =
                drops(Fixtures.read("1.21.1-fabric/S17Bot.dat"), game, "pdrtest", "pdrtest_removed");

        assertEquals(List.of("inv.17"), ids(drops));
    }

    @Test
    void aLostStackIsSetAsideWithoutTouchingWhatTookItsSlot() throws Exception {
        Game game = new Game();
        game.stacks.put("inv.17", DropProbe.Stack.dropped("unknown item"));
        game.moved.add("inv.17");

        List<SilentDrops.Drop> drops = drops(Fixtures.read("1.21.1-fabric/S1Bot.dat"), game, "pdrtest");

        assertEquals(List.of("inv.17"), ids(drops));
        assertFalse(drops.get(0).inPart());
    }

    @Test
    void aSlotSavedAsEmptyIsNotALoss() throws Exception {
        for (Map.Entry<String, NbtValue> empty : Map.of(
                        "id", NbtValue.ofString("minecraft:air"), "count", NbtValue.ofInt(0))
                .entrySet()) {
            NbtCompound data = Fixtures.read("1.21.1-fabric/S1Bot.dat");
            for (NbtTag stack : data.list("Inventory").orElseThrow().elements()) {
                ((NbtCompound) stack).put(empty.getKey(), empty.getValue());
            }
            Game game = new Game();
            game.stacks.put("inv.17", DropProbe.Stack.dropped("empty"));

            assertEquals(List.of(), ids(drops(data, game, "pdrtest")), empty.getKey());
        }
    }

    @Test
    void anEffectAndAVehicleTheGameKnowsAreNotLosses() throws Exception {
        NbtCompound data = Fixtures.read("1.21.1-forge/S4Bot.dat");
        data.compound("RootVehicle")
                .flatMap(vehicle -> vehicle.compound("Entity"))
                .orElseThrow()
                .put("id", NbtValue.ofString("minecraft:minecart"));
        NbtList effects = new NbtList(NbtTag.COMPOUND);
        effects.add(new NbtCompound().put("id", NbtValue.ofString("minecraft:speed")));
        data.put("active_effects", effects);

        assertEquals(List.of(), ids(drops(data, new Game(), "pdrtest")));
    }

    @Test
    void aFailedSaveLeavesEveryKeyUnchecked() throws Exception {
        NbtCompound data = Fixtures.read("1.21.1-fabric/S1Bot.dat");
        data.put("gone:a", NbtValue.ofInt(1)).put("gone:b", NbtValue.ofInt(1));
        Game game = new Game();
        game.saved = null;

        SilentDrops.Found found = SilentDrops.find(data, DATA_VERSION, game, installed("pdrtest"), Set.of());

        assertEquals(List.of(), ids(found.drops()));
        assertEquals(
                Set.of("key.gone:a", "key.gone:b"),
                found.unchecked().keySet().stream().map(Unit::id).collect(Collectors.toSet()));
    }
}
