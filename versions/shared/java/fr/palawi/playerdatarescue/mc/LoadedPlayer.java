package fr.palawi.playerdatarescue.mc;

import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.drops.DropProbe;
import fr.palawi.playerdatarescue.core.nbt.NbtCompound;

/** A player the game loaded with something odd, and the data it loaded them from. */
interface LoadedPlayer extends DropProbe {
    /** True when this very player is in the world, not one of a failed or offline load. */
    boolean inWorld();

    /** What the game applied, after its data fixes. */
    NbtCompound data();

    /** The data version of {@link #data}. */
    int dataVersion();

    /** True when the stack the game loaded for this unit is still in its slot, untouched. */
    boolean stillInSlot(Unit unit);

    /** Empties the slot of this unit. */
    void clearSlot(Unit unit);
}
