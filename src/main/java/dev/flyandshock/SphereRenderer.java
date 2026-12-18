package dev.flyandshock;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.math.Matrix4f;
import java.util.ArrayDeque;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.phys.Vec3;

/** Shares the beam's additive draw call. Each wave uses one packet for all burst locations. */
final class SphereRenderer {
    private static final class Wave {
        final FlyAndShock.Sphere sphere;
        final Vec3 center;
        final long start;
        int next;

        Wave(FlyAndShock.Sphere sphere, long start) {
            this.sphere = sphere;
            center = sphere.center();
            this.start = start;
        }
    }
    private static final ArrayDeque<Wave> WAVES = new ArrayDeque<>();
    private static final int TRAVEL = FlyAndShock.Sphere.TRAVEL, LIFE = TRAVEL + 10, STEPS = 64;
    private static final Vec3[][] SHELL = new Vec3[33][STEPS];

    static {
        for (int j=0; j<SHELL.length; j++) {
            double angle = Math.PI * (j - 16) / 32;
            for (int i=0; i<STEPS; i++) {
                double a = 2 * Math.PI * i / STEPS;
                SHELL[j][i] = new Vec3(Math.cos(a)*Math.cos(angle), Math.sin(angle), Math.sin(a)*Math.cos(angle));
            }
        }
    }

    static void accept(FlyAndShock.Sphere sphere) {
        Vec3 center = sphere.center();
        var level = Minecraft.getInstance().level;
        if (level == null) return;
        if (WAVES.size() >= 12) WAVES.removeFirst();
        WAVES.addLast(new Wave(sphere, level.getGameTime()));
        if (Minecraft.getInstance().gameRenderer.getMainCamera().getPosition().distanceToSqr(center) > 48*48) return;
        for (int i=0; i<64; i++) {
            Vec3 v = SHELL[4 + level.random.nextInt(25)][i];
            level.addParticle(ParticleTypes.ELECTRIC_SPARK, center.x+v.x, center.y+v.y, center.z+v.z,
                    v.x*1.4, v.y*1.4, v.z*1.4);
        }
    }

