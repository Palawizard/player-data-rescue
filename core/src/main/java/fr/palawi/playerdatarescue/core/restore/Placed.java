package fr.palawi.playerdatarescue.core.restore;

import fr.palawi.playerdatarescue.core.data.Slots;
import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import fr.palawi.playerdatarescue.core.nbt.NbtList;
import fr.palawi.playerdatarescue.core.nbt.NbtTag;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A tag a restore put into the player's data.
 *
 * @param unitId the id the data gives this unit now; empty in a record of 0.1.0
 */
public record Placed(Optional<String> unitId, NbtTag tag) {
    private static final Pattern NUMERIC_EFFECT = Pattern.compile("effect\\.\\d+");
    private static final Pattern UNKNOWN_EFFECT = Pattern.compile("effect\\.unknown(#\\d+)?");

    Placed(String unitId, NbtTag tag) {
        this(Optional.of(unitId), tag);
    }

    /**
     * True when {@code unit}, taken from the data the game loaded, is this tag or the whole section
     * that holds it. The id decides, since the data fixes of a newer game change the tag itself.
     */
    boolean isIn(Unit unit) {
        boolean same = unitId.map(
                        id -> Slots.current(id).equals(Slots.current(unit.id())) || lostItsNumber(id, unit.id()))
                .orElseGet(() -> unit.payload().equals(tag));
        return same || (unit.id().startsWith("section.") && holds(unit.payload()));
    }

    /** The data fixes of the versions after 1.20.1 take the numeric id out of an effect they do not know. */
    private static boolean lostItsNumber(String id, String loaded) {
        return NUMERIC_EFFECT.matcher(id).matches()
                && UNKNOWN_EFFECT.matcher(loaded).matches();
    }

    private boolean holds(NbtTag section) {
        if (section instanceof NbtList list) {
            return list.elements().contains(tag);
        }
        return section instanceof NbtCompound compound && compound.entries().containsValue(tag);
    }
}
