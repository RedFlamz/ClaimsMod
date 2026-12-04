package dev.claimsmap;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable spatial index of claim shapes (512-block grid per dimension). Built on the fetcher thread so the
 * client thread only has to swap a reference when new data arrives.
 */
public final class ClaimIndex {
    public static final int CELL_SHIFT = 9;
    private static final int LARGE_SHAPE = 8192; // shapes wider than this skip the grid

    public static final ClaimIndex EMPTY = build(List.of());

    final List<ClaimShape> all;
    final Map<ResourceKey<Level>, Map<Long, List<ClaimShape>>> grid;
    final Map<ResourceKey<Level>, List<ClaimShape>> large;
    final Set<String> keys;

    private ClaimIndex(List<ClaimShape> all, Map<ResourceKey<Level>, Map<Long, List<ClaimShape>>> grid,
                       Map<ResourceKey<Level>, List<ClaimShape>> large, Set<String> keys) {
        this.all = all;
        this.grid = grid;
        this.large = large;
        this.keys = keys;
    }

    public int size() {
        return all.size();
    }

    /** Shapes too large for the grid in {@code dim} (checked against every view). */
    public List<ClaimShape> large(ResourceKey<Level> dim) {
        return large.getOrDefault(dim, List.of());
    }

    /**
     * Calls {@code out} once for every shape whose box overlaps [x1, x2) x [z1, z2). A shape stored in several
     * cells is reported only from the first cell of the box that it touches, so no de-duplication set is needed.
     */
    public void forEachInBox(ResourceKey<Level> dim, int x1, int z1, int x2, int z2, java.util.function.Consumer<ClaimShape> out) {
        for (ClaimShape s : large(dim)) {
            if (s.maxX() > x1 && s.minX() < x2 && s.maxZ() > z1 && s.minZ() < z2) out.accept(s);
        }
        Map<Long, List<ClaimShape>> dimGrid = grid.get(dim);
        if (dimGrid == null) return;
        int cx1 = x1 >> CELL_SHIFT, cx2 = (x2 - 1) >> CELL_SHIFT, cz1 = z1 >> CELL_SHIFT, cz2 = (z2 - 1) >> CELL_SHIFT;
        long cells = (long) (cx2 - cx1 + 1) * (cz2 - cz1 + 1);
        if (cells > dimGrid.size()) {
            for (Map.Entry<Long, List<ClaimShape>> e : dimGrid.entrySet()) {
                long k = e.getKey();
                emitCell((int) (k >> 32), (int) k, e.getValue(), x1, z1, x2, z2, out);
            }
        } else {
            for (int cx = cx1; cx <= cx2; cx++) {
                for (int cz = cz1; cz <= cz2; cz++) {
                    List<ClaimShape> l = dimGrid.get(cellKey(cx, cz));
                    if (l != null) emitCell(cx, cz, l, x1, z1, x2, z2, out);
                }
            }
        }
    }

    private static void emitCell(int cx, int cz, List<ClaimShape> list, int x1, int z1, int x2, int z2,
                                 java.util.function.Consumer<ClaimShape> out) {
        for (ClaimShape s : list) {
            if (s.maxX() <= x1 || s.minX() >= x2 || s.maxZ() <= z1 || s.minZ() >= z2) continue;
            // owner cell = the cell holding the top-left corner of (shape box ∩ query box)
            if ((Math.max(s.minX(), x1) >> CELL_SHIFT) != cx || (Math.max(s.minZ(), z1) >> CELL_SHIFT) != cz) continue;
            out.accept(s);
        }
    }

    /** Shapes touching the 512-block grid cell (cx, cz) - the same grid as map regions. */
    public List<ClaimShape> cell(ResourceKey<Level> dim, int cx, int cz) {
        Map<Long, List<ClaimShape>> dimGrid = grid.get(dim);
        if (dimGrid == null) return List.of();
        return dimGrid.getOrDefault(cellKey(cx, cz), List.of());
    }

    public static ClaimIndex build(List<ClaimShape> shapes) {
        Map<ResourceKey<Level>, Map<Long, List<ClaimShape>>> grid = new HashMap<>();
        Map<ResourceKey<Level>, List<ClaimShape>> large = new HashMap<>();
        Set<String> keys = new HashSet<>(shapes.size() * 2);
        for (ClaimShape s : shapes) {
            keys.add(s.key());
            if (s.maxX() - s.minX() > LARGE_SHAPE || s.maxZ() - s.minZ() > LARGE_SHAPE) {
                large.computeIfAbsent(s.dimension(), k -> new ArrayList<>()).add(s);
                continue;
            }
            Map<Long, List<ClaimShape>> dimGrid = grid.computeIfAbsent(s.dimension(), k -> new HashMap<>());
            for (int cx = s.minX() >> CELL_SHIFT; cx <= s.maxX() >> CELL_SHIFT; cx++) {
                for (int cz = s.minZ() >> CELL_SHIFT; cz <= s.maxZ() >> CELL_SHIFT; cz++) {
                    dimGrid.computeIfAbsent(cellKey(cx, cz), k -> new ArrayList<>()).add(s);
                }
            }
        }
        return new ClaimIndex(List.copyOf(shapes), grid, large, keys);
    }

    static long cellKey(int cx, int cz) {
        return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
    }
}
