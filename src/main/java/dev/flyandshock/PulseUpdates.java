package dev.flyandshock;

import java.util.ArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.BlockLightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;
import net.minecraftforge.network.PacketDistributor;

/** One section (or a partial section when yielding). Flush even on a budget return. */
final class PulseUpdates implements AutoCloseable {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private final LevelChunkSection section;
    private final Heightmap[] maps;
    private final SectionMask mask = new SectionMask();

    private final ServerLevel level;
    private final ServerChunkCache source;
    private final LevelChunk chunk;
    private final ThreadedLevelLightEngine engine;
    private final boolean batchLight;

    // Reused by successive sections of one shot. The prefix [0, changed) holds
    // committed changes, [changed, end) holds distinct, event-approved positions.
    static final class Buffer {
        final BlockPos[] positions = new BlockPos[4096];
        final BlockState[] originals = new BlockState[4096];
    }

    private final Buffer buffer;
    private int changed, end;

    PulseUpdates(ServerLevel level, LevelChunk chunk, LevelChunkSection section, Buffer buffer) {
        this.buffer = buffer;
        this.section = section;
        maps = TerrainSection.heightmaps(chunk);
        this.level = level;
        this.chunk = chunk;
        source = level.getChunkSource();
        engine = source.getLightEngine();
        // Replacements with different lighting semantics keep the standard setBlock path.
        batchLight = engine.getClass() == ThreadedLevelLightEngine.class
                && engine.getLayerListener(LightLayer.BLOCK) instanceof BlockLightEngine
                && (!level.dimensionType().hasSkyLight()
                    || engine.getLayerListener(LightLayer.SKY) instanceof SkyLightEngine);
    }

    private BlockState previous;
    private boolean simple;
    private boolean opaqueOnly = true;

    boolean remove(BlockPos pos, BlockState state, boolean interior, PulseSlice.Budget budget) {
        // The same vanilla state usually spans an entire row or section.
        if (state != previous) {
            previous = state;
            simple = TerrainSection.simple(state);
        }
        boolean known = interior && (simple || (!state.hasBlockEntity() && state.getFluidState().isEmpty()))
                || budget.unloadedEdge(level,pos.getX(),pos.getZ());
        if (simple && batchLight && !level.captureBlockSnapshots
                && (known || budget.inertNeighbors(level, chunk, pos))) {
            buffer.positions[end] = pos;
            buffer.originals[end++] = state;
            return true;
        }
        opaqueOnly = false;
        // World callbacks and block entities must see preceding terrain edits.
        flushTerrain();
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS;
        if (known) flags |= Block.UPDATE_KNOWN_SHAPE;
        int x = pos.getX() & 15, y = pos.getY(), z = pos.getZ() & 15;
        if (section.getBlockState(x, y & 15, z) != state) return false;
        if (level.captureBlockSnapshots || state.hasBlockEntity() || !state.getFluidState().isEmpty()
                || !state.isSolidRender(level, pos)) {
            // Newly ticketed chunks can still have their block entities in packed form.
            if (state.hasBlockEntity()) chunk.getBlockEntity(pos);
            level.setBlock(pos, AIR, flags);
            return false;
        }
        int deferred = flags & ~Block.UPDATE_CLIENTS;
        if (batchLight) deferred |= Block.UPDATE_SUPPRESS_LIGHT;
        if (level.setBlock(pos, AIR, deferred)) {
            mask.add(x, y & 15, z);
            buffer.positions[changed++] = pos;
            end = changed;
        }
        return false;
    }

    private void flushTerrain() {
        int start = changed;
        if (start == end) return;
        if (start == 0 && end == 4096 && unchangedSection()) {
            TerrainSection.clearAll(section);
            mask.fill();
            changed = end;
        } else {
            section.acquire();
            try {
                for (int i = start; i < end; i++) {
                    BlockPos pos = buffer.positions[i];
                    int x = pos.getX() & 15, y = pos.getY() & 15, z = pos.getZ() & 15;
                    // Listeners may replace this or an earlier block in the batch.
                    if (section.getBlockState(x, y, z) != buffer.originals[i]) continue;
                    section.setBlockState(x, y, z, AIR, false);
                    mask.add(x, y, z);
                    buffer.positions[changed++] = pos;
                }
            } finally {
                section.release();
            }
            end = changed;
        }
        if (changed == start) return;
        chunk.setUnsaved(true);
        var first = buffer.positions[start];
        if (section.hasOnlyAir()) engine.updateSectionStatus(first, true);
        if (changed - start < 256) {
            for (int i = start; i < changed; i++) {
                var pos = buffer.positions[i];
                for (Heightmap map : maps) map.update(pos.getX() & 15, pos.getY(), pos.getZ() & 15, AIR);
            }
        } else {
            TerrainSection.lowerHeights(maps, chunk, section, first.getY() & ~15);
        }
    }

