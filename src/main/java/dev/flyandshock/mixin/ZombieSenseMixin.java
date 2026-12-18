package dev.flyandshock.mixin;

import dev.flyandshock.PulseBreaks;
import net.minecraftforge.event.level.BlockEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Optional ZombieGame 1.2 integration. Its search center is the player, not
// the broken block. Coalesce just the repeated alert, never the Forge event.
@Pseudo
@Mixin(targets = "com.aljun.zombiegame.work.eventsubscriber.zombie.ZombieSense", remap = false)
abstract class ZombieSenseMixin {
    @Inject(method = "onBlockBreak(Lnet/minecraftforge/event/level/BlockEvent$BreakEvent;)V",
            at = @At(value = "INVOKE", target = "Lcom/aljun/zombiegame/work/eventsubscriber/zombie/ZombieSense;callToAttack(Lnet/minecraft/world/entity/LivingEntity;)V"),
            cancellable = true, require = 0, remap = false)
    private static void flyandshock$alertOnce(BlockEvent.BreakEvent event, CallbackInfo ci) {
        if (PulseBreaks.repeatAlert(event)) ci.cancel();
    }
}
