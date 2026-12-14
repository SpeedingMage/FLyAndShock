package dev.flyandshock;

import java.util.Arrays;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import java.util.ArrayList;
import java.util.Collections;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("flyandshock")
@PrefixGameTestTemplate(false)
public final class PulseBench {
    private static final int DEPTH = 128;
    private static final TicketType<Integer> LOAD = TicketType.create("pulse_test", Integer::compare);
    private GameTestHelper test;
    private ServerLevel level;
    private ServerPlayer player;
    private final ArrayList<Pulse> shots = new ArrayList<>();
    private int mode, ticks, centerTick;
    // Use a fresh multiple of 512 outside the fixture to time new terrain separately.
    private static final int REMOTE = Integer.parseInt(System.getenv().getOrDefault("PULSE_BENCH_X", "12288"));
    private int depth() { return mode == 5 ? Cylinder.LENGTH : DEPTH; }
    private final long[] costs = new long[3000];

    @GameTest(templateNamespace="minecraft", template="bastion/mobs/empty", timeoutTicks=6000)
    public void corridor(GameTestHelper helper) {
        if (REMOTE % 512 != 0 || Math.abs(REMOTE) < 2048) throw new IllegalArgumentException("PULSE_BENCH_X");
        test = helper;
        level = helper.getLevel();
        player = FakePlayerFactory.getMinecraft(level);
        player.moveTo(0, 160 - player.getEyeHeight(), 0, 0, 0);
        for (int z=-2; z<=33; z++) for(int x=-3;x<=2;x++) {
            level.getChunkSource().addRegionTicket(LOAD, new ChunkPos(x,z), 0, 1);
        }
        later(this::ready);
    }

    private void later(Runnable task) { test.runAfterDelay(1, task); }

    private void ready() {
        for (int z=-2; z<=33; z++) for(int x=-3;x<=2;x++)
            if (level.getChunkSource().getChunkNow(x,z)==null) { later(this::ready); return; }
        System.out.println("PULSE_BENCH ready at " + player.getEyePosition() + " " + player.getLookAngle());
        start();
    }

    private void fill(int first) {
        for (int z=first; z<first+8; z++) for (int x=-24; x<24; x++) for(int y=-24; y<24; y++)
            level.setBlock(new BlockPos(x,160+y,z),Blocks.STONE.defaultBlockState(),2|16|32);
        if (first+8 < depth()) later(() -> fill(first+8));
        else test.runAfterDelay(20, this::start);
    }

    private void start() {
        ticks = centerTick = 0;
        if (mode==4) {
            int missing=0;
            player.moveTo(REMOTE, 160-player.getEyeHeight(), 0, 0, 0);
            for (int z=0; z<32; z++) for(int x=REMOTE/16-2;x<REMOTE/16+2;x++)
                if (level.getChunkSource().getChunkNow(x,z)==null) missing++;
            System.out.println("PULSE_BENCH unloaded_at_start="+missing);
            level.setBlock(new BlockPos(REMOTE,160,511),Blocks.BEDROCK.defaultBlockState(),2|16|32);
            level.setBlock(new BlockPos(REMOTE,160,512),Blocks.BEDROCK.defaultBlockState(),2|16|32);
        }
        later(this::step);
    }

    private void step() {
        long before=System.nanoTime();
        int count=mode==3?8:1;
        if(ticks%Controls.INTERVAL==0 && ticks/Controls.INTERVAL<count) shots.add(new Pulse(player));
        var budget=new PulseSlice.Budget(level.getServer().getAverageTickTime());
        Collections.rotate(shots,-1);
        for (var it=shots.iterator();it.hasNext();)
            if(it.next().advance(player,budget,shots)) it.remove();
        boolean done=ticks >= (count-1)*Controls.INTERVAL && shots.isEmpty();
        costs[ticks++] = System.nanoTime()-before;
        if ((mode == 1 || mode == 5) && centerTick == 0 && open()) centerTick = ticks;
        if (costs[ticks-1]>50_000_000L) System.out.println("PULSE_BENCH slow_step="+ticks+" mode="+mode);
        if(ticks == 1200) throw new AssertionError("beam did not finish: "+mode);
        if (!done) { later(this::step); return; }
        long[] times = Arrays.copyOf(costs,ticks);
        Arrays.sort(times);
        System.out.printf(java.util.Locale.ROOT,"PULSE_BENCH case=%d ticks=%d total_ms=%.2f p95_ms=%.2f max_ms=%.2f%n",
            mode,ticks,Arrays.stream(times).sum()/1e6,times[ticks*95/100]/1e6,times[ticks-1]/1e6);
        if (mode == 1 || mode == 5) System.out.println("PULSE_BENCH center_open=" + centerTick);
        if (mode==4) {
            if(!level.getBlockState(new BlockPos(REMOTE,160,511)).isAir()
                    || !level.getBlockState(new BlockPos(REMOTE,160,512)).is(Blocks.BEDROCK))
                throw new AssertionError("unloaded endpoint");
        } else if (mode>0) {
            int removed=0;
            for(int z=0;z<depth();z++) for(int x=-24;x<24;x++) for(int y=-24;y<24;y++) {
                var pos=new BlockPos(x,160+y,z);
                boolean expected=(x+0.5)*(x+0.5)+(y+0.5)*(y+0.5)<=576;
                if(level.getBlockState(pos).isAir()!=expected) throw new AssertionError("Incorrect block " + pos);
                if(expected) removed++;
            }
            System.out.println("PULSE_BENCH verified="+removed);
        }
        mode++;
        if (mode==1 || mode==3) later(() -> fill(0));
        else if(mode==2 || mode==4) later(this::start);
        else if (mode==5) {
            player.moveTo(0, 160 - player.getEyeHeight(), 0, 0, 0);
            level.setBlock(new BlockPos(24,160,32),Blocks.GLOWSTONE.defaultBlockState(),2|16|32);
            later(() -> fill(0));
        } else test.runAfterDelay(20, () -> lighting(300));
    }

