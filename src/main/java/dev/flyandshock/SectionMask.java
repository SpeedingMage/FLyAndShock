package dev.flyandshock;

/** Local index is YZX, four X rows per network word. */
final class SectionMask {
    private final int[] rows = new int[256];

    void add(int x, int y, int z) {
        rows[(y << 4) | z] |= 1 << x;
    }

    void fill() {
        java.util.Arrays.fill(rows, 0xffff);
    }

    long[] pack() {
        long[] words = new long[64];
        for (int row=0; row<256; row++)
            words[row >>> 2] |= (long)rows[row] << ((row & 3) << 4);
        return words;
    }

    // Union of all vanilla checkBlock crosses. Bits 0..17 represent x=-1..16,
    // including the one-cell halo in the neighboring sections.
    int lightNodes(int y, int z) {
        int center = row(y,z);
        return center | (center << 2)
                | ((center | row(y-1,z) | row(y+1,z) | row(y,z-1) | row(y,z+1)) << 1);
    }

    // In a batch of opaque, non-emitting terrain, light can only enter from
    // the exposed faces. Vanilla propagation will visit any newly lit interior.
    // Always retain both sides of section seams, including the sky entry plane.
    int surfaceNodes(int y, int z) {
        int mask = row(y,z);
        int inner = mask & (mask<<1) & (mask>>>1)
                & row(y-1,z) & row(y+1,z) & row(y,z-1) & row(y,z+1);
        return lightNodes(y,z) & ~(inner<<1);
    }

    private int row(int y, int z) {
        return ((y | z) & ~15) == 0 ? rows[(y << 4) | z] : 0;
    }
}
