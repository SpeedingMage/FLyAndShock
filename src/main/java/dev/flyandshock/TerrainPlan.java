package dev.flyandshock;

import java.util.List;
import dev.flyandshock.PulsePlan.Tile;

interface TerrainPlan {
    List<Tile> tiles(int minY, int maxY);
    default boolean nearAxis(Tile tile) { return false; }
    default boolean full(Tile tile) { return false; }
    boolean interior(int x, int y, int z);
    int mask(int x, int y, int z, boolean pilot);
}
