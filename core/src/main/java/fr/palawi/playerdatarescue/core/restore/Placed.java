package fr.palawi.playerdatarescue.core.restore;

import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import fr.palawi.playerdatarescue.core.nbt.NbtList;
import fr.palawi.playerdatarescue.core.nbt.NbtTag;
import java.util.Map;
import java.util.Optional;

/**
 * A tag a restore put into the player's data.
 *
 * @param unitId the id the data gives this unit now; empty in a record of 0.1.0
 */
public record Placed(Optional<String> unitId, NbtTag tag) {
    /** Where 26.3 keeps the armor and offhand stacks that earlier versions save in the inventory. */
    private static final Map<String, String> EQUIPMENT = Map.of(
            "inv.100", "equip.feet",
            "inv.101", "equip.legs",
            "inv.102", "equip.chest",
            "inv.103", "equip.head",
            "inv.150", "equip.offhand");

    Placed(String unitId, NbtTag tag) {
        this(Optional.of(unitId), tag);
    }

    /**
     * True when {@code unit}, taken from the data the game loaded, is this tag or the whole section
     * that holds it. The id decides, since the data fixes of a newer game change the tag itself.
     */
    boolean isIn(Unit unit) {
        boolean same = unitId.map(id -> current(id).equals(current(unit.id())))
                .orElseGet(() -> unit.payload().equals(tag));
        return same || (unit.id().startsWith("section.") && holds(unit.payload()));
    }

    private static String current(String id) {
        return EQUIPMENT.getOrDefault(id, id);
    }

    private boolean holds(NbtTag section) {
        if (section instanceof NbtList list) {
            return list.elements().contains(tag);
        }
        return section instanceof NbtCompound compound && compound.entries().containsValue(tag);
    }
}
