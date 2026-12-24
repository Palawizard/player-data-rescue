package fr.palawi.playerdatarescue.mixin;

import fr.palawi.playerdatarescue.mc.DecodeProblems;
import net.minecraft.util.ProblemReporter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Notices when the game reports data it could not read, or could only read in part (ADR-PDR-015). */
@Mixin(ProblemReporter.Collector.class)
abstract class ProblemCollectorMixin {
    @Inject(method = "report", at = @At("HEAD"))
    private void playerdatarescue$countProblem(ProblemReporter.Problem problem, CallbackInfo ci) {
        DecodeProblems.reported();
    }
}
