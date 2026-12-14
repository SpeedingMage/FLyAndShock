package dev.flyandshock;

import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.*;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;

@Mod.EventBusSubscriber(modid = FlyAndShock.ID)
public final class Flight {
    // Separate logical sides, including the integrated server. Values never retain their player.
    private static final Map<Player, Flight> CLIENT = new WeakHashMap<>();
    private static final Map<Player, Flight> SERVER = new WeakHashMap<>();
    private Vec3 previous, velocity;
    private int boostUntil, cooldown, grace;
    private boolean armed;

    private Flight(Player p) {
        previous = p.position();
        velocity = p.getDeltaMovement();
    }

    private static Map<Player, Flight> states(Player p) { return p.level.isClientSide ? CLIENT : SERVER; }
    public static boolean active(Player p) { return states(p).containsKey(p) && available(p); }

    static boolean available(Player p) {
        return allowed(p) && Controls.modFlight(p.getAbilities().flying, equippedGlider(p));
    }

    static boolean equippedGlider(Player p) {
        return p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST).canElytraFly(p);
    }

    static boolean allowed(Player p) {
        return p.isAlive() && !p.isCreative() && !p.isSpectator() && p.getAbilities().mayBuild;
    }

    private static boolean airborne(Player p) {
        return !p.isPassenger() && !p.isInWaterOrBubble() && !p.hasEffect(MobEffects.LEVITATION)
                && !p.isSleeping() && !p.isAutoSpinAttack();
    }

    static boolean canStart(Player p) {
        // Flight-granting armour may continuously zero fallDistance.
        return available(p) && !p.isFallFlying() && airborne(p) && !p.isOnGround() && !p.onClimbable();
    }

    static void begin(Player p) {
        if (!available(p)) return;
        states(p).put(p, new Flight(p));
        p.startFallFlying();
    }

    static void input(ServerPlayer p, FlyAndShock.Action action) {
        if (!available(p)) {
            if (action == FlyAndShock.Action.START)
                FlyAndShock.NET.send(PacketDistributor.PLAYER.with(() -> p), new FlyAndShock.Reject());
            return;
        }
        if (action == FlyAndShock.Action.START) {
            if (!active(p)) {
                if (canStart(p)) begin(p);
                else FlyAndShock.NET.send(PacketDistributor.PLAYER.with(() -> p), new FlyAndShock.Reject());
            }
        } else boost(p, action == FlyAndShock.Action.BOOST);
    }

    static void boost(Player p, boolean enabled) {
        Flight f = states(p).get(p);
        if (f != null) f.boostUntil = enabled ? p.tickCount + 20 : 0;
    }

    static void end(Player p) {
        if (states(p).remove(p) != null && !equippedGlider(p) && p.isFallFlying()) p.stopFallFlying();
    }

    @SubscribeEvent
    public static void leave(PlayerEvent.PlayerLoggedOutEvent event) { end(event.getEntity()); }
    @SubscribeEvent
    public static void changeLevel(PlayerEvent.PlayerChangedDimensionEvent event) { end(event.getEntity()); }

    @SubscribeEvent
    public static void wall(LivingAttackEvent e) {
        if (e.getEntity() instanceof Player p && e.getSource() == DamageSource.FLY_INTO_WALL) {
            Flight f = states(p).get(p);
            if (f != null && f.armed && available(p)) e.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void tick(TickEvent.PlayerTickEvent event) {
        Player p = event.player;
        Flight f = states(p).get(p);
        if (f == null) return;
        if (!available(p) || !airborne(p)) { end(p); return; }
        if (event.phase == TickEvent.Phase.START) {
            if (f.cooldown > 0) f.cooldown--;
            if (f.grace > 0) f.grace--;
            if (!p.isOnGround() && !p.isFallFlying()) p.startFallFlying();
            if (p.tickCount < f.boostUntil) {
                // Compensate for glide drag so sustained thrust has no fixed terminal speed.
                Vec3 v = p.getDeltaMovement();
                double speed = ShockCurve.accelerate(Math.max(v.length(), f.velocity.length()));
                Vec3 dir = v.normalize().scale(0.8).add(p.getLookAngle().scale(0.2)).normalize();
                if (v.lengthSqr() < 0.25) dir = p.getLookAngle();
                f.velocity = dir.scale(speed);
                p.setDeltaMovement(f.velocity);
                f.armed = true;
            }
            return;
        }

        if (p instanceof ServerPlayer sp && f.armed && f.cooldown == 0 && f.impact(sp)) return;
        if (p.isOnGround() && f.grace == 0) { end(p); return; }
        if (p.tickCount >= f.boostUntil) {
            Vec3 moved = p.position().subtract(f.previous);
            f.velocity = p instanceof ServerPlayer && moved.lengthSqr() > 0.001 ? moved : p.getDeltaMovement();
            if (f.velocity.length() < 0.45) f.armed = false;
        }
        f.previous = p.position();
    }

    private boolean impact(ServerPlayer p) {
        Vec3 from = previous.add(0, 0.3, 0);
        Vec3 now = p.position().add(0, 0.3, 0);
        Vec3 delta = now.subtract(from);
        double speed = Math.max(velocity.length(), delta.length());
        if (speed <= ShockCurve.THRESHOLD) return false;
        Vec3 dir = delta.lengthSqr() > 0.01 ? delta.normalize() : velocity.normalize();
        Vec3 to = now.add(dir.scale(0.42));
        BlockHitResult block = p.level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p));
        Vec3 hit = block.getType() == HitResult.Type.BLOCK ? block.getLocation() : null;
        if (hit == null && (p.horizontalCollision || p.verticalCollision || p.isOnGround())) hit = now;
        for (Entity target : p.level.getEntities(p, new AABB(from, to).inflate(0.31),
                e -> e.isPickable() && e.isAlive() && !e.isSpectator() && !p.isPassengerOfSameVehicle(e))) {
            AABB box = target.getBoundingBox().inflate(0.3);
            Vec3 point = box.contains(from) ? from : box.clip(from, to).orElse(null);
            if (point != null && (hit == null || from.distanceToSqr(point) < from.distanceToSqr(hit))) hit = point;
        }
        if (hit == null) return false;
        Impact.detonate(p, hit, speed);
        if (p.isAlive()) {
            Vec3 carry = dir.scale(speed * 0.85);
            resume(p, carry);
            FlyAndShock.NET.send(PacketDistributor.PLAYER.with(() -> p), new FlyAndShock.Resume(carry));
        } else end(p);
        return true;
    }

    static void resume(Player p, Vec3 carry) {
        if (!available(p)) return;
        if (!active(p)) begin(p);
        Flight f = states(p).get(p);
        f.previous = p.position();
        f.velocity = carry;
        f.cooldown = ShockCurve.COOLDOWN;
        f.grace = 4;
        f.armed = true;
        p.setOnGround(false);
        p.startFallFlying();
        p.setDeltaMovement(carry);
    }
}
