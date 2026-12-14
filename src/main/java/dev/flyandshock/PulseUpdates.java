package dev.flyandshock;

import java.util.ArrayList;
import java.util.List;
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
import net.minecraft.world.level.lighting.BlockLightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;

/** One section (or a partial section when yielding). Flush even on a budget return. */
final class PulseUpdates implements AutoCloseable {
    private final ServerLevel level;
    private final ServerChunkCache source;
    private final LevelChunk chunk;
    private final ThreadedLevelLightEngine engine;
    private final boolean batchLight;
    private final List<BlockPos> changed = new ArrayList<>();

    PulseUpdates(ServerLevel level, LevelChunk chunk) {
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

    void remove(BlockPos pos, BlockState state, int flags) {
        if (level.captureBlockSnapshots || state.hasBlockEntity() || !state.getFluidState().isEmpty()
                || !state.isSolidRender(level, pos) || chunk.getBlockState(pos) != state) {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), flags);
            return;
        }
        // World writes, heightmaps, POI, hooks and shape propagation stay on the game thread.
        int deferred = flags & ~Block.UPDATE_CLIENTS;
        if (batchLight) deferred |= Block.UPDATE_SUPPRESS_LIGHT;
        if (level.setBlock(pos, Blocks.AIR.defaultBlockState(), deferred)) changed.add(pos);
    }

    static boolean ticking(LevelChunk chunk) {
        var status = chunk.getFullStatus();
        return status == null || status.isOrAfter(ChunkHolder.FullChunkStatus.TICKING);
    }

    @Override public void close() {
        if (changed.isEmpty()) return;
        if (batchLight) {
            // Submit in the same per-chunk POST_UPDATE queue as vanilla checkBlock.
            // Only immutable positions cross threads. Every changed cell is relit.
            BlockPos[] positions = changed.toArray(BlockPos[]::new);
            var block = engine.getLayerListener(LightLayer.BLOCK);
            var sky = engine.getLayerListener(LightLayer.SKY);
            engine.addTask(chunk.getPos().x, chunk.getPos().z, ThreadedLevelLightEngine.TaskType.POST_UPDATE, () -> {
                for (BlockPos pos : positions) {
                    block.checkBlock(pos);
                    sky.checkBlock(pos);
                }
            });
        }
        if (!ticking(chunk)) return;
        // Keep vanilla's section packet batching, but don't scan the world's mobs per voxel.
        for (BlockPos pos : changed) source.blockChanged(pos);
        if (level.navigatingMobs.isEmpty()) return;
        var affected = new ArrayList<PathNavigation>();
        BlockPos first = changed.get(0);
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
            for (BlockPos pos : changed) {
                if (nav.shouldRecomputePath(pos)) {
                    affected.add(nav);
                    break;
                }
            }
        }
        for (var nav : affected) nav.recomputePath();
    }
}
