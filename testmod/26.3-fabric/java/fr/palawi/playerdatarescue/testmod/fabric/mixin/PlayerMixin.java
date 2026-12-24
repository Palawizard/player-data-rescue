package fr.palawi.playerdatarescue.testmod.fabric.mixin;

import fr.palawi.playerdatarescue.testmod.TestModes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Fabric has no attachment system without Fabric API, so the test attachment is a top-level key
 * of the player data, the way component libraries store theirs. Reader rules match the Forge and
 * NeoForge test attachments.
 */
@Mixin(Player.class)
abstract class PlayerMixin {
    private static final Logger PDRTEST_LOGGER = LoggerFactory.getLogger("pdrtest");

    @Unique
    private int pdrtest$value = 42;

    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void pdrtest$write(ValueOutput output, CallbackInfo ci) {
        output.putInt(TestModes.KEPT_KEY, 1);
        boolean unreadable = TestModes.has(pdrtest$name(), TestModes.UNREADABLE_ATTACHMENT);
        int value = TestModes.attachmentValue(pdrtest$name(), pdrtest$value);
        PDRTEST_LOGGER.info(
                "{}saved attachment {} of {} as {}",
                TestModes.LOG_PREFIX,
                TestModes.ATTACHMENT_ID,
                pdrtest$name(),
                unreadable ? "unreadable" : "int " + value);
        if (unreadable) {
            output.putString(TestModes.ATTACHMENT_ID, "unreadable");
        } else {
            output.putInt(TestModes.ATTACHMENT_ID, value);
        }
    }

    @Inject(method = "readAdditionalSaveData", at = @At("HEAD"))
    private void pdrtest$read(ValueInput input, CallbackInfo ci) {
        boolean isInt = input.getInt(TestModes.ATTACHMENT_ID).isPresent();
        String text = input.getStringOr(TestModes.ATTACHMENT_ID, "");
        if (!isInt && text.isEmpty()) {
            return;
        }
        String name = pdrtest$name();
        TestModes.attachmentRead(this);
        if (TestModes.has(name, TestModes.ATTACHMENT_THROWS)) {
            throw TestModes.failure("reading attachment " + TestModes.ATTACHMENT_ID + " of " + name);
        }
        pdrtest$value = input.getInt(TestModes.ATTACHMENT_ID).orElse(pdrtest$value);
        if (!isInt && TestModes.has(name, TestModes.UNREADABLE_ATTACHMENT)) {
            throw TestModes.failure(
                    "attachment " + TestModes.ATTACHMENT_ID + " of " + name + " cannot read back " + text);
        }
    }

    private String pdrtest$name() {
        return ((Player) (Object) this).getGameProfile().name();
    }
}
