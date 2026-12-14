package dev.flyandshock;

final class Controls {
    static final int INTERVAL = 10;
    private static final int DOUBLE_TAP = 7;
    private int nextShot, firstTap = -1;

    static boolean modFlight(boolean flying, boolean elytra) {
        return !flying && !elytra;
    }

    // Called after vanilla has processed this tick's jump input. Permission to fly
    // does not imply active flight. Never reuse the key that just disabled hover.
    static boolean start(boolean pressed, boolean groundedBeforeMove, boolean flyingBefore,
                         boolean flyingNow, boolean usingElytra) {
        return pressed && !groundedBeforeMove && !flyingBefore && modFlight(flyingNow, usingElytra);
    }

    void clearTaps() { firstTap = -1; }

    void reset() { clearTaps(); nextShot = 0; }

    boolean fire(int tick, boolean down) {
        if (!down || tick < nextShot) return false;
        nextShot = tick + INTERVAL;
        return true;
    }

    boolean cancel(int tick, boolean flying, boolean pressed) {
        if (!flying) firstTap = -1;
        if (!flying || !pressed) return false;
        if (firstTap >= 0 && tick - firstTap <= DOUBLE_TAP) {
            firstTap = -1;
            return true;
        }
        firstTap = tick;
        return false;
    }
}
