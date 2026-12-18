package dev.flyandshock;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.level.BlockEvent;

/** One sorted list drives both the visual wave and the delayed terrain edits. */
final class DreadBlasts {
    private static final ArrayDeque<DreadBlasts> ACTIVE = new ArrayDeque<>();
    private final ServerLevel level;
    private final ServerPlayer owner;
    private final Vec3 origin;
    private final long start;
    private final FlyAndShock.Sphere wave;
    private int next;

    private DreadBlasts(ServerPlayer player, FlyAndShock.Sphere wave) {
        owner = player;
        level = (ServerLevel) player.level;
        origin = player.position();
        start = level.getGameTime();
        this.wave = wave;
    }

    static FlyAndShock.Sphere start(ServerPlayer player) {
        ServerLevel level = (ServerLevel) player.level;
        Vec3 center = player.getBoundingBox().getCenter();
        var wave = new FlyAndShock.Sphere(center, plan(level, player.position(), center, level.random));
        ACTIVE.addLast(new DreadBlasts(player, wave));
        return wave;
    }

    static List<BlockPos> plan(ServerLevel level, Vec3 origin, Vec3 center, RandomSource random) {
        var sites = new ArrayList<BlockPos>();
        // Jitter a polar grid. More sites on the longer outer rings, with a gap
        // between adjacent bands so two shallow craters can't excavate a shaft.
        for (int band = 0; band < 8; band++) {
            int count = 4 + band;
            double rotation = random.nextDouble() * 2 * Math.PI;
            for (int i = 0; i < count; i++) {
                double angle = rotation + (i + random.nextDouble()*0.55) * 2*Math.PI/count;
                double r = 6 + band*16 + random.nextDouble()*8;
                BlockPos pos = new BlockPos(origin.x+r*Math.cos(angle), origin.y, origin.z+r*Math.sin(angle));
                if (!level.getWorldBorder().isWithinBounds(pos)) continue;
                sites.add(surface(level, origin, pos));
            }
        }
        sites.sort(Comparator.comparingDouble(p -> Vec3.atBottomCenterOf(p).distanceToSqr(center)));
        return List.copyOf(sites);
    }

    // Search the local floor or hillside, stopping at the spherical boundary.
    // Empty sky and missing chunks get a visual airburst without a load request.
    private static BlockPos surface(ServerLevel level, Vec3 origin, BlockPos pos) {
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) return pos;
        boolean inside = !open(chunk.getBlockState(pos));
        BlockPos.MutableBlockPos cursor = pos.mutable();
        while (true) {
            cursor.move(0, inside ? 1 : -1, 0);
            if (level.isOutsideBuildHeight(cursor)
                    || !cursor.closerToCenterThan(origin, Dread.RADIUS)) return pos;
            if (open(chunk.getBlockState(cursor)) == inside)
                return inside ? cursor.immutable() : cursor.above();
        }
    }

    private static boolean open(BlockState state) {
        return state.getMaterial().isReplaceable() && state.getFluidState().isEmpty() && !state.hasBlockEntity();
    }

    static void reset() { ACTIVE.clear(); }

    static void drain(PulseSlice.Budget budget) {
        // At most eight sites per server tick, round-robin across players.
        int remaining = 8;
        for (int waves=ACTIVE.size(); waves>0 && remaining>0; waves--) {
            DreadBlasts b = ACTIVE.removeFirst();
            if (b.owner.isRemoved() || b.owner.level != b.level || !b.owner.isAlive()) continue;
            long age = b.level.getGameTime() - b.start;
            while (b.next < b.wave.sites().size() && b.wave.arrival(b.next) <= age
                    && remaining > 0 && budget.changes >= 31 && !budget.spent()) {
                crater(b.level, b.owner, b.origin, b.wave.sites().get(b.next++), budget);
                remaining--;
            }
            if (b.next < b.wave.sites().size() && age <= 30) ACTIVE.addLast(b);
        }
    }

    // 13 columns, at most 31 edits. Damage and knockback are handled once by Dread.
    static void crater(ServerLevel level, ServerPlayer owner, Vec3 origin, BlockPos site, PulseSlice.Budget budget) {
        var center = budget.chunk(level, site.getX() >> 4, site.getZ() >> 4);
        if (center == null || !open(center.getBlockState(site))
                || open(center.getBlockState(site.below()))) return;
        for (int x=-2; x<=2; x++) for (int z=-2; z<=2; z++) {
            int d2 = x*x + z*z;
            if (d2 > 4) continue;
            BlockPos top = site.offset(x, -1, z);
            var chunk = budget.chunk(level, top.getX() >> 4, top.getZ() >> 4);
            if (chunk == null || !level.getWorldBorder().isWithinBounds(top)
                    || !open(chunk.getBlockState(top.above()))) continue;
            int depth = d2 <= 1 ? 3 : 2;
            for (int i=0; i<depth; i++) {
                BlockPos pos = top.below(i);
                if (level.isOutsideBuildHeight(pos) || !pos.closerToCenterThan(origin, Dread.RADIUS)) break;
                var state = chunk.getBlockState(pos);
                if (state.isAir()) break;
                float hardness = state.getDestroySpeed(level, pos);
                if (hardness < 0 || hardness > 3 || state.hasBlockEntity()
                        || !state.getFluidState().isEmpty() || !level.mayInteract(owner, pos)) break;
                budget.changes--;
                if (MinecraftForge.EVENT_BUS.post(new BlockEvent.BreakEvent(level, pos, state, owner))
                        || chunk.getBlockState(pos) != state) break;
                int flags = Block.UPDATE_ALL | Block.UPDATE_SUPPRESS_DROPS;
                if (budget.unloadedEdge(level, pos.getX(), pos.getZ()))
                    flags = Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS | Block.UPDATE_KNOWN_SHAPE;
                if (!level.setBlock(pos, Blocks.AIR.defaultBlockState(), flags)) break;
            }
        }
    }
}
