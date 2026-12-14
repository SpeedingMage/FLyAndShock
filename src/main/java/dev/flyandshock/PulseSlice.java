package dev.flyandshock;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.level.BlockEvent;

/** Resumable, server-thread-only work for a complete trajectory. */
final class PulseSlice {
    private static final TicketType<Integer> LOAD = TicketType.create("flyandshock_pulse", Integer::compare, 100);
    private static final int MAX_LOADS = 32;
    private static int outstanding;

    // A single budget shared by every player and dimension, not one per shot.
    static final class Budget {
        final long deadline;
        int changes, remoteCredit, requests;
        final int lookahead;
        private final Map<ServerLevel, Map<Long, LevelChunk>> loaded = new IdentityHashMap<>();

        Budget(float averageMillis) {
            // Allow bursts on an idle server. Keep headroom for light updates and packet assembly.
            double spare = Math.max(0, Math.min(1, (44 - averageMillis) / 24));
            deadline = System.nanoTime() + (long)(3_000_000 + spare * 13_000_000);
            changes = 1024 + (int)(spare * 15360);
            // Non-ticking chunks don't need block delta packets or mob path updates.
            // Extra throughput there never increases the cap for visible updates.
            remoteCredit = (int)(spare * spare * 8192);
            requests = 1 + (int)(spare * 5);
            lookahead = 4 + (int)(spare * 20);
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
        int row, remaining;
        short[] visited;

        Work(Column column, PulsePlan.Tile tile) {
            this.column = column;
            this.tile = tile;
        }
    }

    private final Deque<Work> pilot = new ArrayDeque<>();
    private final Map<ChunkPos, Column> columns = new LinkedHashMap<>();
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private final PulsePlan plan;
    private final int id;
    private int tickets;

    PulseSlice(ServerLevel level, int id, PulsePlan plan) {
        this.plan = plan;
        this.id = id;
        for (var tile : plan.tiles(level.getMinBuildHeight(), level.getMaxBuildHeight())) {
            ChunkPos pos = new ChunkPos(tile.x() >> 4, tile.z() >> 4);
            if (!level.getWorldBorder().isWithinBounds(pos)) continue;
            Column column = columns.computeIfAbsent(pos, Column::new);
            Work work = new Work(column, tile);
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
                if (budget.requests == 0 || budget.spent() || lookahead-- == 0) break;
                if (budget.chunk(level,c.pos.x,c.pos.z)==null) request(level,c,budget);
            }
        }
        // Open the line of sight through loaded terrain first. An unavailable
        // section simply joins the normal pass, without holding up the others.
        while (!pilot.isEmpty()) {
            if (budget.spent()) return false;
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
        for (var it = columns.values().iterator(); it.hasNext() && !budget.spent();) {
            Column c = it.next();
            LevelChunk chunk = budget.chunk(level, c.pos.x, c.pos.z);
            if (chunk == null) {
                request(level, c, budget);
                continue;
            }
            c.started = true;
            while (!c.tiles.isEmpty()) {
                if (budget.spent() || !clearTile(p, level, chunk, c.tiles.peek(), budget, false)) return false;
                c.tiles.remove();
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
                    bits = plan.mask(tile.x(), y, z, central);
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
                    if (!level.getWorldBorder().isWithinBounds(cursor) || !level.mayInteract(p,cursor)) continue;
                    var pos = cursor.immutable();
                    if (remote && budget.remoteCredit > 0) budget.remoteCredit--;
                    else budget.changes--;
                    if (!MinecraftForge.EVENT_BUS.post(new BlockEvent.BreakEvent(level,pos,state,p))) {
                        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS;
                        if ((plan.interior(x,y,z) && !state.hasBlockEntity() && state.getFluidState().isEmpty())
                                || budget.unloadedEdge(level,x,z))
                            flags |= Block.UPDATE_KNOWN_SHAPE;
                        if (updates == null) updates = new PulseUpdates(level, chunk);
                        updates.remove(pos, state, flags);
                    }
                    if (budget.changes == 0 || (((budget.changes + budget.remoteCredit) & 7)==0 && budget.spent())) {
                        work.remaining = bits;
                        if (bits == 0) work.row++;
                        return false;
                    }
                }
                work.row++;
                if ((work.row & 15)==0 && budget.spent()) return false;
            }
        } finally {
            if (updates != null) updates.close();
        }
        return true;
    }
}
