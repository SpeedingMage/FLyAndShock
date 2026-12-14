package dev.flyandshock.mixin;

import dev.flyandshock.Flight;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntity.class)
abstract class FlightMixin {
    // Official development name and production SRG name for Minecraft 1.19.2.
    @Inject(method = {"updateFallFlying", "m_21323_"}, at = @At("HEAD"), cancellable = true, remap = false)
    private void flyandshock$keepFlight(CallbackInfo ci) {
        if ((Object) this instanceof Player player && Flight.active(player)) ci.cancel();
    }
}
