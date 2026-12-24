package fr.palawi.playerdatarescue.mixin;

import fr.palawi.playerdatarescue.mc.DecodeProblems;
import java.util.function.Consumer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Notices when the game logs a stack it could not read, or could only read in part (ADR-PDR-015). */
@Mixin(ItemStack.class)
abstract class ItemStackMixin {
    @ModifyArg(
            method = "parse",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lcom/mojang/serialization/DataResult;resultOrPartial(Ljava/util/function/Consumer;)Ljava/util/Optional;"))
    private static Consumer<String> playerdatarescue$countProblem(Consumer<String> log) {
        return problem -> {
            DecodeProblems.reported();
            log.accept(problem);
        };
    }
}
