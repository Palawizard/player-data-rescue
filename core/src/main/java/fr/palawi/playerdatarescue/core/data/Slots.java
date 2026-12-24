package fr.palawi.playerdatarescue.core.data;

import java.util.Map;

/** The slot numbers and equipment names the game saves a player's stacks under. */
public final class Slots {
    /** Main inventory slots, hotbar included; armor and the offhand come on top. */
    public static final int INVENTORY = 36;

    public static final int ENDER_CHEST = 27;

    private static final int FEET = 100;
    private static final int HEAD = 103;
    private static final int OFFHAND = 150;

    /** Where 26.3 keeps the armor and offhand stacks that earlier versions save in the inventory. */
    private static final Map<String, String> EQUIPMENT = Map.of(
            "inv.100", "equip.feet",
            "inv.101", "equip.legs",
            "inv.102", "equip.chest",
            "inv.103", "equip.head",
            "inv.150", "equip.offhand");

    private Slots() {}

    /** True for a saved inventory slot the game itself loads; a mod that adds others loads them its own way. */
    public static boolean inInventory(int slot) {
        return slot < INVENTORY || (slot >= FEET && slot <= HEAD) || slot == OFFHAND;
    }

    /** The index in the player's inventory container of a slot for which {@link #inInventory} is true. */
    public static int containerIndex(int slot) {
        if (slot == OFFHAND) {
            return INVENTORY + HEAD - FEET + 1;
        }
        return slot >= FEET ? INVENTORY + slot - FEET : slot;
    }

    /** One id for the same place in the data of every version: 26.3's name of an armor or offhand unit. */
    public static String current(String unitId) {
        return EQUIPMENT.getOrDefault(unitId, unitId);
    }
}
