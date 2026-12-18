package dev.flyandshock;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.event.level.BlockEvent;

/** Resumable, server-thread-only work for a complete trajectory. */
final class PulseSlice {
    private static final TicketType<Integer> LOAD = TicketType.create("flyandshock_pulse", Integer::compare, 100);
    private static final int MAX_LOADS = 32;
    private static int outstanding;

    // A single budget shared by every player and dimension, not one per shot.
    static final class Budget {
        final long deadline;
        private final long terrainDeadline;
        final Set<ServerPlayer> alerted = new HashSet<>();
        int changes, remoteCredit, fastCredit, requests;
        final int lookahead;
        private final Map<ServerLevel, Map<Long, LevelChunk>> loaded = new IdentityHashMap<>();

        Budget(float averageMillis) {
            // Allow bursts on an idle server. Keep headroom for light updates and packet assembly.
            double spare = Math.max(0, Math.min(1, (44 - averageMillis) / 24));
            long start = System.nanoTime();
            deadline = start + (long)(3_000_000 + spare * 13_000_000);
            // The busy-server base allowance was often exhausted in under 1 ms.
            // Reserve time for the two large cuts, without extending explosion work.
            terrainDeadline = start + (long)(6_000_000 + spare * 10_000_000);
            changes = 1024 + (int)(spare * 15360);
            // Non-ticking chunks don't need block delta packets or mob path updates.
            // Extra throughput there never increases the cap for visible updates.
            remoteCredit = (int)(spare * spare * 8192);
            // Dense terrain edits can spend unused time without raising the tick deadline.
            fastCredit = 32768 + (int)(spare * 49152);
            requests = 2 + (int)(spare * 6);
            lookahead = 8 + (int)(spare * 16);
        }

        LevelChunk chunk(ServerLevel level, int x, int z) {
            var cache = loaded.computeIfAbsent(level, ignored -> new HashMap<>());
            long key = ChunkPos.asLong(x, z);
            if (!cache.containsKey(key)) cache.put(key, level.getChunkSource().getChunkNow(x, z));
            return cache.get(key);
        }
        // Vanilla shape propagation can synchronously fetch the chunk across a seam.
        boolean unloadedEdge(ServerLevel level, int x, int z) {
            int cx=x>>4, cz=z>>4;
            return ((x&15)==0 && chunk(level,cx-1,cz)==null)
                    || ((x&15)==15 && chunk(level,cx+1,cz)==null)
                    || ((z&15)==0 && chunk(level,cx,cz-1)==null)
                    || ((z&15)==15 && chunk(level,cx,cz+1)==null);
        }

        // Known-shape is also safe on a cut surface surrounded by inert terrain.
        // Check live neighbors, including across section seams, without loading chunks.
        boolean inertNeighbors(ServerLevel level, LevelChunk chunk, BlockPos pos) {
            int x = pos.getX(), y = pos.getY(), z = pos.getZ();
            return inert(level,chunk,x-1,y,z) && inert(level,chunk,x+1,y,z)
                    && inert(level,chunk,x,y-1,z) && inert(level,chunk,x,y+1,z)
                    && inert(level,chunk,x,y,z-1) && inert(level,chunk,x,y,z+1);
        }

        private boolean inert(ServerLevel level, LevelChunk chunk, int x, int y, int z) {
            if (level.isOutsideBuildHeight(y)) return true;
            if (chunk.getPos().x != (x>>4) || chunk.getPos().z != (z>>4)) {
                chunk = chunk(level,x>>4,z>>4);
                if (chunk == null) return false;
            }
            var section = chunk.getSection(level.getSectionIndex(y));
            return section.hasOnlyAir() || TerrainSection.inert(section.getBlockState(x&15,y&15,z&15));
        }

        boolean terrainSpent() { return changes <= 0 || System.nanoTime() >= terrainDeadline; }
        boolean spent() { return changes <= 0 || System.nanoTime() >= deadline; }
    }

    private static final class Column {
        final ChunkPos pos;
        final Deque<Work> tiles = new ArrayDeque<>();
        long renew;
        boolean started;
        Column(ChunkPos pos) { this.pos = pos; }
    }

    private static final class Work {
        final Column column;
        final PulsePlan.Tile tile;
        final boolean full;
        int row, remaining;
        short[] visited;

        Work(Column column, PulsePlan.Tile tile, boolean full) {
            this.full = full;
            this.column = column;
            this.tile = tile;
        }
    }

    private final Deque<Work> pilot = new ArrayDeque<>();
    private final Map<ChunkPos, Column> columns = new LinkedHashMap<>();
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private final PulseUpdates.Buffer buffer = new PulseUpdates.Buffer();
    private final TerrainPlan plan;
    private final java.util.function.BiConsumer<ServerPlayer, ChunkPos> onColumnDone;
    private final int id;
    private int tickets;

    PulseSlice(ServerLevel level, int id, TerrainPlan plan) {
        this(level, id, plan, null);
    }

    PulseSlice(ServerLevel level, int id, TerrainPlan plan,
               java.util.function.BiConsumer<ServerPlayer, ChunkPos> onColumnDone) {
        this.plan = plan;
        this.onColumnDone = onColumnDone;
        this.id = id;
        for (var tile : plan.tiles(level.getMinBuildHeight(), level.getMaxBuildHeight())) {
            ChunkPos pos = new ChunkPos(tile.x() >> 4, tile.z() >> 4);
            if (!level.getWorldBorder().isWithinBounds(pos)) continue;
            Column column = columns.computeIfAbsent(pos, Column::new);
            Work work = new Work(column, tile, plan.full(tile));
            column.tiles.add(work);
            if (plan.nearAxis(tile)) pilot.add(work);
        }
    }

