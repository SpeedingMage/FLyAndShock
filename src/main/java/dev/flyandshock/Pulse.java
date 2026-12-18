package dev.flyandshock;

import java.util.*;
import net.minecraftforge.network.PacketDistributor;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = FlyAndShock.ID)
public final class Pulse {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final List<Pulse> RUNNING = new ArrayList<>();
    private static final Map<ServerPlayer, Long> NEXT = new WeakHashMap<>();
    private static int serial;
    private final int shot = ++serial;
    private final UUID owner;
    private PulseSlice pending;
    private final boolean clearing;
    private final ServerLevel level;
    private final Vec3 origin, axis;
    private final Set<UUID> hit = new HashSet<>();
    private int start;
    private boolean terrainDone;
    private final long startedAt;
    private int fieldTicks, busyTicks;

    Pulse(ServerPlayer p) { this(p, false); }

    Pulse(ServerPlayer p, boolean clearing) {
        this.clearing = clearing;
        startedAt = clearing ? System.nanoTime() : 0;
        owner = p.getUUID();
        level = (ServerLevel) p.level;
        origin = clearing ? p.position() : p.getEyePosition();
        axis = p.getLookAngle().normalize();
        hit.add(p.getUUID());
    }

    static void clearField(ServerPlayer player) {
        for (Pulse task : RUNNING)
            if (task.clearing && task.owner.equals(player.getUUID())) return;
        RUNNING.add(new Pulse(player, true));
    }

    static void fire(ServerPlayer p) {
        long now = p.level.getGameTime();
        if (now < NEXT.getOrDefault(p, 0L)) return;
        if (RUNNING.stream().filter(s -> !s.clearing && s.owner.equals(p.getUUID())).count() >= 8) return;
        NEXT.put(p, now + Controls.INTERVAL);
        RUNNING.add(new Pulse(p));
        p.level.playSound(null, p.blockPosition(), SoundEvents.WARDEN_SONIC_BOOM, SoundSource.PLAYERS, 2, 1);
    }

