package com.fastasyncworldedit.core.util;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.world.block.BaseBlock;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.block.BlockTypes;
import com.sk89q.worldedit.world.block.BlockTypesCache;

import java.util.HashMap;
import java.util.Map;

/**
 * Scales the blocks of a cuboid. Whole factors repeat each block exactly (lossless and reversible); other factors map
 * each new block to the source blocks it covers, keeping the most common one (non-air wins ties).
 */
public final class RegionScaler {

    private RegionScaler() {
    }

    /** New length of an axis of {@code length} blocks scaled by {@code factor}: exact for whole factors, at least 1. */
    public static int scaledLength(int length, double factor) {
        return (int) Math.max(1, Math.round(length * factor));
    }

    /** First source index covered by target index {@code t}, when {@code n} source blocks become {@code m}. */
    public static int sourceStart(int t, int n, int m) {
        return (int) ((long) t * n / m);
    }

    /** Exclusive end of the source indices covered by target index {@code t}. */
    public static int sourceEnd(int t, int n, int m) {
        return Math.max(sourceStart(t, n, m) + 1, (int) ((long) (t + 1) * n / m));
    }

    /**
     * Where the scaled axis starts. {@code grow} is +1 to keep the minimum side and grow towards +, -1 to keep the
     * maximum side, 0 to spread the difference on both sides.
     */
    public static int scaledMin(int min, int n, int m, int grow) {
        if (grow > 0) {
            return min;
        }
        if (grow < 0) {
            return min + n - m;
        }
        return min + Math.floorDiv(n - m, 2);
    }

    /**
     * Scale {@code region} into the cuboid starting at {@code newMin} with size {@code newSize}, clearing old blocks
     * the new cuboid does not cover.
     */
    public static void scale(EditSession editSession, CuboidRegion region, BlockVector3 newMin, BlockVector3 newSize)
            throws WorldEditException {
        BlockVector3 min = region.getMinimumPoint();
        BlockVector3 size = region.getMaximumPoint().subtract(min).add(1, 1, 1);
        int nx = size.x();
        int ny = size.y();
        int nz = size.z();
        long volume = (long) nx * ny * nz;
        if (volume > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Selection too large to scale");
        }
        // read everything first: the scaled copy overlaps the original
        char[] source = new char[(int) volume];
        Map<Integer, BaseBlock> withNbt = new HashMap<>();
        int i = 0;
        for (int y = 0; y < ny; y++) {
            for (int z = 0; z < nz; z++) {
                for (int x = 0; x < nx; x++, i++) {
                    BaseBlock block = editSession.getFullBlock(min.x() + x, min.y() + y, min.z() + z);
                    source[i] = block.toImmutableState().getOrdinalChar();
                    if (block.getNbtReference() != null) {
                        withNbt.put(i, block);
                    }
                }
            }
        }

        int mx = newSize.x();
        int my = newSize.y();
        int mz = newSize.z();
        Map<Character, Integer> counts = new HashMap<>();
        for (int ty = 0; ty < my; ty++) {
            int y0 = sourceStart(ty, ny, my);
            int y1 = sourceEnd(ty, ny, my);
            for (int tz = 0; tz < mz; tz++) {
                int z0 = sourceStart(tz, nz, mz);
                int z1 = sourceEnd(tz, nz, mz);
                for (int tx = 0; tx < mx; tx++) {
                    int x0 = sourceStart(tx, nx, mx);
                    int x1 = sourceEnd(tx, nx, mx);
                    int index = pick(source, nx, nz, x0, x1, y0, y1, z0, z1, counts);
                    BaseBlock nbt = withNbt.get(index);
                    int x = newMin.x() + tx;
                    int y = newMin.y() + ty;
                    int z = newMin.z() + tz;
                    if (nbt != null) {
                        editSession.setBlock(x, y, z, nbt);
                    } else {
                        editSession.setBlock(x, y, z, BlockTypesCache.states[source[index]]);
                    }
                }
            }
        }

        BlockVector3 newMax = newMin.add(newSize).subtract(1, 1, 1);
        BlockState air = BlockTypes.AIR.getDefaultState();
        for (int y = 0; y < ny; y++) {
            for (int z = 0; z < nz; z++) {
                for (int x = 0; x < nx; x++) {
                    BlockVector3 pos = min.add(x, y, z);
                    if (!pos.containedWithin(newMin, newMax)) {
                        editSession.setBlock(pos.x(), pos.y(), pos.z(), air);
                    }
                }
            }
        }
    }

    /** Source index of the most common block in the box, non-air winning ties. */
    private static int pick(
            char[] source, int nx, int nz, int x0, int x1, int y0, int y1, int z0, int z1,
            Map<Character, Integer> counts
    ) {
        int first = (y0 * nz + z0) * nx + x0;
        if (x1 - x0 == 1 && y1 - y0 == 1 && z1 - z0 == 1) {
            return first;
        }
        counts.clear();
        int best = first;
        int bestCount = 0;
        for (int y = y0; y < y1; y++) {
            for (int z = z0; z < z1; z++) {
                for (int x = x0; x < x1; x++) {
                    int index = (y * nz + z) * nx + x;
                    int count = counts.merge(source[index], 1, Integer::sum);
                    boolean air = isAir(source[index]);
                    if (count > bestCount || count == bestCount && isAir(source[best]) && !air) {
                        best = index;
                        bestCount = count;
                    }
                }
            }
        }
        return best;
    }

    private static boolean isAir(char ordinal) {
        return BlockTypesCache.states[ordinal].getBlockType().getMaterial().isAir();
    }

}
