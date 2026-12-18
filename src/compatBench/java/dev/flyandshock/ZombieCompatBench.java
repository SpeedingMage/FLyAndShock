package dev.flyandshock;

import com.aljun.zombiegame.work.eventsubscriber.zombie.ZombieSense;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("flyandshock")
@PrefixGameTestTemplate(false)
public final class ZombieCompatBench {
    @GameTest(templateNamespace="minecraft", template="bastion/mobs/empty")
    public void checkAlertScope(GameTestHelper helper) {
        var level = helper.getLevel();
        var player = FakePlayerFactory.getMinecraft(level);
        var budget = new PulseSlice.Budget(55);
        ZombieSense.breaks = ZombieSense.searches = 0;
        MinecraftForge.EVENT_BUS.register(ZombieSense.class);
        try {
            for (int i=0; i<8; i++) {
                var event = new BlockEvent.BreakEvent(level,player.blockPosition(),Blocks.STONE.defaultBlockState(),player);
                if (i < 5) PulseBreaks.post(event,budget);
                else if (i == 5) PulseBreaks.post(event,new PulseSlice.Budget(55));
                else MinecraftForge.EVENT_BUS.post(event);
                if (event.isCanceled()) throw new AssertionError("break was cancelled");
            }
            if (ZombieSense.breaks!=8 || ZombieSense.searches!=4)
                throw new AssertionError("alert scope "+ZombieSense.breaks+" / "+ZombieSense.searches);
            System.out.println("FIELD_COMPAT 8 breaks, 2 batched and 2 normal alerts");
        } finally {
            MinecraftForge.EVENT_BUS.unregister(ZombieSense.class);
        }
        helper.succeed();
    }
}
