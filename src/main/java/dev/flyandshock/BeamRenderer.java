package dev.flyandshock;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import com.mojang.math.Matrix4f;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = FlyAndShock.ID, value = Dist.CLIENT)
public final class BeamRenderer {
    private static final Map<Integer, BeamRenderer> BEAMS = new HashMap<>();
    private static final int SIDES = 16;
    private static final double[] WIDTHS = {0.6, 1.4, 2.6, 4.1, 6.0};
    private static final int[] COLORS = {0xeaffff, 0x4cfaff, 0x009cff, 0x005aff, 0x183aff};
    private static final int[] ALPHA = {160, 95, 65, 37, 19};
    private final Vec3 origin, axis;
    private final Vec3[] radial = new Vec3[SIDES];
    private final long time;
    private static final int TRAVEL = Cylinder.LENGTH / Cylinder.STEP;
    private static final int FADE = 7;

    private BeamRenderer(FlyAndShock.Flash f, ClientLevel level) {
        time = level.getGameTime();
        origin = f.origin();
        axis = f.dir();
        // An orthonormal frame also works for straight up and down shots.
        Vec3 right = axis.cross(Math.abs(axis.y) > 0.98 ? new Vec3(1,0,0) : new Vec3(0,1,0)).normalize();
        Vec3 up = right.cross(axis);
        for (int i = 0; i < SIDES; i++) {
            double angle = 2 * Math.PI * i / SIDES;
            radial[i] = right.scale(Math.cos(angle)).add(up.scale(Math.sin(angle)));
        }
    }

