package dev.flyandshock;

/** Shock 1.1.3 default speed anchors (blocks/tick) and impact scaling. */
final class ShockCurve {
    static final double THRESHOLD = 1.10, FIREWORK = 1.75, RIPTIDE = 3.20;
    static final int COOLDOWN = 20;
    static final boolean BREAK_BLOCKS = true;
    static final double MAX_POWER = 240.0;

    static double power(double speed) {
        if (speed <= THRESHOLD) return 0;
        if (speed <= FIREWORK) return (speed - THRESHOLD) * 40 / (FIREWORK - THRESHOLD);
        return Math.min(MAX_POWER, 40 + (speed - FIREWORK) * 120 / (RIPTIDE - FIREWORK));
    }

    static double radius(double power) { return power / 8 * 1.3; }

    // The old mod had no propulsion. Reach its two speed anchors progressively.
    static double accelerate(double speed) {
        return speed + (speed < FIREWORK ? FIREWORK / 30 : (RIPTIDE - FIREWORK) / 40);
    }
}
