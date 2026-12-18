package dev.flyandshock;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;
import static dev.flyandshock.FlyAndShock.*;

@Mod.EventBusSubscriber(modid = ID, value = Dist.CLIENT)
public final class ClientControls {
    private static final KeyMapping PULSE = new KeyMapping("key.flyandshock.pulse", GLFW.GLFW_KEY_R, "category.flyandshock");
    private static final KeyMapping DREAD = new KeyMapping("key.flyandshock.dread", GLFW.GLFW_KEY_G, "category.flyandshock");
    private static final KeyMapping CLEAR = new KeyMapping("key.flyandshock.clear", GLFW.GLFW_KEY_DELETE, "category.flyandshock");
    private static boolean clearDown;
    private static boolean held, boosting, cancelled, wasFlying, wasGrounded;
    private static LocalPlayer last;
    private static final Controls controls = new Controls();

    @Mod.EventBusSubscriber(modid = ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static class Keys {
        @SubscribeEvent
        public static void register(RegisterKeyMappingsEvent e) { e.register(PULSE); e.register(DREAD); e.register(CLEAR); }
    }

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent e) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (e.phase == TickEvent.Phase.START) {
            wasFlying = p != null && p.getAbilities().flying;
            wasGrounded = p == null || p.isOnGround();
            return;
        }
        if (last != p) { last = p; cancelled = false; controls.reset(); held = boosting = false; }
        boolean clear = false;
        while (CLEAR.consumeClick()) clear = true;
        boolean pressedClear = clear && !clearDown;
        clearDown = CLEAR.isDown();
        boolean dread = false;
        while (DREAD.consumeClick()) dread = true;
        if (p == null || !Flight.allowed(p)) {
            controls.reset();
            held = boosting = false;
            while (PULSE.consumeClick()) { /* Discard queued presses outside survival. */ }
            return;
        }
        if (pressedClear && mc.screen == null) NET.sendToServer(Action.CLEAR);
        if (dread && mc.screen == null) NET.sendToServer(Action.DREAD);
        boolean clicked = false;
        while (PULSE.consumeClick()) clicked = true;
        if (mc.screen == null && controls.fire(p.tickCount, clicked || PULSE.isDown()))
            NET.sendToServer(Action.PULSE);

        boolean jump = mc.screen == null && p.input.jumping;
        // Vanilla has already processed the key this tick. Do not reuse either
        // edge of a native flight toggle as a new request to start gliding.
        boolean flying = p.getAbilities().flying;
        boolean glider = Flight.equippedGlider(p);
        if (wasFlying || !Controls.modFlight(flying, glider)) {
            Flight.end(p);
            controls.clearTaps();
            held = jump;
            boosting = false;
            cancelled = true;
            return;
        }
        boolean pressed = jump && !held;
        boolean active = Flight.active(p);
        boolean start = !active && Controls.start(pressed, wasGrounded, wasFlying, flying, glider)
                && Flight.canStart(p);
        if (controls.cancel(p.tickCount, active, pressed)) {
            cancelled = true;
            NET.sendToServer(Action.STOP);
            Flight.end(p);
            boosting = false;
        } else if (start) {
            cancelled = false;
            NET.sendToServer(Action.START);
            Flight.begin(p);
        }
        // A tap opens the glide. Only a continued press engages propulsion.
        boolean thrust = Flight.active(p) && jump && held;
        if (thrust != boosting || (thrust && p.tickCount % 10 == 0)) {
            NET.sendToServer(thrust ? Action.BOOST : Action.RELEASE);
            Flight.boost(p, thrust);
        }
        boosting = thrust;
        held = jump;
    }

    // Adjacent delta packets overlap in up to 18 dirty sections. Merge only
    // redraw requests; block states and predictions are always applied in order.
    private static final LongOpenHashSet redraw = new LongOpenHashSet();
    private static ClientLevel redrawLevel;

    private static void markDirty(ClientLevel level, AirMask mask) {
        if (redrawLevel != level) {
            redraw.clear();
            redrawLevel = level;
        }
        for (int x=mask.x()-1; x<=mask.x()+1; x++)
            for (int z=mask.z()-1; z<=mask.z()+1; z++)
                for (int y=mask.y()-1; y<=mask.y()+1; y++)
                    redraw.add(SectionPos.asLong(x,y,z));
    }

    @SubscribeEvent
    public static void beforeRender(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.START || redraw.isEmpty()) return;
        var mc = Minecraft.getInstance();
        if (mc.level == redrawLevel) {
            for (var it = redraw.iterator(); it.hasNext();) {
                long pos = it.nextLong();
                mc.levelRenderer.setSectionDirty(SectionPos.x(pos), SectionPos.y(pos), SectionPos.z(pos));
            }
        }
        redraw.clear();
        redrawLevel = null;
    }

    // Use vanilla server verification so outstanding block predictions are reconciled.
    static void applyAir(AirMask mask) {
        var level = Minecraft.getInstance().level;
        if (level == null || level.isOutsideBuildHeight(mask.y() << 4)) return;
        var chunk = level.getChunkSource().getChunk(mask.x(), mask.z(), ChunkStatus.FULL, false);
        if (chunk == null) return;
        var prediction = level.getBlockStatePredictionHandler();
        var air = Blocks.AIR.defaultBlockState();
        var section = chunk.getSection(level.getSectionIndex(mask.y() << 4));
        if (!section.maybeHas(state -> state != air && !TerrainSection.simple(state))) {
            // One mutable lookup cursor, one lock and one redraw for this packet.
            // Keep predicted blocks in place until vanilla acknowledges them.
            long[] words = mask.words();
            var pos = new BlockPos.MutableBlockPos();
            for (int w=0; w<words.length; w++) {
                for (long bits=words[w]; bits!=0; bits &= bits-1) {
                    int i = (w<<6) + Long.numberOfTrailingZeros(bits);
                    pos.set((mask.x()<<4)+(i&15), (mask.y()<<4)+(i>>>8), (mask.z()<<4)+((i>>>4)&15));
                    if (prediction.updateKnownServerState(pos, air)) {
                        if (words == mask.words()) words = words.clone();
                        words[w] &= ~(1L << (i&63));
                    }
                }
            }
            if (!section.hasOnlyAir()) {
                TerrainSection.applyMask(chunk, section, mask.y()<<4, words);
                markDirty(level, mask);
            }
            return;
        }
        boolean dirty = false;
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS
                | Block.UPDATE_SUPPRESS_LIGHT;
        for (int w=0; w<mask.words().length; w++) {
            for (long bits=mask.words()[w]; bits!=0; bits &= bits-1) {
                int i = (w << 6) + Long.numberOfTrailingZeros(bits);
                var pos = new BlockPos((mask.x()<<4)+(i&15), (mask.y()<<4)+(i>>8), (mask.z()<<4)+((i>>4)&15));
                var state = chunk.getBlockState(pos);
                if (TerrainSection.simple(state)) {
                    // Match ClientLevel's reconciliation before applying the chunk edit.
                    if (!prediction.updateKnownServerState(pos, air)) {
                        chunk.setBlockState(pos, air, false);
                        dirty = true;
                    }
                } else {
                    level.setServerVerifiedBlockState(pos, air, flags);
                }
            }
        }
        if (dirty) markDirty(level, mask);
    }

    static void reject() {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null) Flight.end(p);
    }

    static void resume(Vec3 v) {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null && Flight.available(p) && !cancelled) Flight.resume(p, v);
    }
}
