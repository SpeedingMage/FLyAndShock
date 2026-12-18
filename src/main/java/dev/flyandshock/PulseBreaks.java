package dev.flyandshock;

import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.level.BlockEvent;

/** Identify only our own synchronous break callbacks, never a nested normal break. */
public final class PulseBreaks {
    private static final ThreadLocal<PulseBreaks> CURRENT = ThreadLocal.withInitial(PulseBreaks::new);
    private BlockEvent.BreakEvent event;
    private PulseSlice.Budget budget;

    private PulseBreaks() {}

    static boolean post(BlockEvent.BreakEvent event, PulseSlice.Budget budget) {
        var scope = CURRENT.get();
        var previousEvent = scope.event;
        var previousBudget = scope.budget;
        scope.event = event;
        scope.budget = budget;
        try {
            return MinecraftForge.EVENT_BUS.post(event);
        } finally {
            scope.event = previousEvent;
            scope.budget = previousBudget;
        }
    }

    public static boolean repeatAlert(BlockEvent.BreakEvent event) {
        var scope = CURRENT.get();
        return scope.event == event && event.getPlayer() instanceof ServerPlayer player
                && !scope.budget.alerted.add(player);
    }
}
