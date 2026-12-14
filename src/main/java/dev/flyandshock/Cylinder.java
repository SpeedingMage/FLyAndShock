package dev.flyandshock;

/** Flat ends. Intervals share a boundary, assigned to the later slice. */
final class Cylinder {
    static final int LENGTH = 512, RADIUS = 24, STEP = 128;

    static final double BLAST_REACH = 48;
    static final float MAX_DAMAGE = 1500, CORE_DAMAGE = 30000;

    static int burnSeconds(double strength) {
        return strength <= 0 ? 0 : (int)Math.ceil(15 * strength);
    }

    static boolean owns(double t, int start) {
        return t >= start - 1e-9 && t <= LENGTH + 1e-9
                && (t < start + STEP - 1e-9 || start + STEP == LENGTH);
    }

    // Distance to the nearest point of the finite solid cylinder, including both caps.
    static double falloff(double t, double radius) {
        double axial = Math.max(0, Math.max(-t, t - LENGTH));
        double radial = Math.max(0, radius - RADIUS);
        return Math.max(0, 1 - Math.hypot(axial, radial) / BLAST_REACH);
    }

    static boolean contains(double x, double y, double z, double dx, double dy, double dz, int start) {
        double t = x * dx + y * dy + z * dz;
        if (!owns(t, start)) return false;
        return x*x + y*y + z*z - t*t <= RADIUS*RADIUS + 1e-8;
    }
}
