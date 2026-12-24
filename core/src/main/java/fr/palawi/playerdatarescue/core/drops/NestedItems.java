package fr.palawi.playerdatarescue.core.drops;

import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import fr.palawi.playerdatarescue.core.nbt.NbtList;
import fr.palawi.playerdatarescue.core.nbt.NbtTag;
import java.util.LinkedHashSet;
import java.util.Set;

/** The ids of the items a saved stack holds in its components (1.20.5 and later), at any depth. */
final class NestedItems {
    private static final Set<String> STACK_KEYS = Set.of("id", "count", "components");
    /** Components the game keeps as raw data, so nothing in them is decoded or lost. */
    private static final Set<String> RAW_COMPONENTS = Set.of(
            "minecraft:custom_data",
            "minecraft:block_entity_data",
            "minecraft:entity_data",
            "minecraft:bucket_entity_data");

    private NestedItems() {}

    static Set<String> ids(NbtTag stack) {
        Set<String> ids = new LinkedHashSet<>();
        if (stack instanceof NbtCompound compound) {
            components(compound, ids);
        }
        return ids;
    }

    private static void components(NbtCompound stack, Set<String> ids) {
        stack.compound("components").ifPresent(components -> {
            for (String key : components.keys()) {
                if (!RAW_COMPONENTS.contains(key)) {
                    walk(components.get(key), ids);
                }
            }
        });
    }

    private static void walk(NbtTag tag, Set<String> ids) {
        if (tag instanceof NbtList list) {
            list.elements().forEach(element -> walk(element, ids));
        } else if (tag instanceof NbtCompound compound) {
            if (compound.string("id").isPresent() && STACK_KEYS.containsAll(compound.keys())) {
                ids.add(compound.string("id").get());
                components(compound, ids);
            } else {
                compound.keys().forEach(key -> walk(compound.get(key), ids));
            }
        }
    }
}
