package dev.flyandshock;

import java.util.Arrays;
import com.aljun.zombiegame.work.eventsubscriber.zombie.ZombieSense;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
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
    // Reproduce the busy-server budget independently of this machine's tick rate.
    private static final boolean BUSY = "1".equals(System.getenv("PULSE_BUSY"));
    private int attempts;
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

    @GameTest(templateNamespace="minecraft", template="bastion/mobs/empty", timeoutTicks=14000)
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
        var budget=new PulseSlice.Budget(BUSY && mode==1 ? 55 : level.getServer().getAverageTickTime());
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
        attempts++;
        // A listener replaces a previously approved block before the section commits.
        if (event.getLevel() == level && TRIGGER.equals(event.getPos()))
            level.setBlock(REPLACED, Blocks.GOLD_BLOCK.defaultBlockState(), 2|16|32);
        if (event.getLevel() == level && (PROTECTED.equals(event.getPos()) || GUARDED.equals(event.getPos()))) {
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
        test.runAfterDelay(22, this::scatter);
    }

    private Cow cow(double y, double z) {
        Cow cow = EntityType.COW.create(level);
        cow.moveTo(player.getX(), player.getY()+y, player.getZ()+z, 0, 0);
        cow.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000);
        cow.setHealth(1000);
        if (!level.addFreshEntity(cow)) throw new AssertionError("spawn failed");
        return cow;
    }

    private void scatter() {
        // A four-layer plateau below a hovering player, with clear sky beyond.
        player.moveTo(0.5,310,256.5,0,0);
        BlockPos base = new BlockPos(0,307,256);
        for (BlockPos cell : BlockPos.betweenClosed(base.offset(-16,-3,-16), base.offset(16,0,16)))
            level.setBlock(cell.immutable(), Blocks.STONE.defaultBlockState(), 2|16|32);
        var preview = DreadBlasts.plan(level, player.position(), player.getBoundingBox().getCenter(),
                net.minecraft.util.RandomSource.create(12345));
        var wave = DreadBlasts.start(player);
        if (wave.sites().size()!=60 || wave.sites().equals(preview)) throw new AssertionError("scatter count/randomness");
        int bands=0, previous=0;
        var targets = new ArrayList<BlockPos>();
        for (int i=0; i<wave.sites().size(); i++) {
            var p = wave.sites().get(i);
            double radius = Math.hypot(p.getX(), p.getZ()-256);
            if (radius<5 || radius>128 || wave.arrival(i)<previous || wave.arrival(i)>16)
                throw new AssertionError("bad burst radius or timing");
            previous = wave.arrival(i);
            bands |= 1 << ((int)radius/16);
            if (p.getY()==308) targets.add(p.below());
        }
        if (bands!=255 || targets.size()<4) throw new AssertionError("missing terrain band "+bands+" "+targets);
        test.runAfterDelay(22, () -> {
            for (var pos : targets) {
                if (!level.getBlockState(pos.below(2)).isAir() || !level.getBlockState(pos.below(3)).is(Blocks.STONE))
                    throw new AssertionError("delayed burst missing or too deep at "+pos);
            }
            if (!level.getBlockState(base).is(Blocks.STONE)) throw new AssertionError("caster crater");
            for (BlockPos cell : BlockPos.betweenClosed(base.offset(-16,-3,-16), base.offset(16,0,16)))
                level.setBlock(cell.immutable(), Blocks.AIR.defaultBlockState(), 2|16|32);
            System.out.println("SCATTER_TEST 60 randomized sites, eight bands, timing and delayed craters passed");
            later(this::fieldSetup);
        });
    }

    private void dread() {
        BlockPos floor = PROTECTED.east();
        player.moveTo(floor.getX()+0.5, floor.getY()+1, floor.getZ()+0.5, 0, 0);
        for (BlockPos cell : BlockPos.betweenClosed(floor.offset(-6,-3,-6), floor.offset(6,0,6)))
            level.setBlock(cell.immutable(), Blocks.STONE.defaultBlockState(), 2|16|32);
        level.setBlock(floor.north(), Blocks.BEDROCK.defaultBlockState(), 2|16|32);
        level.setBlock(floor.south(), Blocks.CHEST.defaultBlockState(), 2|16|32);
        level.setBlock(floor.east().above(), Blocks.STONE.defaultBlockState(), 2|16|32);
        var core = cow(0,16);
        var near = cow(0,17);
        var far = cow(0,128);
        var above = cow(64,0);
        var outside = cow(100,100);
        var marker = new BlockPos(0,159,10);
        level.setBlock(marker, Blocks.STONE.defaultBlockState(), 2|16|32);
        float before = player.getHealth();
        cancellations = 0;
        MinecraftForge.EVENT_BUS.register(this);
        try {
            Dread.fire(player);
            if (level.getBlockState(floor).isAir()) throw new AssertionError("fixed crater at caster");
            DreadBlasts.crater(level, player, player.position(), floor.above(), new PulseSlice.Budget(0));
        } finally {
            MinecraftForge.EVENT_BUS.unregister(this);
        }
        if (cancellations != 1 || !level.getBlockState(floor.north()).is(Blocks.BEDROCK)
                || !level.getBlockState(floor.south()).is(Blocks.CHEST)
                || level.getBlockEntity(floor.south()) == null
                || !level.getBlockState(floor.east().above()).is(Blocks.STONE))
            throw new AssertionError("crater protection");
        for (int x=-6; x<=6; x++) for (int z=-6; z<=6; z++) for (int i=0; i<4; i++) {
            int d2=x*x+z*z;
            boolean removed = d2!=1 && d2<=4 && (i<2 || (i==2 && d2<=1));
            BlockPos pos = floor.offset(x,-i,z);
            if (level.getBlockState(pos).isAir()!=removed) throw new AssertionError("bad crater " + pos);
        }
        System.out.println("CRATER_TEST 2 block radius, 2-3 layers, protected columns and floor passed");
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
        for (BlockPos cell : BlockPos.betweenClosed(floor.offset(-6,-3,-6), floor.offset(6,1,6)))
            level.setBlock(cell.immutable(), Blocks.AIR.defaultBlockState(), 2|16|32);
        System.out.println("DREAD_TEST 800 at 17, 4 at 128, core, sphere, falloff, effects, terrain and duplicate input passed");
    }

    private static final BlockPos CENTER = new BlockPos(0,160,768);
    private static final BlockPos GUARDED = CENTER.west(3);
    private static final BlockPos REPLACED = CENTER.offset(1, 16, 0);
    private static final BlockPos TRIGGER = REPLACED.east();
    private final boolean dense = "1".equals(System.getenv("FIELD_DENSE"));
    private Cow onEdge, outsideField;
    private ItemEntity dropped;
    private int filled;

    private void checkMaskPacket() {
        var buf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        try {
            var mask = new SectionMask();
            for (int row=0;row<256;row++) {
                mask.add(0,row>>>4,row&15);
                mask.add(15,row>>>4,row&15);
            }
            var packet = new FlyAndShock.AirMask(-19,-4,18,mask.pack());
            packet.write(buf);
            if (buf.readableBytes()!=524) throw new AssertionError("mask size");
            var decoded = FlyAndShock.AirMask.read(buf);
            if (decoded.x()!=-19 || decoded.y()!=-4 || decoded.z()!=18 || buf.isReadable()
                    || !Arrays.equals(decoded.words(),packet.words())) throw new AssertionError("mask round trip");
            System.out.println("FIELD_PACKET 524 bytes, negative coordinates and all rows passed");
        } finally {
            buf.release();
        }
    }

    private void fieldSetup() {
        checkMaskPacket();
        player.moveTo(0.5,160.5,768.5,0,0);
        // Hold both boundary witnesses in memory. Chunk unload also marks entities removed.
        for (int z : new int[]{40,48,56}) level.getChunkSource().addRegionTicket(LOAD,new ChunkPos(0,z),0,1);
        if (!dense) {
            level.getChunkSource().addRegionTicket(LOAD,new ChunkPos(-1,48),0,1);
            level.getChunkSource().addRegionTicket(LOAD,new ChunkPos(0,47),0,1);
            later(this::markersReady);
            return;
        }
        for (int z=40; z<=56; z++) for (int x=-8; x<=8; x++)
            level.getChunkSource().addRegionTicket(LOAD, new ChunkPos(x,z),0,1);
        later(this::fieldReady);
    }

    private long fieldTime;

    private void markersReady() {
        for (var pos : new ChunkPos[]{new ChunkPos(0,40), new ChunkPos(0,48), new ChunkPos(0,56),
                new ChunkPos(-1,48), new ChunkPos(0,47)}) {
            if (level.getChunkSource().getChunkNow(pos.x,pos.z)==null || !level.areEntitiesLoaded(pos.toLong())) {
                later(this::markersReady);
                return;
            }
        }
        fieldStart();
    }

    private void fieldReady() {
        for (int z=40; z<=56; z++) for (int x=-8; x<=8; x++) {
            if (level.getChunkSource().getChunkNow(x,z)==null) { later(this::fieldReady); return; }
        }
        fillSphere(-128);
    }

    private void fillSphere(int y) {
        // Build the fixture independently of the production section/row algorithm.
        for (int z=-128;z<=128;z++) for (int x=-128;x<=128;x++) {
            if (x*x+y*y+z*z>128*128) continue;
            level.setBlock(CENTER.offset(x,y,z),Blocks.STONE.defaultBlockState(),
                    2|16|32|net.minecraft.world.level.block.Block.UPDATE_SUPPRESS_LIGHT);
            filled++;
        }
        if (y < 128) later(() -> fillSphere(y+1));
        else {
            System.out.println("FIELD_FILLED " + filled);
            // Avoid enqueuing 8.8 million tasks while building the test fixture.
            // The stone has no emission. Recheck every sky node, including the rim.
            var engine = level.getChunkSource().getLightEngine();
            var sky = (net.minecraft.world.level.lighting.SkyLightEngine)engine.getLayerListener(LightLayer.SKY);
            for (var tile : new ClearPlan(0.5,160.5,768.5).tiles(-64,320)) {
                engine.addTask(tile.x()>>4,tile.z()>>4,
                        net.minecraft.server.level.ThreadedLevelLightEngine.TaskType.POST_UPDATE, () -> {
                    for (int i=0; i<4096; i++) sky.checkNode(BlockPos.asLong(
                            tile.x()+(i&15),tile.y()+(i>>>8),tile.z()+((i>>>4)&15)));
                });
            }
            test.runAfterDelay(40, () -> awaitLight(lightMarkers(),0,true));
        }
    }

    private void fieldStart() {
        for (BlockPos p : new BlockPos[]{CENTER, GUARDED, REPLACED, TRIGGER, CENTER.above(128), CENTER.below(128),
                CENTER.south(128), CENTER.north(128), CENTER.above(129), CENTER.south(129)})
            level.setBlock(p, Blocks.BEDROCK.defaultBlockState(), 2|16|32);
        level.setBlock(CENTER.north(4),Blocks.END_PORTAL_FRAME.defaultBlockState(),2|16|32);
        level.setBlock(CENTER.east(3),Blocks.CHEST.defaultBlockState(),2|16|32);
        ((ChestBlockEntity)level.getBlockEntity(CENTER.east(3))).setItem(0,new ItemStack(Items.DIAMOND));
        level.setBlock(CENTER.west(5),Blocks.WATER.defaultBlockState(),2|16|32);
        dropped = new ItemEntity(level,0.5,162,768.5,new ItemStack(Items.COAL));
        level.addFreshEntity(dropped);
        onEdge = cow(0,128);
        outsideField = cow(4,129);
        outsideField.setNoAi(true);
        outsideField.setNoGravity(true);
        outsideField.setInvulnerable(true);
        attempts = cancellations = ticks = 0;
        System.out.println("FIELD_START fixture ready");
        fieldTime = System.nanoTime();
        probe = new Pulse(player,true);
        player.moveTo(8.5,160.5,768.5,0,0); // the center must stay at key-down
        MinecraftForge.EVENT_BUS.register(this);
        fieldStep();
    }

    private void fieldStep() {
        long before = System.nanoTime();
        float load = BUSY && ticks < 40 ? 55 : level.getServer().getAverageTickTime();
        boolean done = probe.advance(player,new PulseSlice.Budget(load),
                java.util.List.of(probe));
        costs[ticks++] = System.nanoTime() - before;
        if (BUSY && ticks==40) System.out.println("FIELD_BUSY first_40_ticks=" + attempts);
        if (ticks%100==0) System.out.println("FIELD_PROGRESS " + ticks);
        if (ticks>=2000) throw new AssertionError("field stalled");
        if (!done) { later(this::fieldStep); return; }
        MinecraftForge.EVENT_BUS.unregister(this);
        System.out.println("FIELD_ELAPSED_MS " + (System.nanoTime()-fieldTime)/1_000_000L);
        long[] samples = Arrays.copyOf(costs,ticks);
        Arrays.sort(samples);
        System.out.printf(java.util.Locale.ROOT,
                "FIELD_TEST dense=%b ticks=%d total_ms=%.2f p95_ms=%.2f max_ms=%.2f%n",
                dense,ticks,Arrays.stream(samples).sum()/1e6,samples[ticks*95/100]/1e6,samples[ticks-1]/1e6);
        if (cancellations!=1 || !level.getBlockState(GUARDED).is(Blocks.BEDROCK)
                || !level.getBlockState(CENTER.south(129)).is(Blocks.BEDROCK)
                || !level.getBlockState(CENTER.above(129)).is(Blocks.BEDROCK))
            throw new AssertionError("field bounds/protection " + cancellations);
        if (!level.getBlockState(REPLACED).is(Blocks.GOLD_BLOCK) || !level.getBlockState(TRIGGER).isAir())
            throw new AssertionError("listener's replacement was overwritten");
        for (var type : new Heightmap.Types[]{Heightmap.Types.WORLD_SURFACE, Heightmap.Types.OCEAN_FLOOR,
                Heightmap.Types.MOTION_BLOCKING, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES}) {
            for (var pos : new BlockPos[]{REPLACED, GUARDED}) {
                int h = level.getHeight(type, pos.getX(), pos.getZ());
                if (h != pos.getY()+1) throw new AssertionError(type+" column "+pos+" height "+h);
            }
        }
        if (!player.isAlive() || !onEdge.isRemoved() || outsideField.isRemoved() || !dropped.isRemoved()
                || !level.getEntitiesOfClass(ItemEntity.class,new AABB(CENTER).inflate(7)).isEmpty())
            throw new AssertionError("field entities " + onEdge.isRemoved()+" "+outsideField.isRemoved()+" "+dropped.isRemoved()+" reason="+outsideField.getRemovalReason());
        outsideField.discard();
        for (BlockPos p : new BlockPos[]{CENTER, CENTER.above(128), CENTER.below(128), CENTER.south(128),
                CENTER.north(128), CENTER.north(4), CENTER.east(3), CENTER.west(5)})
            if (!level.getBlockState(p).isAir() || level.getBlockEntity(p)!=null)
                throw new AssertionError("field missed " + p);
        if (!dense) {
            finishField();
            return;
        }
        awaitLight(lightMarkers(),0,false);
    }

    private java.util.concurrent.atomic.AtomicInteger lightMarkers() {
        // A same-priority marker behind each edited chunk's pending light tasks.
        // Poll asynchronously, then verify that the sky is visible in the cut.
        var markers = new java.util.concurrent.atomic.AtomicInteger(17*17);
        var engine = level.getChunkSource().getLightEngine();
        for (int z=40; z<=56; z++) for (int x=-8; x<=8; x++) {
            engine.addTask(x,z,net.minecraft.server.level.ThreadedLevelLightEngine.TaskType.POST_UPDATE,
                    markers::decrementAndGet);
        }
        return markers;
    }

    private void awaitLight(java.util.concurrent.atomic.AtomicInteger markers, int waited, boolean setup) {
        int sky = level.getBrightness(LightLayer.SKY, CENTER.east(8));
        if (waited%200==0) System.out.println("FIELD_QUEUE setup="+setup+" remaining="+markers.get()+" sky="+sky+" ticks="+waited);
        if (waited > 4800) throw new AssertionError("lighting stalled " + markers.get());
        if (markers.get() != 0 || sky != (setup ? 0 : 15)) {
            later(() -> awaitLight(markers,waited+1,setup));
            return;
        }
        if (setup) {
            System.out.println("FIELD_READY light_ticks="+waited);
            fieldStart();
            return;
        }
        System.out.println("FIELD_LIGHT extra_ticks="+waited+" elapsed_ms="+(System.nanoTime()-fieldTime)/1_000_000L);
        checkSphere(-128);
    }

    private void checkSphere(int first) {
        var pos = new BlockPos.MutableBlockPos();
        for (int y=first;y<=Math.min(128,first+7);y++) for (int z=-128;z<=128;z++)
            for (int x=-128;x<=128;x++) {
                if (x*x+y*y+z*z>128*128) continue;
                pos.set(x,160+y,768+z);
                if (!pos.equals(GUARDED) && !pos.equals(REPLACED) && !level.getBlockState(pos).isAir())
                    throw new AssertionError("field leftover " + pos);
            }
        if (first+8<=128) later(() -> checkSphere(first+8));
        else finishField();
    }

    private void finishField() {
        for (BlockPos p : new BlockPos[]{GUARDED,REPLACED,CENTER.south(129),CENTER.above(129)})
            level.setBlock(p,Blocks.AIR.defaultBlockState(),2|16|32);
        if (level.getHeight(Heightmap.Types.WORLD_SURFACE,0,768)>32)
            throw new AssertionError("stale heightmap");
        System.out.println("FIELD_VERIFIED geometry, entities, items, chest, protected blocks, listener replacement and four heightmaps");
        checkAlertScope();
        checkAppliedMask();
        test.succeed();
    }

    private void checkAlertScope() {
        var budget = new PulseSlice.Budget(55);
        MinecraftForge.EVENT_BUS.register(ZombieSense.class);
        try {
            for (int i=0; i<8; i++) {
                var event = new BlockEvent.BreakEvent(level,CENTER,Blocks.STONE.defaultBlockState(),player);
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
    }

    // Exercise the client's shared section writer on real chunk storage.
    private void checkAppliedMask() {
        var keep = CENTER.offset(4,17,8);
        var top = keep.above(14);
        int base = keep.getY() & ~15;
        var chunk = level.getChunkAt(keep);
        var section = chunk.getSection(level.getSectionIndex(base));
        if (!section.hasOnlyAir()) throw new AssertionError("unexpected mask fixture");
        level.setBlock(keep,Blocks.STONE.defaultBlockState(),2|16|32);
        level.setBlock(top,Blocks.DIRT.defaultBlockState(),2|16|32);
        var words = new long[64];
        Arrays.fill(words, -1L);
        int i = ((keep.getY()&15)<<8) | ((keep.getZ()&15)<<4) | (keep.getX()&15);
        words[i>>>6] &= ~(1L << (i&63));
        TerrainSection.applyMask(chunk,section,base,words);
        if (section.hasOnlyAir() || !level.getBlockState(keep).is(Blocks.STONE)
                || !level.getBlockState(top).isAir()
                || level.getHeight(Heightmap.Types.WORLD_SURFACE,keep.getX(),keep.getZ())!=keep.getY()+1)
            throw new AssertionError("masked position or partial height");
        Arrays.fill(words, -1L);
        TerrainSection.applyMask(chunk,section,base,words);
        if (!section.hasOnlyAir() || !level.getBlockState(keep).isAir()
                || level.getHeight(Heightmap.Types.WORLD_SURFACE,keep.getX(),keep.getZ())>=base)
            throw new AssertionError("whole section reset");
        // Compare a batch result against an ordinary world update on the next
        // column. Leaves and water disagree on which heightmaps they block.
        var cover = keep.above(11);
        for (var p : new BlockPos[]{cover,cover.east()}) {
            level.setBlock(p.below(4),Blocks.STONE.defaultBlockState(),2|16|32);
            level.setBlock(p.below(1),Blocks.WATER.defaultBlockState(),2|16|32);
            level.setBlock(p,Blocks.OAK_LEAVES.defaultBlockState(),2|16|32);
            level.setBlock(p.above(3),Blocks.DIRT.defaultBlockState(),2|16|32);
        }
        level.setBlock(top.east(),Blocks.AIR.defaultBlockState(),2|16|32);
        Arrays.fill(words,0L);
        i = ((top.getY()&15)<<8) | ((top.getZ()&15)<<4) | (top.getX()&15);
        words[i>>>6] = 1L << (i&63);
        TerrainSection.applyMask(chunk,section,base,words);
        for (var map : TerrainSection.heightmaps(chunk))
            if (map.getFirstAvailable(4,8)!=map.getFirstAvailable(5,8)) throw new AssertionError("mixed heights");
        for (var p : new BlockPos[]{cover,cover.east()})
            for (int down : new int[]{0,1,4}) level.setBlock(p.below(down),Blocks.AIR.defaultBlockState(),2|16|32);
        System.out.println("FIELD_MASK partial, full and mixed column heights passed");
    }
}
