package dev.flyandshock;

/** Visits each voxel once, from the centre out, without allocating a list of positions. */
final class ShellCursor {
    int x, y, z, shell;

    void advance() {
        z += Math.abs(x) == shell || Math.abs(y) == shell ? 1 : 2 * shell;
        if (z <= shell) return;
        z = -shell;
        if (++y <= shell) return;
        y = -shell;
        if (++x <= shell) return;
        shell++;
        x = y = z = -shell;
    }
}
