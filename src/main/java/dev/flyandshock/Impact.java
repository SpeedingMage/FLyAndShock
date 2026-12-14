package dev.flyandshock;

import java.util.ArrayDeque;
import java.util.Queue;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = FlyAndShock.ID)
public final class Impact {
    private static final Queue<Impact> QUEUE = new ArrayDeque<>();
    private final ServerPlayer owner;
    private final ServerLevel level;
    private final BlockPos center;
    private final double radius;
    private final ShellCursor cursor = new ShellCursor();
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private int removed;

    private Impact(ServerPlayer p, Vec3 at, double radius) {
        owner = p;
        level = (ServerLevel) p.level;
        center = new BlockPos(at);
        this.radius = radius;
    }

    static void detonate(ServerPlayer p, Vec3 at, double speed) {
        double power = ShockCurve.power(speed);
        double radius = ShockCurve.radius(power);
        Impact crater = new Impact(p, at, radius);
        ServerLevel level = crater.level;
        // Share the end-of-tick terrain budget, processing the impact centre first.
        if (ShockCurve.BREAK_BLOCKS) QUEUE.add(crater);
        double range = radius * 1.2;
        for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, new AABB(at, at).inflate(range))) {
            if (e.isSpectator() || (e != p && e instanceof Player other && !p.canHarmPlayer(other))) continue;
            Vec3 delta = e.getBoundingBox().getCenter().subtract(at);
            double falloff = Math.max(0, 1 - delta.length() / range);
            if (falloff <= 0) continue;
            // Self damage is intentional. The flight handler restores forward momentum.
            e.hurt(e == p ? DamageSource.explosion((LivingEntity) null) : DamageSource.playerAttack(p).setExplosion(), (float)(power * falloff * 0.5));
            if (e != p) {
                Vec3 push = delta.normalize().scale(power * falloff * 0.08);
                e.push(push.x, push.y, push.z);
                e.hurtMarked = true;
            }
        }
        level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, at.x, at.y, at.z, 2,
                radius * 0.25, radius * 0.25, radius * 0.25, 0);
        level.sendParticles(ParticleTypes.CLOUD, at.x, at.y, at.z, Math.min(180, (int)(radius * 10)),
                radius * 0.5, radius * 0.5, radius * 0.5, 0.09);
        level.playSound(null, at.x, at.y, at.z, SoundEvents.GENERIC_EXPLODE, SoundSource.PLAYERS, 4, 1);
    }

    static void drain(PulseSlice.Budget budget, boolean alone) {
        if (QUEUE.isEmpty()) return;
        long deadline = alone ? budget.deadline : Math.min(budget.deadline, System.nanoTime() + 1_000_000L);
        int reserve = alone ? 0 : budget.changes - 384;
        for (int i=QUEUE.size(); i>0 && System.nanoTime()<deadline && budget.changes>reserve; i--) {
            Impact next = QUEUE.remove();
            if (next.owner.level == next.level && !next.clear(budget, deadline, reserve)) QUEUE.add(next);
        }
    }

    @SubscribeEvent
    public static void stop(ServerStoppedEvent event) { QUEUE.clear(); }

    private boolean clear(PulseSlice.Budget budget, long deadline, int reserve) {
        int scanned = 0;
        double outer = radius * radius;
        while (cursor.shell <= radius && removed < 50000) {
            if (budget.changes <= reserve || ((scanned++ & 31) == 0 && System.nanoTime() >= deadline)) return false;
            int x=cursor.x, y=cursor.y, z=cursor.z;
            cursor.advance();
            int sq = x*x + y*y + z*z;
            if (sq > outer || (sq > outer * 0.5625 && level.random.nextDouble() > 4*(1-Math.sqrt(sq)/radius))) continue;
            pos.set(center.getX()+x,center.getY()+y,center.getZ()+z);
            if (level.isOutsideBuildHeight(pos)) continue;
            var chunk = budget.chunk(level,pos.getX()>>4,pos.getZ()>>4);
            if (chunk == null) continue;
            BlockState state = chunk.getBlockState(pos);
            if (state.isAir() || state.getDestroySpeed(level,pos) < 0 || state.is(Blocks.OBSIDIAN)
                    || state.is(Blocks.CRYING_OBSIDIAN) || !level.mayInteract(owner,pos)) continue;
            budget.changes--;
            var fixed = pos.immutable();
            int flags = Block.UPDATE_CLIENTS
                    | Block.UPDATE_SUPPRESS_DROPS;
            if (budget.unloadedEdge(level,pos.getX(),pos.getZ()))
                flags |= Block.UPDATE_KNOWN_SHAPE;
            if (!MinecraftForge.EVENT_BUS.post(new BlockEvent.BreakEvent(level,fixed,state,owner))
                    && level.setBlock(fixed,Blocks.AIR.defaultBlockState(),flags)) removed++;
        }
        return true;
    }
}
