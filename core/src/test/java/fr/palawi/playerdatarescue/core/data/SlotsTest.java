package fr.palawi.playerdatarescue.core.data;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SlotsTest {
    /** The player's container: 36 main slots, feet to head, then the offhand (Inventory in the game's sources). */
    @ParameterizedTest
    @CsvSource({"0, 0", "17, 17", "35, 35", "100, 36", "103, 39", "150, 40"})
    void aSavedSlotHasItsPlaceInTheContainer(int saved, int index) {
        assertEquals(true, Slots.inInventory(saved));
        assertEquals(index, Slots.containerIndex(saved));
    }

    @ParameterizedTest
    @CsvSource({"36", "99", "104", "149", "151", "200"})
    void aSlotOfAnotherModIsNotTheGames(int saved) {
        assertEquals(false, Slots.inInventory(saved));
    }
}
