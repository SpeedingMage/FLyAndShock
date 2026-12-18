package com.aljun.zombiegame.work.eventsubscriber.zombie;

import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/** Included only in the optional integration test. */
public final class ZombieSense {
    public static int breaks, searches;

    @SubscribeEvent
    public static void onBlockBreak(BlockEvent.BreakEvent event) {
        breaks++;
        callToAttack(event.getPlayer());
    }

    private static void callToAttack(LivingEntity player) {
        searches++;
    }
}
