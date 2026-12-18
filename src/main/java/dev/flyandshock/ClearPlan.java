package dev.flyandshock;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import dev.flyandshock.PulsePlan.Tile;

/** The center is the player's position at key-down. Sample blocks at their centers. */
record ClearPlan(double x, double y, double z) implements TerrainPlan {
    static final int RADIUS = 128;
    static final int SQUARED = RADIUS * RADIUS;

    private static double square(double v) { return v*v; }
    private static int grid(double v) { return (int)Math.floor(v) & ~15; }

    @Override public List<Tile> tiles(int minY, int maxY) {
        // Include a chunk when its face touches the sphere. An entity can be
        // inside even when all block centers in that chunk are outside.
        List<Tile> result = new ArrayList<>();
        for (int i=grid(x-RADIUS); i<=grid(x+RADIUS); i+=16) {
            double dx = Math.max(0, Math.abs(i+8-x)-8);
            for (int k=grid(z-RADIUS); k<=grid(z+RADIUS); k+=16) {
                double dz = Math.max(0, Math.abs(k+8-z)-8);
                double horizontal = dx*dx + dz*dz;
                if (horizontal > SQUARED) continue;
                for (int j=Math.max(minY, grid(y-RADIUS)); j<maxY && j<=y+RADIUS; j+=16) {
                    double dy = Math.max(0, Math.abs(j+8-y)-8);
                    if (horizontal + dy*dy <= SQUARED) result.add(new Tile(i,j,k));
                }
            }
        }
        result.sort(Comparator.comparingDouble(t -> square(t.x()+8-x)+square(t.y()+8-y)+square(t.z()+8-z)));
        return result;
    }

    @Override public boolean full(Tile tile) {
        return square(Math.abs(tile.x()+8-x)+7.5) + square(Math.abs(tile.y()+8-y)+7.5)
                + square(Math.abs(tile.z()+8-z)+7.5) <= square(RADIUS-1);
    }

    @Override public boolean interior(int bx, int by, int bz) {
        return square(bx+0.5-x)+square(by+0.5-y)+square(bz+0.5-z) <= square(RADIUS-1);
    }

    @Override public int mask(int bx, int by, int bz, boolean pilot) {
        double left = SQUARED - square(by+0.5-y) - square(bz+0.5-z);
        if (left < 0) return 0;
        double dx = x - (bx + 0.5);
        if (Math.max(dx*dx, square(15-dx)) <= left) return 0xffff;
        double half = Math.sqrt(left);
        int lo = Math.max(0, (int)Math.ceil(dx-half));
        int hi = Math.min(15, (int)Math.floor(dx+half));
        return lo > hi ? 0 : (2 << hi) - (1 << lo);
    }
}
