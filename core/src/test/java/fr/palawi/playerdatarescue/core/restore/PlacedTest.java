package fr.palawi.playerdatarescue.core.restore;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fr.palawi.playerdatarescue.core.nbt.NbtCompound;
import fr.palawi.playerdatarescue.core.nbt.NbtValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** A restored tag is found again by its place, also after the game updated the data. */
class PlacedTest {
    private static final NbtCompound SAVED = new NbtCompound().put("id", NbtValue.ofString("minecraft:brick"));
    private static final NbtCompound UPDATED = new NbtCompound().put("id", NbtValue.ofString("minecraft:stone"));

    @ParameterizedTest
    @CsvSource({
        "inv.100, equip.feet",
        "inv.101, equip.legs",
        "inv.102, equip.chest",
        "inv.103, equip.head",
        "inv.150, equip.offhand",
        "effect.250, effect.unknown",
        "effect.250, effect.unknown#2"
    })
    void aPlaceKeepsItsMeaningInALaterVersion(String saved, String loaded) {
        assertTrue(new Placed(saved, SAVED).isIn(RestoreBench.unit(loaded, UPDATED)));
    }

    @Test
    void equalStacksInTwoPlacesAreNotConfused() {
        assertFalse(new Placed("equip.head", SAVED).isIn(RestoreBench.unit("equip.offhand", SAVED)));
    }

    @Test
    void anEffectWithANameIsNotAnUnknownOne() {
        assertFalse(new Placed("effect.minecraft:speed", SAVED).isIn(RestoreBench.unit("effect.unknown", SAVED)));
    }
}