    @SubscribeEvent
    public static void tick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        var server = event.getServer();
        var budget = new PulseSlice.Budget(server.getAverageTickTime());
        DreadBlasts.drain(budget);
        Impact.drain(budget, RUNNING.isEmpty());
        if (RUNNING.isEmpty()) return;
        Collections.rotate(RUNNING, -1);
        for (var it = RUNNING.iterator(); it.hasNext();) {
            Pulse pulse = it.next();
            ServerPlayer p = server.getPlayerList().getPlayer(pulse.owner);
            if (p == null || !Flight.allowed(p) || p.level != pulse.level) {
                pulse.release();
                it.remove();
            } else if (pulse.advance(p, budget, RUNNING)) it.remove();
        }
    }

    private void release() {
        if (pending != null) pending.release(level);
    }

    @SubscribeEvent
    public static void stop(ServerStoppedEvent event) {
        RUNNING.clear();
        PulseSlice.reset();
        DreadBlasts.reset();
        NEXT.clear();
    }

    boolean advance(ServerPlayer p, PulseSlice.Budget budget, List<Pulse> active) {
        if (clearing) {
            fieldTicks++;
            if (level.getServer().getAverageTickTime() >= 44) busyTicks++;
            if (budget.terrainSpent()) return false;
            if (pending == null) {
                var shape = new ClearPlan(origin.x, origin.y, origin.z);
                double reach = ClearPlan.RADIUS + 1;
                pending = new PulseSlice(level, shot, shape, (player, pos) -> removeEntities(player,
                        new AABB(pos.getMinBlockX(), origin.y-reach, pos.getMinBlockZ(),
                                pos.getMaxBlockX()+1, origin.y+reach, pos.getMaxBlockZ()+1)));
                // Discard loaded entities immediately, including projectiles and items.
                removeEntities(p, new AABB(origin, origin).inflate(ClearPlan.RADIUS + 1));
            }
            if (!pending.clear(p, level, budget)) return false;
            // Catch drops from containers and entities that arrived during the cut.
            removeEntities(p, new AABB(origin, origin).inflate(ClearPlan.RADIUS + 1));
            LOGGER.info("FlyAndShock clear server complete: {} ms, {} ticks, {} busy ticks",
                    (System.nanoTime()-startedAt)/1_000_000L, fieldTicks, busyTicks);
            return true;
        }
        // Never block the wave or its damage on block changes or terrain generation.
        if (start < Cylinder.LENGTH) {
            if (start == 0) sendFlash();
            Vec3 from = origin.add(axis.scale(start));
            Vec3 to = from.add(axis.scale(Cylinder.STEP));
            double reach = Cylinder.RADIUS + Cylinder.BLAST_REACH;
            blast(p, new AABB(from, to).inflate(reach));
            for (int d = 0; d < Cylinder.STEP; d += 64) {
                Vec3 at = from.add(axis.scale(d));
                level.playSound(null, at.x, at.y, at.z, SoundEvents.GENERIC_EXPLODE,
                        SoundSource.PLAYERS, 1.6F, 0.75F + level.random.nextFloat() * 0.2F);
            }
            start += Cylinder.STEP;
        }
        if (!terrainDone && !budget.terrainSpent()) {
            if (pending == null) {
                var plan = new PulsePlan(origin.x,origin.y,origin.z,axis.x,axis.y,axis.z);
                pending = new PulseSlice(level, shot, plan);
                // An exact re-fire still deals damage and revisits already processed chunks.
                // Only reuse terrain work that has not been started by an earlier shot.
                for (Pulse other : active) {
                    if (other != this && !other.clearing && other.level == level && owner.equals(other.owner)
                            && other.pending != null && origin.equals(other.origin) && axis.equals(other.axis))
                        pending.skipQueued(other.pending);
                }
            }
            if (pending.clear(p,level,budget)) {
                pending = null;
                terrainDone = true;
            }
        }
        return start >= Cylinder.LENGTH && terrainDone;
    }

    private void removeEntities(ServerPlayer p, AABB box) {
        for (var e : level.getEntities(p, box, target -> !target.isRemoved()
                && target.distanceToSqr(origin) <= ClearPlan.SQUARED)) {
            if (e instanceof Player other) {
                if (other.isCreative() || other.isSpectator() || !p.canHarmPlayer(other)
                        || !hit.add(other.getUUID())) continue;
                other.hurt(DamageSource.playerAttack(p).bypassArmor().bypassMagic(), Cylinder.CORE_DAMAGE);
            } else e.discard();
        }
    }

    private void sendFlash() {
        var flash = new FlyAndShock.Flash(shot, origin, axis);
        for (ServerPlayer viewer : level.players()) {
            Vec3 eye = viewer.getEyePosition();
            double t = Math.max(0, Math.min(Cylinder.LENGTH, eye.subtract(origin).dot(axis)));
            if (eye.distanceToSqr(origin.add(axis.scale(t))) < 160 * 160)
                FlyAndShock.NET.send(PacketDistributor.PLAYER.with(() -> viewer), flash);
        }
    }

    private void blast(ServerPlayer p, AABB area) {
        for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, area)) {
            if (!e.isAlive() || e.isSpectator() || hit.contains(e.getUUID())) continue;
            if (e instanceof Player other && (!p.canHarmPlayer(other) || other.isCreative())) continue;
            Vec3 offset = e.getBoundingBox().getCenter().subtract(origin);
            double t = offset.dot(axis);
            double nearest = Math.max(0, Math.min(Cylinder.LENGTH, t));
            if (!Cylinder.owns(nearest, start)) continue;
            Vec3 radial = offset.subtract(axis.scale(t));
            double r = radial.length();
            double strength = Cylinder.falloff(t, r);
            if (strength <= 0) continue;
            hit.add(e.getUUID());
            if (!e.fireImmune()) e.setSecondsOnFire(Cylinder.burnSeconds(strength));
            if (Cylinder.contains(offset.x, offset.y, offset.z, axis.x, axis.y, axis.z, start)) {
                e.hurt(DamageSource.playerAttack(p).bypassArmor().bypassMagic(), Cylinder.CORE_DAMAGE);
                if (e.isAlive() && !(e instanceof Player)) e.kill();
                continue;
            }
            Vec3 away = radial.normalize().scale(Math.max(0, r - Cylinder.RADIUS))
                    .add(axis.scale(t - nearest)).normalize();
            e.hurt(DamageSource.playerAttack(p).setExplosion(), (float)(Cylinder.MAX_DAMAGE * strength));
            Vec3 kick = away.scale(6.0 * strength).add(0, 0.85 * strength, 0);
            e.push(kick.x, kick.y, kick.z);
            e.hurtMarked = true;
        }
    }
}