    static void clear() { WAVES.clear(); }
    static boolean empty() { return WAVES.isEmpty(); }
    static void tick(long time) {
        WAVES.removeIf(w -> time < w.start || time - w.start >= LIFE);
        if (WAVES.isEmpty()) return;
        var mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) return;
        Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
        Vec3 closest = null;
        double nearest = 64*64;
        int particles = 6;
        for (Wave w : WAVES) {
            long age = time - w.start;
            while (w.next < w.sphere.sites().size() && w.sphere.arrival(w.next) <= age) {
                Vec3 at = Vec3.atBottomCenterOf(w.sphere.sites().get(w.next++));
                double dist = at.distanceToSqr(camera);
                if (dist < nearest) { nearest = dist; closest = at; }
                if (dist < 32*32 && particles-- > 0) debris(level, at);
            }
        }
        // Mix a single close blast per tick, even with multiple simultaneous waves.
        if (closest != null)
            level.playLocalSound(closest.x, closest.y, closest.z, SoundEvents.GENERIC_EXPLODE,
                    SoundSource.PLAYERS, 4F, 0.72F + level.random.nextFloat()*0.55F, false);
    }

    private static void debris(ClientLevel level, Vec3 at) {
        level.addParticle(ParticleTypes.EXPLOSION, at.x, at.y+0.6, at.z, 0,0,0);
        for (int i=0; i<10; i++) {
            Vec3 d = SHELL[16][level.random.nextInt(STEPS)];
            double v = 0.15 + level.random.nextDouble()*0.35;
            level.addParticle(i%3==0 ? ParticleTypes.ELECTRIC_SPARK : ParticleTypes.FLAME,
                    at.x+d.x, at.y+0.3, at.z+d.z, d.x*v, v*1.6, d.z*v);
            if (i%3==0) level.addParticle(ParticleTypes.LARGE_SMOKE,
                    at.x+d.x, at.y+0.5, at.z+d.z, d.x*0.04, 0.12, d.z*0.04);
        }
    }

    static void draw(BufferBuilder buf, Matrix4f matrix, Vec3 camera, double now) {
        for (Wave wave : WAVES) {
            double age = Math.max(0, now - wave.start);
            for (int i=0; i<wave.sphere.sites().size(); i++) {
                double t = age - wave.sphere.arrival(i);
                if (t < 0) break;
                if (t < 10) burst(buf, matrix, camera, wave.sphere.sites().get(i), t);
            }
            if (age >= TRAVEL + 5) continue;
            double radius = Dread.RADIUS * Math.min(1, (age + 0.1) / TRAVEL);
            double fade = Math.max(0, Math.min(1, (TRAVEL+5-age)/5));
            Vec3 base = wave.center.subtract(camera);
            double distance = base.length();
            // A translucent violet shell, a bright equator and moving cyan bands.
            for (int j=0; j<32; j++) {
                double band = Math.pow(Math.max(0, Math.cos((j-15.5)*0.94-age*0.65)), 6);
                int alpha = (int)((10+28*band)*fade);
                int color = band > 0.4 ? 0x57ebff : 0x925aff;
                for (int i=0; i<STEPS; i++) {
                    int k=(i+1)%STEPS;
                    point(buf,matrix,base,SHELL[j][i],radius,color,alpha,distance);
                    point(buf,matrix,base,SHELL[j][k],radius,color,alpha,distance);
                    point(buf,matrix,base,SHELL[j+1][k],radius,color,alpha,distance);
                    point(buf,matrix,base,SHELL[j+1][i],radius,color,alpha,distance);
                }
            }
            for (int j=4; j<=28; j+=4) {
                int alpha = (int)((j==16 ? 180 : 85)*fade);
                double width = Math.min(radius*0.02, 0.12+radius*0.004);
                for (int i=0; i<STEPS; i++) {
                    int k=(i+1)%STEPS;
                    ring(buf,matrix,base,SHELL[j][i],radius,-width,alpha);
                    ring(buf,matrix,base,SHELL[j][k],radius,-width,alpha);
                    ring(buf,matrix,base,SHELL[j][k],radius,width,alpha);
                    ring(buf,matrix,base,SHELL[j][i],radius,width,alpha);
                }
            }
        }
    }

    // World-space geometry stays visible beyond the ordinary particle cutoff.
    private static void burst(BufferBuilder buf, Matrix4f m, Vec3 camera, BlockPos pos, double age) {
        Vec3 o = Vec3.atBottomCenterOf(pos).subtract(camera);
        double t = age/10, fade = (1-t)*(1-t);
        double r = 0.6 + 5.4*(1-fade);
        int phase = (int)(pos.asLong() ^ (pos.asLong() >>> 26)) & 63;
        int step = o.lengthSqr() > 80*80 ? 4 : 2;
        // Thin cyan pressure front with a wide transparent amber wake.
        for (int i=0; i<64; i+=step) {
            Vec3 a=SHELL[16][i], b=SHELL[16][(i+step)&63];
            for (int layer=0; layer<2; layer++) {
                double inner = r*(layer==0 ? 0.6 : 0.93);
                double y = layer==0 ? 0.22 : 0.38;
                int color = layer==0 ? 0xff6325 : 0x8cfbff;
                int alpha = (int)((layer==0 ? 160 : 240)*(1-t));
                vertex(buf,m,o,a,inner,y,color,0);
                vertex(buf,m,o,b,inner,y,color,0);
                vertex(buf,m,o,b,r,y+0.14,color,alpha);
                vertex(buf,m,o,a,r,y+0.14,color,alpha);
            }
        }
        // A white-hot core opens into tapered orange jets with varied heights.
        for (int i=0; i<64; i+=4) {
            int j=(i+phase)&63;
            Vec3 a=SHELL[16][j], b=SHELL[16][(j+4)&63];
            double height = (3.5+3.5*SHELL[16][(i*7+phase)&63].x+1.8)
                    * (0.35+0.65*Math.sin(Math.PI*Math.min(1, t*1.3+0.15)));
            double reach = (i%8==0 ? 0.46 : 0.82)*r;
            double base = 1.5*(1-t);
            int core = (int)(250*fade), tip = (int)(185*fade);
            vertex(buf,m,o,a,base,0.1,0xffedbf,core);
            vertex(buf,m,o,b,base,0.1,0xffedbf,core);
            vertex(buf,m,o,b,reach,height*0.62,0xff8423,tip);
            vertex(buf,m,o,a,reach,height,0xff430e,0);
        }
    }

    private static void vertex(BufferBuilder buf, Matrix4f m, Vec3 o, Vec3 d,
                               double radius, double y, int rgb, int alpha) {
        buf.vertex(m,(float)(o.x+d.x*radius),(float)(o.y+y),(float)(o.z+d.z*radius))
                .color(rgb>>16,(rgb>>8)&255,rgb&255,alpha).endVertex();
    }

    private static void point(BufferBuilder buf, Matrix4f m, Vec3 o, Vec3 d, double r, int rgb, int alpha, double distance) {
        // Highlight the silhouette for an observer outside the wave.
        if (distance > r && Math.abs(o.dot(d)+r) < distance*0.07) alpha *= 3;
        buf.vertex(m,(float)(o.x+d.x*r),(float)(o.y+d.y*r),(float)(o.z+d.z*r))
                .color(rgb>>16, (rgb>>8)&255, rgb&255, alpha).endVertex();
    }

    private static void ring(BufferBuilder buf, Matrix4f m, Vec3 o, Vec3 d, double r, double offset, int alpha) {
        buf.vertex(m,(float)(o.x+d.x*r),(float)(o.y+d.y*r+offset),(float)(o.z+d.z*r))
                .color(164,245,255,alpha).endVertex();
    }
}