    private boolean open() {
        for (int z=depth()-1; z>=0; z--) for (int x=-2; x<2; x++) for (int y=-2; y<2; y++)
            if (!level.getBlockState(new BlockPos(x,160+y,z)).isAir()) return false;
        return true;
    }

    private void lighting(int retries) {
        int sky = level.getBrightness(LightLayer.SKY, new BlockPos(0,160,32));
        int block = level.getBrightness(LightLayer.BLOCK, new BlockPos(20,160,32));
        if (sky == 15 && block == 11) {
            System.out.println("PULSE_BENCH sky=" + sky + " block=" + block);
            later(this::protections);
        } else if (retries > 0) later(() -> lighting(retries-1));
        else throw new AssertionError("lighting sky=" + sky + " block=" + block);
    }

    private static final BlockPos PROTECTED = new BlockPos(0,160,32);
    private static final BlockPos CHEST = PROTECTED.east();
    private static final BlockPos FRAME = PROTECTED.east(10);
    private int cancellations;
    private Pulse probe;

    @SubscribeEvent
    public void protect(BlockEvent.BreakEvent event) {
        if (event.getLevel() == level && PROTECTED.equals(event.getPos())) {
            cancellations++;
            event.setCanceled(true);
        }
    }

    private void protections() {
        level.setBlock(PROTECTED, Blocks.BEDROCK.defaultBlockState(), 2|16|32);
        level.setBlock(CHEST, Blocks.CHEST.defaultBlockState(), 2|16|32);
        level.setBlock(FRAME, Blocks.END_PORTAL_FRAME.defaultBlockState(), 2|16|32);
        probe = new Pulse(player);
        MinecraftForge.EVENT_BUS.register(this);
        later(this::probeStep);
    }

    private void probeStep() {
        // Force a yield on each attempt, including when the event was cancelled.
        var budget = new PulseSlice.Budget(44);
        budget.changes = 1;
        if (!probe.advance(player, budget, java.util.List.of(probe))) {
            later(this::probeStep);
            return;
        }
        MinecraftForge.EVENT_BUS.unregister(this);
        if (cancellations != 1 || !level.getBlockState(PROTECTED).is(Blocks.BEDROCK)
                || !level.getBlockState(CHEST).isAir() || level.getBlockEntity(CHEST) != null
                || !level.getBlockState(FRAME).isAir()) throw new AssertionError("protection or block entity");
        System.out.println("PULSE_BENCH protected_once, chest and end portal frame verified");
        level.setBlock(PROTECTED, Blocks.AIR.defaultBlockState(), 2|16|32);
        dread();
        test.succeed();
    }

    private Cow cow(double y, double z) {
        Cow cow = EntityType.COW.create(level);
        cow.moveTo(player.getX(), player.getY()+y, player.getZ()+z, 0, 0);
        cow.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000);
        cow.setHealth(1000);
        if (!level.addFreshEntity(cow)) throw new AssertionError("spawn failed");
        return cow;
    }

    private void dread() {
        var core = cow(0,16);
        var near = cow(0,17);
        var far = cow(0,128);
        var above = cow(64,0);
        var outside = cow(100,100);
        var marker = new BlockPos(0,159,10);
        level.setBlock(marker, Blocks.STONE.defaultBlockState(), 2|16|32);
        float before = player.getHealth();
        Dread.fire(player);
        if (!core.isRemoved() || !near.isAlive() || near.getHealth() != 200
                || far.getHealth() != 996 || outside.getHealth() != 1000 || outside.isOnFire()
                || above.getDeltaMovement().y <= 0 || Math.abs(above.getHealth() - (996 - 796 * 64.0 / 111)) > 0.01
                || near.getDeltaMovement().z <= far.getDeltaMovement().z || far.getDeltaMovement().z <= 0
                || near.getRemainingFireTicks() <= far.getRemainingFireTicks() || !far.isOnFire()
                || near.getEffect(MobEffects.MOVEMENT_SLOWDOWN).getAmplifier() <=
                   far.getEffect(MobEffects.MOVEMENT_SLOWDOWN).getAmplifier()
                || player.getHealth() != before || !level.getBlockState(marker).is(Blocks.STONE))
            throw new AssertionError("dread radial falloff or terrain");
        var retry = cow(0,5);
        Dread.fire(player);
        if (retry.isRemoved()) throw new AssertionError("duplicate release");
        for (Cow c : java.util.List.of(near, far, above, outside, retry)) c.discard();
        level.setBlock(marker, Blocks.AIR.defaultBlockState(), 2|16|32);
        System.out.println("DREAD_TEST 800 at 17, 4 at 128, core, sphere, falloff, effects, terrain and duplicate input passed");
    }
}
