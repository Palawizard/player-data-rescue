package fr.palawi.playerdatarescue.core.drops;

import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import fr.palawi.playerdatarescue.core.nbt.NbtList;
import fr.palawi.playerdatarescue.core.nbt.NbtTag;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** The items a saved stack holds in its components (1.20.5 and later), at any depth. */
final class NestedItems {
    /** {@code count} is left out of a single item on 26.3 (ItemStackTemplate), so an id alone is a stack too. A mod may write the slot into the stack. */
    private static final Set<String> STACK_KEYS = Set.of("id", "count", "components", "Slot", "slot");
    /**
     * Components that hold no stack: the first ones are raw data the game keeps as it is, the
     * others hold effects, whose saved form can be an id alone.
     */
    private static final Set<String> WITHOUT_ITEMS = Set.of(
            "minecraft:custom_data",
            "minecraft:block_entity_data",
            "minecraft:entity_data",
            "minecraft:bucket_entity_data",
            "minecraft:bees",
            "minecraft:suspicious_stew_effects",
            "minecraft:potion_contents",
            "minecraft:consumable",
            "minecraft:death_protection");

    private NestedItems() {}

    /** How many of each item id the stack holds, itself left out. */
    static Map<String, Integer> counts(NbtCompound stack) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        components(stack, counts);
        return counts;
    }

    /** The ids {@code saved} holds more of than {@code kept}. */
    static Set<String> lost(NbtCompound saved, NbtCompound kept) {
        Map<String, Integer> lost = counts(saved);
        counts(kept).forEach((id, count) -> lost.computeIfPresent(id, (key, had) -> had > count ? had - count : null));
        return lost.keySet();
    }

    private static void components(NbtCompound stack, Map<String, Integer> counts) {
        stack.compound("components").ifPresent(components -> {
            for (String key : components.keys()) {
                if (!WITHOUT_ITEMS.contains(key)) {
                    walk(components.get(key), counts);
                }
            }
        });
    }

    private static void walk(NbtTag tag, Map<String, Integer> counts) {
        if (tag instanceof NbtList list) {
            list.elements().forEach(element -> walk(element, counts));
        } else if (tag instanceof NbtCompound compound) {
            if (compound.string("id").isPresent() && STACK_KEYS.containsAll(compound.keys())) {
                int count = compound.number("count").map(Number::intValue).orElse(1);
                counts.merge(compound.string("id").get(), count, Integer::sum);
                components(compound, counts);
            } else {
                compound.keys().forEach(key -> walk(compound.get(key), counts));
            }
        }
    }
}