    private boolean unchangedSection() {
        // A complete batch follows PulseSlice's YZX traversal, without skips.
        for (int i=0; i<4096; i++) {
            if (section.getBlockState(i&15,i>>>8,(i>>>4)&15) != buffer.originals[i]) return false;
        }
        return true;
    }

    static boolean ticking(LevelChunk chunk) {
        var status = chunk.getFullStatus();
        return status == null || status.isOrAfter(ChunkHolder.FullChunkStatus.TICKING);
    }

    @Override public void close() {
        flushTerrain();
        if (changed == 0) return;
        if (batchLight) {
            // Submit in the same per-chunk POST_UPDATE queue as vanilla checkBlock.
            // Capture the completed mask, not the chunk or any live server state.
            SectionMask edits = mask;
            boolean surfaceOnly = opaqueOnly && changed >= 256;
            BlockPos first = buffer.positions[0];
            int ox = first.getX() & ~15, oy = first.getY() & ~15, oz = first.getZ() & ~15;
            var block = (BlockLightEngine) engine.getLayerListener(LightLayer.BLOCK);
            var sky = engine.getLayerListener(LightLayer.SKY) instanceof SkyLightEngine light ? light : null;
            engine.addTask(chunk.getPos().x, chunk.getPos().z, ThreadedLevelLightEngine.TaskType.POST_UPDATE, () -> {
                for (int y=-1; y<=16; y++) for (int z=-1; z<=16; z++) {
                    int nodes = surfaceOnly ? edits.surfaceNodes(y,z) : edits.lightNodes(y,z);
                    for (int bits=nodes; bits!=0; bits &= bits-1) {
                        long pos = BlockPos.asLong(ox-1+Integer.numberOfTrailingZeros(bits), oy+y, oz+z);
                        block.checkNode(pos);
                        if (sky != null) sky.checkNode(pos);
                    }
                }
            });
        }
        if (!ticking(chunk)) return;
        syncClients();
        if (level.navigatingMobs.isEmpty()) return;
        var affected = new ArrayList<PathNavigation>();
        BlockPos first = buffer.positions[0];
        double x = (first.getX() & ~15) + 8;
        double y = (first.getY() & ~15) + 8;
        double z = (first.getZ() & ~15) + 8;
        for (var mob : level.navigatingMobs) {
            var nav = mob.getNavigation();
            var path = nav.getPath();
            if (path == null || path.isDone() || path.getNodeCount() == 0) continue;
            var end = path.getEndNode();
            if (end == null) continue;
            // Bound vanilla's midpoint sphere by the half diagonal of a section.
            double dx = (end.x + mob.getX()) * 0.5 - x;
            double dy = (end.y + mob.getY()) * 0.5 - y;
            double dz = (end.z + mob.getZ()) * 0.5 - z;
            double reach = path.getNodeCount() - path.getNextNodeIndex() + 14.0;
            if (dx*dx + dy*dy + dz*dz > reach*reach) continue;
            for (int i=0; i<changed; i++) {
                BlockPos pos = buffer.positions[i];
                if (nav.shouldRecomputePath(pos)) {
                    affected.add(nav);
                    break;
                }
            }
        }
        for (var nav : affected) nav.recomputePath();
    }

    private void syncClients() {
        if (level.players().isEmpty()) return;
        if (changed < 256 || !batchLight) {
            for (int i=0; i<changed; i++) source.blockChanged(buffer.positions[i]);
            return;
        }
        var viewers = source.chunkMap.getPlayers(chunk.getPos(), false);
        if (viewers.isEmpty()) return;
        long[] words = mask.pack();
        for (int i=0; i<changed && !section.hasOnlyAir(); i++) {
            var pos = buffer.positions[i];
            int x = pos.getX() & 15, y = pos.getY() & 15, z = pos.getZ() & 15;
            if (!section.getBlockState(x, y, z).isAir()) {
                int index = (y << 8) | (z << 4) | x;
                words[index >>> 6] &= ~(1L << (index & 63));
                source.blockChanged(pos);
            }
        }
        var update = new FlyAndShock.AirMask(chunk.getPos().x, buffer.positions[0].getY() >> 4, chunk.getPos().z, words);
        for (var viewer : viewers)
            FlyAndShock.NET.send(PacketDistributor.PLAYER.with(() -> viewer), update);
    }
}
