package dev.flyandshock;

import io.netty.buffer.Unpooled;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.Heightmap;

/** Common server and client writes for verified, ordinary terrain only. */
final class TerrainSection {
    private TerrainSection() {}

    // Only ordinary terrain with no removal callbacks, POI, block entity or fluid.
    // Other states retain Level.setBlock and normal Forge lifecycle hooks.
    private static final Set<Block> TERRAIN = Set.of(
            Blocks.STONE, Blocks.DEEPSLATE, Blocks.GRANITE, Blocks.DIORITE, Blocks.ANDESITE,
            Blocks.BEDROCK, Blocks.TUFF, Blocks.CALCITE, Blocks.DIRT, Blocks.GRASS_BLOCK,
            Blocks.COARSE_DIRT, Blocks.PODZOL, Blocks.SAND, Blocks.RED_SAND, Blocks.GRAVEL,
            Blocks.CLAY, Blocks.SANDSTONE, Blocks.RED_SANDSTONE, Blocks.TERRACOTTA,
            Blocks.NETHERRACK, Blocks.BLACKSTONE, Blocks.BASALT, Blocks.END_STONE,
            Blocks.COAL_ORE, Blocks.DEEPSLATE_COAL_ORE, Blocks.COPPER_ORE, Blocks.DEEPSLATE_COPPER_ORE,
            Blocks.IRON_ORE, Blocks.DEEPSLATE_IRON_ORE, Blocks.GOLD_ORE, Blocks.DEEPSLATE_GOLD_ORE,
            Blocks.LAPIS_ORE, Blocks.DEEPSLATE_LAPIS_ORE, Blocks.DIAMOND_ORE, Blocks.DEEPSLATE_DIAMOND_ORE,
            Blocks.EMERALD_ORE, Blocks.DEEPSLATE_EMERALD_ORE, Blocks.NETHER_QUARTZ_ORE,
            Blocks.NETHER_GOLD_ORE, Blocks.ANCIENT_DEBRIS);
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    static boolean simple(BlockState state) {
        return TERRAIN.contains(state.getBlock()) && !state.hasBlockEntity() && state.getFluidState().isEmpty();
    }

    static boolean inert(BlockState state) {
        // Gravity and snowy blocks can react to a change in their support/cover.
        var block = state.getBlock();
        return block == Blocks.AIR || block == Blocks.CAVE_AIR || block == Blocks.VOID_AIR
                || (block != Blocks.GRAVEL && block != Blocks.SAND && block != Blocks.RED_SAND
                    && block != Blocks.GRASS_BLOCK && block != Blocks.PODZOL && simple(state));
    }

    private static final Heightmap.Types[] TYPES = {
            Heightmap.Types.WORLD_SURFACE, Heightmap.Types.OCEAN_FLOOR,
            Heightmap.Types.MOTION_BLOCKING, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES
    };

    static Heightmap[] heightmaps(LevelChunk chunk) {
        var maps = new Heightmap[TYPES.length];
        for (int i=0; i<TYPES.length; i++) maps[i] = chunk.getOrCreateHeightmapUnprimed(TYPES[i]);
        return maps;
    }

    // Only air was written. Walk down once for the four heightmaps, skipping
    // empty sections. Water, leaves, etc. still use each map's own predicate.
    static void lowerHeights(Heightmap[] maps, LevelChunk chunk, LevelChunkSection section, int base) {
        int floor = chunk.getMinBuildHeight();
        int below = base - 1;
        while (below >= floor && chunk.getSection(chunk.getSectionIndex(below)).hasOnlyAir()) below -= 16;
        for (int z=0; z<16; z++) for (int x=0; x<16; x++) {
            int pending = 0, y = below;
            for (int i=0; i<maps.length; i++) {
                int top = maps[i].getFirstAvailable(x,z) - 1;
                if ((top & ~15) != base || !section.getBlockState(x,top&15,z).isAir()) continue;
                pending |= 1 << i;
                if (!section.hasOnlyAir()) y = Math.max(y,top-1);
            }
            while (pending != 0 && y >= floor) {
                var layer = y >= base ? section : chunk.getSection(chunk.getSectionIndex(y));
                if (layer.hasOnlyAir()) {
                    y = (y & ~15) - 1;
                    continue;
                }
                var state = layer.getBlockState(x,y&15,z);
                if (!state.isAir()) {
                    for (int bits = pending; bits != 0; bits &= bits-1) {
                        int i = Integer.numberOfTrailingZeros(bits);
                        if (TYPES[i].isOpaque().test(state)) {
                            maps[i].setHeight(x,z,y+1);
                            pending &= ~(1<<i);
                        }
                    }
                }
                y--;
            }
            for (; pending!=0; pending &= pending-1)
                maps[Integer.numberOfTrailingZeros(pending)].setHeight(x,z,floor);
        }
    }

    // Keep the section object and biome container. Use the game's own
    // singleton palette encoding and recalculate the random tick counts.
    static void clearAll(LevelChunkSection section) {
        var buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(EmptyPalette.BYTES));
        try {
            section.getStates().read(buf);
        } finally {
            buf.release();
        }
        section.recalcBlockCounts();
    }

    private static final class EmptyPalette {
        static final byte[] BYTES = encode();

        private static byte[] encode() {
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES)
                        .write(buf);
                byte[] data = new byte[buf.readableBytes()];
                buf.readBytes(data);
                return data;
            } finally {
                buf.release();
            }
        }
    }

    // Caller has reconciled predictions and checked the whole palette.
    static void applyMask(LevelChunk chunk, LevelChunkSection section, int base, long[] words) {
        if (section.hasOnlyAir()) return;
        boolean full = true;
        for (long bits : words) {
            if (bits != -1L) { full = false; break; }
        }
        if (full) {
            clearAll(section);
        } else {
            section.acquire();
            try {
                for (int w=0; w<words.length; w++) {
                    for (long bits=words[w]; bits!=0; bits &= bits-1) {
                        int i = (w << 6) + Long.numberOfTrailingZeros(bits);
                        section.setBlockState(i&15, i>>>8, (i>>>4)&15, AIR, false);
                    }
                }
            } finally {
                section.release();
            }
        }
        lowerHeights(heightmaps(chunk), chunk, section, base);
        chunk.setUnsaved(true);
        if (section.hasOnlyAir()) {
            var pos = new BlockPos(chunk.getPos().getMinBlockX(), base, chunk.getPos().getMinBlockZ());
            chunk.getLevel().getChunkSource().getLightEngine().updateSectionStatus(pos, true);
        }
    }
}
