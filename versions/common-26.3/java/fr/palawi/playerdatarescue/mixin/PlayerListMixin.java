package fr.palawi.playerdatarescue.mixin;

import fr.palawi.playerdatarescue.mc.OddLoads;
import fr.palawi.playerdatarescue.mc.RescueService;
import java.util.Optional;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A player instance from a failed attempt is never saved: its half-loaded state would replace the
 * data being rescued when the game removes it (ARCHITECTURE.md, Rescue strategy).
 */
@Mixin(PlayerList.class)
abstract class PlayerListMixin {
    @Shadow
    @Final
    private MinecraftServer server;

    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void playerdatarescue$skipFailedAttempt(ServerPlayer player, CallbackInfo ci) {
        if (RescueService.skipSave(player)) {
            ci.cancel();
        }
    }

    @Inject(method = "loadPlayerData", at = @At("RETURN"))
    private void playerdatarescue$read(NameAndId player, CallbackInfoReturnable<Optional<CompoundTag>> cir) {
        OddLoads.read(server, player.id(), cir.getReturnValue());
    }

    /** The player is loaded and not placed yet: what the game dropped from the data is missing now (T4). */
    @Inject(method = "placeNewPlayer", at = @At("HEAD"))
    private void playerdatarescue$loaded(
            Connection connection, ServerPlayer player, CommonListenerCookie cookie, CallbackInfo ci) {
        OddLoads.loaded(player);
    }
}
