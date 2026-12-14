package dev.flyandshock;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.math.Matrix4f;
import java.util.ArrayDeque;
import net.minecraft.client.Minecraft;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.phys.Vec3;

/** Shares the beam's additive draw call. Only the origin is sent over the network. */
final class SphereRenderer {
    private record Wave(Vec3 center, long start) {}
    private static final ArrayDeque<Wave> WAVES = new ArrayDeque<>();
    private static final int TRAVEL = 16, LIFE = 21, STEPS = 64;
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

    static void accept(Vec3 center) {
        var level = Minecraft.getInstance().level;
        if (level == null) return;
        if (WAVES.size() >= 12) WAVES.removeFirst();
        WAVES.addLast(new Wave(center, level.getGameTime()));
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
    }

    static void draw(BufferBuilder buf, Matrix4f matrix, Vec3 camera, double now) {
        for (Wave wave : WAVES) {
            double age = Math.max(0, now - wave.start);
            double radius = Dread.RADIUS * Math.min(1, (age + 0.1) / TRAVEL);
            double fade = Math.max(0, Math.min(1, (LIFE-age)/(LIFE-TRAVEL)));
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
