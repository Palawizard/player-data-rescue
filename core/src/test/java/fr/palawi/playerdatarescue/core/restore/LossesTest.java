package fr.palawi.playerdatarescue.core.restore;

import static org.junit.jupiter.api.Assertions.assertEquals;

import fr.palawi.playerdatarescue.core.Fixtures;
import fr.palawi.playerdatarescue.core.data.PlayerData;
import fr.palawi.playerdatarescue.core.data.Unit;
import fr.palawi.playerdatarescue.core.drops.DroppedException;
import fr.palawi.playerdatarescue.core.drops.SilentDrops;
import fr.palawi.playerdatarescue.core.rescue.RescueResult;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** S17Bot's file: the head stack is of a removed mod, and slot 17 holds a box with such an item inside. */
class LossesTest {
    private Unit head;
    private Unit box;

    @BeforeEach
    void read() throws Exception {
        List<Unit> units =
                PlayerData.of(Fixtures.read("1.21.1-fabric/S17Bot.dat")).units();
        head = unit(units, "inv.103");
        box = unit(units, "inv.17");
    }

    private static Unit unit(List<Unit> units, String id) {
        return units.stream().filter(u -> u.id().equals(id)).findFirst().orElseThrow();
    }

    private static RescueResult.SetAside aside(Unit unit) {
        return new RescueResult.SetAside(unit, new DroppedException("unknown item"), List.of());
    }

    @Test
    void aMovedStackIsStillInTheWorldInPartAndAnUncheckedOneMayBeGone() {
        SilentDrops.Found found = new SilentDrops.Found(
                List.of(),
                List.of(new SilentDrops.Drop(aside(box), true)),
                Map.of(head, new IllegalStateException("a mod's decoder failed")),
                Set.of());

        List<RestoreJoin.Missing> missing = Losses.undecided(found, "not checked");

        assertEquals(
                List.of(
                        new RestoreJoin.Missing(head, false, "not checked"),
                        new RestoreJoin.Missing(
                                box,
                                true,
                                "the game lost an item inside this stack, which only the server log and this incident hold")),
                missing);
    }

    @Test
    void whatNoIncidentHoldsIsInTheWorldInPartOnlyWhenTheGameKeptTheStack() {
        SilentDrops.Drop whole = new SilentDrops.Drop(aside(head), false);
        SilentDrops.Drop inPart = new SilentDrops.Drop(aside(box), true);
        RescueResult.SetAside byTheRescue = aside(box);

        List<RestoreJoin.Missing> missing =
                Losses.unrecorded(List.of(byTheRescue, whole.aside(), inPart.aside()), List.of(whole, inPart));

        assertEquals(
                List.of(false, false, true),
                missing.stream().map(RestoreJoin.Missing::inPart).toList());
        assertEquals(
                List.of(box, head, box),
                missing.stream().map(RestoreJoin.Missing::unit).toList());
    }
}
