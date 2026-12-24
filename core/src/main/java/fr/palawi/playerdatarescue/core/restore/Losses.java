package fr.palawi.playerdatarescue.core.restore;

import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.drops.SilentDrops;
import fr.palawi.playerdatarescue.core.rescue.RescueResult;
import java.util.ArrayList;
import java.util.List;

/** What the search for silent drops means for the restore the same join ends ({@link RestoreJoin.End#missing}). */
public final class Losses {
    private Losses() {}

    /** The units the search leaves without an answer, and the stacks it could not set aside whole. */
    public static List<RestoreJoin.Missing> undecided(SilentDrops.Found found, String uncheckedReason) {
        List<RestoreJoin.Missing> missing = new ArrayList<>();
        for (Unit unit : found.unchecked().keySet()) {
            missing.add(new RestoreJoin.Missing(unit, false, uncheckedReason));
        }
        for (SilentDrops.Drop moved : found.moved()) {
            missing.add(new RestoreJoin.Missing(
                    moved.aside().unit(),
                    true,
                    "the game lost an item inside this stack, which only the server log and this incident hold"));
        }
        return missing;
    }

    /** What was taken out of the data when the incident that should hold it could not be written. */
    public static List<RestoreJoin.Missing> unrecorded(
            List<RescueResult.SetAside> asides, List<SilentDrops.Drop> drops) {
        return asides.stream()
                .map(aside -> new RestoreJoin.Missing(
                        aside.unit(),
                        drops.stream().anyMatch(drop -> drop.inPart() && drop.aside() == aside),
                        "the game lost it again, and it could not be set aside (see the server log)"))
                .toList();
    }
}
