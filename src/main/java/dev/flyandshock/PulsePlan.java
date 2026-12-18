package dev.flyandshock;

import java.util.*;

/** Geometry only. Partition the whole beam into disjoint 16-cube sections once. */
record PulsePlan(double ox, double oy, double oz, double dx, double dy, double dz) implements TerrainPlan {
    record Tile(int x, int y, int z) {}
    private static final double HALF_DIAGONAL = 7.5 * Math.sqrt(3);
    static final int PILOT_RADIUS = 3;
    private static final double LIMIT = Cylinder.RADIUS + HALF_DIAGONAL;

    @Override public List<Tile> tiles(int minY, int maxY) {
        double reach = 7.5*(Math.abs(dx)+Math.abs(dy)+Math.abs(dz))+1e-8;
        Set<Tile> found = new LinkedHashSet<>();
        // Short boxes keep the candidate count linear even on a long diagonal.
        for (int t = 0; t < Cylinder.LENGTH; t += 16) {
            double x = ox + (t + 8)*dx, y = oy + (t + 8)*dy, z = oz + (t + 8)*dz;
            double ex = extent(dx), ey = extent(dy), ez = extent(dz);
            for (int i = grid(x-ex); i <= grid(x+ex); i+=16)
                for (int k = grid(z-ez); k <= grid(z+ez); k+=16)
                    for (int j = Math.max(minY,grid(y-ey)); j < maxY && j <= grid(y+ey); j+=16) {
                        double a=i+8-ox, b=j+8-oy, c=k+8-oz;
                        double u = a*dx+b*dy+c*dz;
                        if (u < -reach || u > Cylinder.LENGTH+reach) continue;
                        double r2 = a*a+b*b+c*c-u*u;
                        if (r2 > LIMIT*LIMIT+1e-8) continue;
                        // A separating plane normal to the radial direction excludes
                        // edge sections without ever requesting their parent chunk.
                        double support = 7.5*(Math.abs(a-u*dx)+Math.abs(b-u*dy)+Math.abs(c-u*dz));
                        if (r2 > Cylinder.RADIUS*Math.sqrt(Math.max(0,r2)) + support + 1e-7) continue;
                        found.add(new Tile(i,j,k));
                    }
        }
        List<Tile> result = new ArrayList<>(found);
        result.sort(Comparator.comparingDouble(this::priority));
        return result;
    }

    private static int grid(double x) { return ((int)Math.floor(x)) & ~15; }
    private static double extent(double d) {
        return Math.abs(d)*8 + Cylinder.RADIUS*Math.sqrt(Math.max(0,1-d*d)) + 1e-8;
    }

    private double priority(Tile tile) {
        double a=tile.x+8-ox, b=tile.y+8-oy, c=tile.z+8-oz;
        double u=a*dx+b*dy+c*dz;
        // Bias work toward the central line, opening a visible passage early.
        return Math.max(0,u) + Math.sqrt(Math.max(0,a*a+b*b+c*c-u*u));
    }

    @Override public boolean nearAxis(Tile tile) {
        double a=tile.x+8-ox, b=tile.y+8-oy, c=tile.z+8-oz;
        double u=a*dx+b*dy+c*dz;
        double limit = PILOT_RADIUS + HALF_DIAGONAL;
        return a*a+b*b+c*c-u*u <= limit*limit+1e-8;
    }

    @Override public boolean full(Tile tile) {
        // The shrunken cylinder is convex, so eight corners suffice.
        for (int corner=0; corner<8; corner++)
            if (!interior(tile.x + (corner&1)*15, tile.y + ((corner>>1)&1)*15,
                    tile.z + ((corner>>2)&1)*15)) return false;
        return true;
    }

    boolean contains(int x, int y, int z) {
        return contains(x, y, z, Cylinder.RADIUS);
    }

    private boolean contains(int x, int y, int z, int radius) {
        double a=x+0.5-ox, b=y+0.5-oy, c=z+0.5-oz;
        double t=a*dx+b*dy+c*dz;
        return t>=-1e-9 && t<=Cylinder.LENGTH+1e-9
                && a*a+b*b+c*c-t*t <= radius*radius+1e-8;
    }

    @Override public boolean interior(int x, int y, int z) {
        double a=x+0.5-ox, b=y+0.5-oy, c=z+0.5-oz;
        double t=a*dx+b*dy+c*dz;
        return t>=1 && t<=Cylinder.LENGTH-1 && a*a+b*b+c*c-t*t <= (Cylinder.RADIUS-1)*(Cylinder.RADIUS-1);
    }

    // A cylinder is convex. A row has at most one contiguous interval.
    // Return the 16 local X coordinates as a bit mask so the second pass can omit
    // the exact cells already checked, including protected or cancelled blocks.
    @Override public int mask(int x, int y, int z, boolean pilot) {
        int radius = pilot ? PILOT_RADIUS : Cylinder.RADIUS;
        // Projection cannot increase distances. Reject entire rows more than
        // half a row away, then check exact endpoints on the remaining rows.
        double a=x+8-ox, b=y+0.5-oy, c=z+0.5-oz;
        double t=a*dx+b*dy+c*dz;
        double reach=7.5*Math.abs(dx)+1e-8;
        if (t < -reach || t > Cylinder.LENGTH+reach) return 0;
        double r2 = a*a+b*b+c*c-t*t;
        if (r2 > (radius+7.5)*(radius+7.5)+1e-7) return 0;
        if (!pilot && t >= reach && t <= Cylinder.LENGTH-reach
                && r2 < (radius-7.5)*(radius-7.5)-1e-7) return 0xffff;
        // Perpendicular rows have a constant axial coordinate.
        if (dx == 0) {
            if (t < -1e-9 || t > Cylinder.LENGTH+1e-9) return 0;
            double span2 = radius*radius + 1e-8 - (b*b+c*c-t*t);
            if (span2 < 0) return 0;
            double extent = Math.sqrt(span2);
            int lo = Math.max(0, (int)Math.ceil(7.5-a-extent));
            int hi = Math.min(15, (int)Math.floor(7.5-a+extent));
            return lo > hi ? 0 : (2 << hi) - (1 << lo);
        }
        int first=0, last=16;
        while (first<16 && !contains(x+first,y,z,radius)) first++;
        if (first==16) return 0;
        while (last>first+1 && !contains(x+last-1,y,z,radius)) last--;
        return (1 << last) - (1 << first);
    }
}
