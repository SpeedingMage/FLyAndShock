package dev.flyandshock;

import java.util.WeakHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.network.PacketDistributor;

final class Dread {
    static final int RADIUS = 128, CORE = 16;
    private static final float MAX_DAMAGE = 800, EDGE_DAMAGE = 4;
    private static final WeakHashMap<ServerPlayer, Long> NEXT = new WeakHashMap<>();

    static void fire(ServerPlayer player) {
        ServerLevel level = (ServerLevel)player.level;
        long now = level.getGameTime();
        if (now < NEXT.getOrDefault(player, 0L)) return;
        NEXT.put(player, now + Controls.INTERVAL);
        Vec3 center = player.position();
        var flash = new FlyAndShock.Sphere(player.getBoundingBox().getCenter());
        for (ServerPlayer viewer : level.players()) {
            if (viewer.distanceToSqr(center) <= 192*192)
                FlyAndShock.NET.send(PacketDistributor.PLAYER.with(() -> viewer), flash);
        }
        level.playSound(null, player.blockPosition(), SoundEvents.WARDEN_SONIC_BOOM,
                SoundSource.PLAYERS, 5, 0.6F);
        // Snapshot targets once. Only the visual shell travels over subsequent ticks.
        for (var e : level.getEntitiesOfClass(LivingEntity.class, new AABB(center, center).inflate(RADIUS + 1))) {
            if (e == player || !e.isAlive() || e.isSpectator() || e instanceof ArmorStand) continue;
            if (e instanceof Player other && (other.isCreative() || !player.canHarmPlayer(other))) continue;
            Vec3 delta = e.position().subtract(center);
            double distance = delta.length();
            if (distance > RADIUS) continue;
            if (distance <= CORE) {
                if (e instanceof Player) {
                    e.hurt(DamageSource.playerAttack(player).bypassArmor().bypassMagic(), Cylinder.CORE_DAMAGE);
                } else {
                    e.discard();
                }
                continue;
            }
            double strength = (RADIUS - distance) / (RADIUS - CORE);
            int duration = 2 + (int)Math.round(10 * strength);
            if (!e.fireImmune()) e.setSecondsOnFire(duration);
            e.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, duration * 20,
                    Math.min(3, (int)(4 * strength))), player);
            // The first block outside the removal zone takes the full hit.
            double damageScale = Math.min(1, (RADIUS - distance) / (RADIUS - CORE - 1));
            float damage = (float)(EDGE_DAMAGE + (MAX_DAMAGE - EDGE_DAMAGE) * damageScale);
            e.hurt(DamageSource.playerAttack(player), damage);
            Vec3 push = delta.scale((0.6 + 4.2 * strength) / distance);
            e.push(push.x, push.y + 0.2 + 0.8 * strength, push.z);
            e.hurtMarked = true;
        }
    }
}
