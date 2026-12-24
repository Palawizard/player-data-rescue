package fr.palawi.playerdatarescue.core.drops;

import static org.junit.jupiter.api.Assertions.assertEquals;

import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import fr.palawi.playerdatarescue.core.nbt.NbtList;
import fr.palawi.playerdatarescue.core.nbt.NbtTag;
import fr.palawi.playerdatarescue.core.nbt.NbtValue;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The shapes are the ones the 1.21.1 and 26.3 item components save. */
class NestedItemsTest {
    private static NbtCompound stack(String id, int count) {
        return new NbtCompound().put("id", NbtValue.ofString(id)).put("count", NbtValue.ofInt(count));
    }

    private static NbtCompound with(NbtCompound stack, String component, NbtTag value) {
        return stack.put("components", new NbtCompound().put(component, value));
    }

    private static NbtList list(NbtTag... elements) {
        NbtList list = new NbtList(elements[0].type());
        for (NbtTag element : elements) {
            list.add(element);
        }
        return list;
    }

    private static NbtCompound box(NbtCompound... stacks) {
        NbtTag[] slots = new NbtTag[stacks.length];
        for (int i = 0; i < stacks.length; i++) {
            slots[i] = new NbtCompound().put("slot", NbtValue.ofInt(i)).put("item", stacks[i]);
        }
        return with(stack("minecraft:shulker_box", 1), "minecraft:container", list(slots));
    }

    @Test
    void aBundleInsideAShulkerBoxIsCountedWithItsContent() {
        NbtCompound bundle =
                with(stack("minecraft:bundle", 1), "minecraft:bundle_contents", list(stack("minecraft:diamond", 3)));

        assertEquals(
                Map.of("minecraft:bundle", 1, "minecraft:diamond", 5),
                NestedItems.counts(box(bundle, stack("minecraft:diamond", 2))));
    }

    @Test
    void aStackSavedWithoutItsCountIsOneItem() {
        NbtCompound single = new NbtCompound().put("id", NbtValue.ofString("minecraft:diamond"));

        assertEquals(Map.of("minecraft:diamond", 1), NestedItems.counts(box(single)));
        assertEquals(Set.of(), NestedItems.lost(box(single), box(stack("minecraft:diamond", 1))));
    }

    @Test
    void fewerOfTheSameItemIsALoss() {
        assertEquals(
                Set.of("minecraft:diamond"),
                NestedItems.lost(
                        box(stack("minecraft:diamond", 3), stack("minecraft:brick", 1), stack("minecraft:diamond", 2)),
                        box(stack("minecraft:diamond", 3), stack("minecraft:brick", 1))));
    }

    @Test
    void effectsAndEntitiesWithAnIdAreNotItems() {
        NbtCompound effect = new NbtCompound().put("id", NbtValue.ofString("minecraft:speed"));
        NbtCompound bee = new NbtCompound().put("id", NbtValue.ofString("minecraft:bee"));

        assertEquals(
                Map.of(),
                NestedItems.counts(with(
                        stack("minecraft:suspicious_stew", 1), "minecraft:suspicious_stew_effects", list(effect))));
        assertEquals(
                Map.of(),
                NestedItems.counts(with(
                        stack("minecraft:bee_nest", 1),
                        "minecraft:bees",
                        list(new NbtCompound().put("entity_data", bee)))));
    }

    @Test
    void aBagThatWritesTheSlotIntoEachStackIsCounted() {
        NbtCompound slotted = stack("minecraft:diamond", 3).put("Slot", NbtValue.ofByte((byte) 4));

        assertEquals(
                Map.of("minecraft:diamond", 3),
                NestedItems.counts(with(stack("bags:backpack", 1), "bags:content", list(slotted))));
    }

    @Test
    void aLostAttributeModifierIsNotAnItem() {
        NbtCompound modifier = new NbtCompound()
                .put("type", NbtValue.ofString("minecraft:armor"))
                .put("id", NbtValue.ofString("gone:bonus"))
                .put("amount", NbtValue.ofInt(1));

        assertEquals(
                Set.of(),
                NestedItems.lost(
                        with(stack("minecraft:diamond_sword", 1), "minecraft:attribute_modifiers", list(modifier)),
                        stack("minecraft:diamond_sword", 1)));
    }
}
