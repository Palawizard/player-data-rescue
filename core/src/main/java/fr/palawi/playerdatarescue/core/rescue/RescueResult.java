package fr.palawi.playerdatarescue.core.rescue;

import fr.palawi.playerdatarescue.core.attribution.Attribution;
import fr.palawi.playerdatarescue.core.attribution.Suspect;
import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.incident.Outcome;
import fr.palawi.playerdatarescue.core.incident.Trigger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * What the rescue flow did.
 *
 * @param aside the units set aside, each with the failure that made it fail and its suspects
 * @param coreChanges core values reset to safe defaults
 * @param lastFailure the failure the outcome rests on: the last placement failure for a
 *     diagnosis, otherwise the first failure seen; null when nothing failed (T4)
 */
public record RescueResult(
        Trigger trigger,
        Outcome outcome,
        List<SetAside> aside,
        List<String> coreChanges,
        List<Suspect> suspects,
        Throwable lastFailure,
        int attempts) {

    /**
     * @param dataVersion the data version of the payload, when it is not the one of the data the
     *     rescue started from
     */
    public record SetAside(Unit unit, Throwable failure, List<Suspect> suspects, Optional<Integer> dataVersion) {
        public SetAside(Unit unit, Throwable failure, List<Suspect> suspects) {
            this(unit, failure, suspects, Optional.empty());
        }
    }

    /** What the game dropped from the data without failing the join (trigger T4). */
    public static RescueResult dropped(List<SetAside> drops) {
        return new RescueResult(Trigger.T4, Outcome.RESCUED, List.of(), List.of(), List.of(), null, 0).with(drops);
    }

    /** This result with the units the game dropped from the data that was placed. */
    public RescueResult with(List<SetAside> drops) {
        List<SetAside> all = new ArrayList<>(aside);
        all.addAll(drops);
        List<List<Suspect>> ranked = new ArrayList<>();
        ranked.add(suspects);
        drops.forEach(drop -> ranked.add(drop.suspects()));
        return new RescueResult(
                trigger, outcome, List.copyOf(all), coreChanges, Attribution.merge(ranked), lastFailure, attempts);
    }

    public Optional<SetAside> find(String unitId) {
        return aside.stream().filter(s -> s.unit().id().equals(unitId)).findFirst();
    }
}