    static void accept(FlyAndShock.Flash f) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;
        BeamRenderer beam = new BeamRenderer(f, level);
        BEAMS.put(f.shot(), beam);
        particles(level, beam, 6);
    }

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || (BEAMS.isEmpty() && SphereRenderer.empty())) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.isPaused()) return;
        SphereRenderer.tick(level.getGameTime());
        for (var it = BEAMS.values().iterator(); it.hasNext();) {
            BeamRenderer beam = it.next();
            long age = level.getGameTime() - beam.time;
            if (age >= TRAVEL + FADE || age < 0) { it.remove(); continue; }
            if (age > 0 && age <= TRAVEL) {
                int tip = (int)age * Cylinder.STEP;
                for (int d = tip - Cylinder.STEP + 32; d <= tip; d += 32) particles(level, beam, d);
            }
        }
    }

    private static void particles(ClientLevel level, BeamRenderer beam, int distance) {
        Vec3 tip = beam.origin.add(beam.axis.scale(distance));
        if (Minecraft.getInstance().gameRenderer.getMainCamera().getPosition().distanceToSqr(tip) > 10000) return;
        if (distance % 64 == 0) {
            level.addParticle(ParticleTypes.EXPLOSION_EMITTER, tip.x, tip.y, tip.z, 0, 0, 0);
        }
        int stride = BEAMS.size() > 2 ? 4 : 2;
        for (int i = 0; i < SIDES; i += stride) {
            Vec3 r = beam.radial[i];
            Vec3 point = tip.add(r.scale(1.5 + level.random.nextDouble() * 10));
            Vec3 drift = r.scale(0.4).subtract(beam.axis.scale(0.25));
            level.addParticle(ParticleTypes.ELECTRIC_SPARK, point.x, point.y, point.z, drift.x, drift.y, drift.z);
            Vec3 rim = tip.add(r.scale(Cylinder.RADIUS * (0.65 + 0.35 * level.random.nextDouble())));
            level.addParticle(ParticleTypes.FLAME, rim.x, rim.y, rim.z, drift.x, drift.y + 0.18, drift.z);
            level.addParticle(ParticleTypes.SMALL_FLAME, point.x, point.y, point.z, drift.x, drift.y, drift.z);
            if (level.random.nextBoolean())
                level.addParticle(ParticleTypes.SOUL_FIRE_FLAME, point.x, point.y, point.z, drift.x, drift.y, drift.z);
        }
    }

    @SubscribeEvent
    public static void unload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ClientLevel) { BEAMS.clear(); SphereRenderer.clear(); }
    }

    @SubscribeEvent
    public static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES || (BEAMS.isEmpty() && SphereRenderer.empty())) return;
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;
        double now = level.getGameTime() + event.getPartialTick();
        RenderSystem.enableBlend();
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
        RenderSystem.disableCull();
        RenderSystem.depthMask(false);
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        try {
            BufferBuilder buf = Tesselator.getInstance().getBuilder();
            buf.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            for (BeamRenderer b : BEAMS.values()) {
                b.draw(buf, event.getPoseStack().last().pose(), event.getCamera().getPosition(), now);
            }
            SphereRenderer.draw(buf, event.getPoseStack().last().pose(), event.getCamera().getPosition(), now);
            Tesselator.getInstance().end();
        } finally {
            RenderSystem.depthMask(true);
            RenderSystem.enableCull();
            RenderSystem.defaultBlendFunc();
            RenderSystem.disableBlend();
        }
    }

    private void draw(BufferBuilder buf, Matrix4f m, Vec3 camera, double now) {
        double age = now - time;
        double end = Math.min(Cylinder.LENGTH, (age + 0.1) * Cylinder.STEP);
        double fade = Math.max(0, Math.min(1, (TRAVEL + FADE - age) / FADE));
        Vec3 base = origin.subtract(camera);
        boolean near = base.lengthSqr() < 2.25;
        // Taper near the muzzle so the camera cannot sit inside a bright solid cap.
        double start = near ? 1.4 : 0.15;
        if (end <= start) return;
        double pulse = 1 + 0.09 * Math.sin(now * 2.6);
        for (int i = 0; i < WIDTHS.length; i++) {
            double radius = WIDTHS[i] * pulse;
            double neck = Math.min(10, end);
            int a = (int)(ALPHA[i] * fade);
            tube(buf, m, base, start, neck, near ? radius * 0.08 : radius * 0.28,
                    radius * neck / 10, COLORS[i], a);
            if (end > neck) tube(buf, m, base, neck, end, radius, radius, COLORS[i], a);
        }
        // Sweeping compressed wavefront and a train of expanding ion rings.
        double distanceSq = base.lengthSqr(), along = base.dot(axis);
        for (double z = end; z > start + 1; z -= 32) {
            if (distanceSq + z * (2 * along + z) > 128 * 128) continue;
            double radius = z == end ? Cylinder.RADIUS : 8 + 2 * Math.sin(z * 0.26 - now);
            if (z == end)
                tube(buf, m, base, z - 1, z, radius + 0.7, radius, 0xff640d, (int)(140 * fade));
            tube(buf, m, base, z - 0.8, z, radius, radius - 0.48, 0x00bfff, (int)(90 * fade));
            tube(buf, m, base, z - 0.20, z, radius - 0.36, radius - 0.48, 0x98ffff, (int)(155 * fade));
        }
    }

    private void tube(BufferBuilder buf, Matrix4f m, Vec3 base, double lo, double hi,
                      double a, double b, int rgb, int alpha) {
        Vec3 left = base.add(axis.scale(lo)), right = base.add(axis.scale(hi));
        for (int i = 0; i < SIDES; i++) {
            Vec3 r = radial[i], s = radial[(i + 1) % SIDES];
            vertex(buf, m, left, r, a, rgb, alpha);
            vertex(buf, m, left, s, a, rgb, alpha);
            vertex(buf, m, right, s, b, rgb, alpha);
            vertex(buf, m, right, r, b, rgb, alpha);
        }
    }

    private static void vertex(BufferBuilder buf, Matrix4f m, Vec3 p, Vec3 d, double radius, int c, int alpha) {
        buf.vertex(m, (float)(p.x+d.x*radius), (float)(p.y+d.y*radius), (float)(p.z+d.z*radius))
                .color((c >> 16) & 255, (c >> 8) & 255, c & 255, alpha).endVertex();
    }
}
