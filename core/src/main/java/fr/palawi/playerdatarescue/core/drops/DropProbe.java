package fr.palawi.playerdatarescue.core.drops;

import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import java.util.Optional;

/** What the game made of each part of the data it just loaded a player from, asked of the game's own decoders. */
public interface DropProbe {
    enum Fate {
        /** The stack is in its slot, or something else took care of it. */
        KEPT,
        /** The decoder gives nothing and the slot is empty. */
        DROPPED,
        /** The stack is in its slot, but the decoder reported a problem while reading it. */
        KEPT_IN_PART
    }

    /**
     * @param problem what the decoder said, or a sentence when it says nothing
     * @param kept the stack as the game would save it now, when it kept a part and can save it
     */
    record Stack(Fate fate, String problem, Optional<NbtCompound> kept) {
        public static final Stack KEPT = new Stack(Fate.KEPT, "", Optional.empty());

        public static Stack dropped(String problem) {
            return new Stack(Fate.DROPPED, problem, Optional.empty());
        }

        public static Stack keptInPart(String problem, Optional<NbtCompound> kept) {
            return new Stack(Fate.KEPT_IN_PART, problem, kept);
        }
    }

    /** The fate of an inventory, equipment or ender chest unit. */
    Stack stack(Unit unit);

    /** True when the stack the game loaded for this unit is still in its slot, untouched. */
    boolean stillInSlot(Unit unit);

    boolean itemExists(String id);

    /** Why the game's decoder gives nothing for this saved effect; empty when it reads it. */
    Optional<String> effectProblem(NbtCompound effect);

    boolean entityTypeExists(String id);

    /** Why the loader skipped this attachment key; empty when it read it, or when the loader has no such system. */
    Optional<Throwable> attachmentFailure(String key);

    /** The data the game would write for this player now. */
    NbtCompound saved();
}