    static void reset() { outstanding = 0; }

    void skipQueued(PulseSlice other) {
        columns.keySet().removeIf(pos -> {
            Column same = other.columns.get(pos);
            return same != null && !same.started;
        });
    }

    private void request(ServerLevel level, Column column, Budget budget) {
        if (budget.requests <= 0 || level.getGameTime() < column.renew) return;
        if (column.renew == 0) {
            if (tickets >= budget.lookahead || outstanding >= MAX_LOADS) return;
            tickets++;
            outstanding++;
        }
        column.renew = level.getGameTime() + 60;
        budget.requests--;
        level.getChunkSource().addRegionTicket(LOAD, column.pos, 0, id);
    }

    private void release(ServerLevel level, Column column) {
        if (column.renew == 0) return;
        level.getChunkSource().removeRegionTicket(LOAD, column.pos, 0, id);
        column.renew = 0;
        outstanding--;
        tickets--;
    }

    void release(ServerLevel level) {
        for (Column column : columns.values()) release(level, column);
        columns.clear();
        pilot.clear();
    }

    boolean clear(ServerPlayer p, ServerLevel level, Budget budget) {
        // Overlap generation with edits nearer to the player; cap the lookahead on dense terrain.
        if (tickets < budget.lookahead && budget.requests > 0) {
            int lookahead = budget.lookahead + 12;
            for (Column c : columns.values()) {
                if (budget.requests == 0 || budget.terrainSpent() || lookahead-- == 0) break;
                if (budget.chunk(level,c.pos.x,c.pos.z)==null) request(level,c,budget);
            }
        }
        // Open the line of sight through loaded terrain first. An unavailable
        // section simply joins the normal pass, without holding up the others.
        while (!pilot.isEmpty()) {
            if (budget.terrainSpent()) return false;
            Work work = pilot.peek();
            Column c = work.column;
            if (columns.containsKey(c.pos)) {
                var chunk = budget.chunk(level, c.pos.x, c.pos.z);
                if (chunk != null && !clearTile(p, level, chunk, work, budget, true)) return false;
            }
            work.row = work.remaining = 0;
            pilot.remove();
        }
        // Do not stall the rest of the beam behind one unavailable chunk.
        for (var it = columns.values().iterator(); it.hasNext() && !budget.terrainSpent();) {
            Column c = it.next();
            LevelChunk chunk = budget.chunk(level, c.pos.x, c.pos.z);
            if (chunk == null) {
                request(level, c, budget);
                continue;
            }
            c.started = true;
            while (!c.tiles.isEmpty()) {
                if (budget.terrainSpent() || !clearTile(p, level, chunk, c.tiles.peek(), budget, false)) return false;
                c.tiles.remove();
            }
            if (onColumnDone != null) {
                // FULL chunks can become available before their saved entities arrive.
                if (!level.areEntitiesLoaded(c.pos.toLong())) {
                    request(level, c, budget);
                    continue;
                }
                onColumnDone.accept(p, c.pos);
            }
            release(level, c);
            it.remove();
        }
        return columns.isEmpty();
    }

    private boolean clearTile(ServerPlayer p, ServerLevel level, LevelChunk chunk, Work work,
                              Budget budget, boolean central) {
        var tile = work.tile;
        var section = chunk.getSection(level.getSectionIndex(tile.y()));
        if (section.hasOnlyAir()) return true;
        work.column.started = true;
        if (central && work.visited == null) work.visited = new short[256];
        // A section can contain solid corners even after the whole beam is air.
        // Don't prepare a lighting batch until the first successful break event.
        PulseUpdates updates = null;
        boolean remote = budget.remoteCredit > 0 && !PulseUpdates.ticking(chunk);
        try {
            while (work.row < 256) {
                int row = work.row;
                int y = tile.y() + (row >> 4), z = tile.z() + (row & 15);
                int bits = work.remaining;
                work.remaining = 0;
                if (bits == 0) {
                    bits = work.full && !central ? 0xffff : plan.mask(tile.x(), y, z, central);
                    if (!central && work.visited != null) bits &= ~work.visited[row];
                }
                while (bits != 0) {
                    int local = Integer.numberOfTrailingZeros(bits);
                    bits &= bits - 1;
                    if (central) work.visited[row] |= 1 << local;
                    var state = section.getBlockState(local, y & 15, z & 15);
                    if (state.isAir()) continue;
                    int x = tile.x() + local;
                    cursor.set(x,y,z);
                    if (!level.mayInteract(p,cursor)) continue;
                    var pos = cursor.immutable();
                    boolean fast = false;
                    if (!PulseBreaks.post(new BlockEvent.BreakEvent(level,pos,state,p), budget)) {
                        if (updates == null) updates = new PulseUpdates(level, chunk, section, buffer);
                        fast = updates.remove(pos, state, work.full || plan.interior(x,y,z), budget);
                    }
                    if (fast && budget.fastCredit > 0) budget.fastCredit--;
                    else if (remote && budget.remoteCredit > 0) budget.remoteCredit--;
                    else budget.changes--;
                    if (budget.changes == 0 || (((budget.changes + budget.remoteCredit + budget.fastCredit) & 7) == 0 && budget.terrainSpent())) {
                        work.remaining = bits;
                        if (bits == 0) work.row++;
                        return false;
                    }
                }
                work.row++;
                if ((work.row & 15)==0 && budget.terrainSpent()) return false;
            }
        } finally {
            if (updates != null) updates.close();
        }
        return true;
    }
}
