package dev.claimsmap.xaero;

import dev.claimsmap.ClaimData;
import dev.claimsmap.ClaimIndex;
import dev.claimsmap.ClaimShape;
import dev.claimsmap.ClaimsConfig;
import dev.claimsmap.fill.FillAreas;
import dev.claimsmap.fill.FillStore;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

public final class XaeroClaimRenderer {
    // Xaero map regions are 512 blocks which matches the claim index grid
    private static final int REGION_SHIFT = ClaimIndex.CELL_SHIFT;
    private static final int R = 512;
    private static final int M = 18;
    private static final int MAX_CACHED_REGIONS = 16384;

    private record RegionInfo(int stamp, long[] claimChunks, boolean hasClaims, int claimHash,
                              List<FillStore.FillArea> fills, long[] fillChunks) {
        boolean claimChunk(int i) {
            return (claimChunks[i >> 6] & (1L << (i & 63))) != 0;
        }

        boolean fillChunk(int i) {
            return (fillChunks[i >> 6] & (1L << (i & 63))) != 0;
        }
    }

    private record RegionKey(ResourceKey<Level> dim, int rx, int rz, boolean minimap) {
    }

    private static final ConcurrentHashMap<RegionKey, RegionInfo> REGIONS = new ConcurrentHashMap<>();
    private static final long[] NO_CHUNKS = new long[16];

    private XaeroClaimRenderer() {
    }

    private static boolean claimsOn(boolean minimap) {
        ClaimsConfig cfg = ClaimsConfig.get();
        return cfg.showClaims && ClaimData.hasMap() && (!minimap || cfg.showOnMinimap);
    }

    private static boolean fillsOn(boolean minimap) {
        return !minimap && ClaimsConfig.get().showFills && ClaimData.hasMap();
    }

    private static int stamp(boolean minimap) {
        int s = System.identityHashCode(ClaimData.index());
        s = s * 31 + FillAreas.generation();
        s = s * 31 + (claimsOn(minimap) ? 1 : 0);
        s = s * 31 + (fillsOn(minimap) ? 1 : 0);
        return s;
    }

    private static RegionInfo region(ResourceKey<Level> dim, int rx, int rz, boolean minimap) {
        int stamp = stamp(minimap);
        RegionKey key = new RegionKey(dim, rx, rz, minimap);
        RegionInfo info = REGIONS.get(key);
        if (info != null && info.stamp() == stamp) return info;
        if (REGIONS.size() > MAX_CACHED_REGIONS) REGIONS.clear();
        info = build(dim, rx, rz, minimap, stamp);
        REGIONS.put(key, info);
        return info;
    }

    private static RegionInfo build(ResourceKey<Level> dim, int rx, int rz, boolean minimap, int stamp) {
        int x0 = rx << REGION_SHIFT, z0 = rz << REGION_SHIFT;
        long[] claimChunks = NO_CHUNKS;
        boolean hasClaims = false;
        int hash = 1;
        if (claimsOn(minimap)) {
            claimChunks = new long[16];
            for (ClaimShape s : regionShapes(dim, rx, rz)) {
                if (s.fillOpacity() <= 0 && s.strokeOpacity() <= 0) continue;
                hash = hash * 31 + s.key().hashCode();
                if (s.fillOpacity() > 0) {
                    markBox(claimChunks, x0, z0, s.minX(), s.minZ(), s.maxX() - 1, s.maxZ() - 1);
                } else {
                    markOutline(claimChunks, x0, z0, s.outline());
                    for (List<int[]> h : s.holes()) markOutline(claimChunks, x0, z0, h);
                }
            }
            for (long l : claimChunks) hasClaims |= l != 0;
        }
        List<FillStore.FillArea> fills = List.of();
        long[] fillChunks = NO_CHUNKS;
        if (fillsOn(minimap)) {
            String d = dim.identifier().toString();
            List<FillStore.FillArea> list = new ArrayList<>();
            for (FillStore.FillArea a : FillAreas.all()) {
                if (!a.dimension.equals(d)) continue;
                for (int[] reg : a.regions) {
                    if (reg[0] == rx && reg[1] == rz) {
                        list.add(a);
                        break;
                    }
                }
            }
            if (!list.isEmpty()) {
                list.sort(Comparator.comparingInt(a -> a.id)); // newer areas drawn over older ones
                fills = List.copyOf(list);
                fillChunks = new long[16];
                for (FillStore.FillArea a : fills) markBox(fillChunks, x0, z0, a.minX, a.minZ, a.maxX, a.maxZ);
            }
        }
        return new RegionInfo(stamp, claimChunks, hasClaims, hasClaims ? hash : 0, fills, fillChunks);
    }

    private static void markBox(long[] bits, int x0, int z0, int minX, int minZ, int maxX, int maxZ) {
        int cx1 = Math.max(minX - x0, 0) >> 4, cx2 = Math.min(maxX - x0, R - 1) >> 4;
        int cz1 = Math.max(minZ - z0, 0) >> 4, cz2 = Math.min(maxZ - z0, R - 1) >> 4;
        if (minX - x0 > R - 1 || maxX - x0 < 0 || minZ - z0 > R - 1 || maxZ - z0 < 0) return;
        for (int cz = cz1; cz <= cz2; cz++) {
            for (int cx = cx1; cx <= cx2; cx++) {
                int i = cz << 5 | cx;
                bits[i >> 6] |= 1L << (i & 63);
            }
        }
    }

    private static void markOutline(long[] bits, int x0, int z0, List<int[]> ring) {
        for (int i = 0, j = ring.size() - 1; i < ring.size(); j = i++) {
            int[] a = ring.get(j), b = ring.get(i);
            double t0 = 0, t1 = 1, dx = b[0] - a[0], dz = b[1] - a[1];
            double[] p = {-dx, dx, -dz, dz};
            double[] q = {a[0] - (x0 - 2), (x0 + R + 2) - a[0], a[1] - (z0 - 2), (z0 + R + 2) - a[1]};
            boolean outside = false;
            for (int k = 0; k < 4 && !outside; k++) {
                if (p[k] == 0) {
                    if (q[k] < 0) outside = true;
                } else {
                    double t = q[k] / p[k];
                    if (p[k] < 0) t0 = Math.max(t0, t);
                    else t1 = Math.min(t1, t);
                    if (t0 > t1) outside = true;
                }
            }
            if (outside) continue;
            double len = Math.max(Math.abs(dx), Math.abs(dz)) * (t1 - t0);
            int steps = Math.max(1, (int) Math.ceil(len / 8));
            for (int s = 0; s <= steps; s++) {
                double t = t0 + (t1 - t0) * s / steps;
                int x = (int) Math.floor(a[0] + dx * t), z = (int) Math.floor(a[1] + dz * t);
                markBox(bits, x0, z0, x - 1, z - 1, x, z);
            }
        }
    }

    private static List<ClaimShape> regionShapes(ResourceKey<Level> dim, int rx, int rz) {
        ClaimIndex index = ClaimData.index();
        int x0 = rx << REGION_SHIFT, z0 = rz << REGION_SHIFT;
        List<ClaimShape> out = new ArrayList<>();
        for (ClaimShape s : index.cell(dim, rx, rz)) if (overlaps(s, x0, z0, x0 + R, z0 + R)) out.add(s);
        for (ClaimShape s : index.large(dim)) if (overlaps(s, x0, z0, x0 + R, z0 + R)) out.add(s);
        return out;
    }

    public static boolean regionHasHighlights(ResourceKey<Level> dim, int rx, int rz, boolean minimap) {
        RegionInfo info = region(dim, rx, rz, minimap);
        if (minimap) return info.hasClaims();
        return !info.fills().isEmpty() || (info.hasClaims() && XaeroHighlightContext.get().tooltipQuery);
    }

    public static int regionHash(ResourceKey<Level> dim, int rx, int rz, boolean minimap) {
        RegionInfo info = region(dim, rx, rz, minimap);
        int h = minimap ? info.claimHash() : 1;
        if (!info.fills().isEmpty()) {
            for (FillStore.FillArea a : info.fills()) h = h * 31 + a.id;
            // fill pixels load in the background so redraw once they are there
            h = h * 31 + (XaeroFillPixels.isLoaded(dim, rx, rz) ? 7 : 3);
        }
        return h;
    }

    public static boolean chunkHasHighlights(ResourceKey<Level> dim, int cx, int cz, boolean minimap) {
        RegionInfo info = region(dim, cx >> 5, cz >> 5, minimap);
        int i = (cz & 31) << 5 | (cx & 31);
        if (minimap) return info.claimChunk(i);
        return info.fillChunk(i) || (info.claimChunk(i) && XaeroHighlightContext.get().tooltipQuery);
    }

    public static boolean chunkColors(ResourceKey<Level> dim, int cx, int cz, boolean minimap, boolean discovered,
                                      int[] out) {
        RegionInfo info = region(dim, cx >> 5, cz >> 5, minimap);
        int ci = (cz & 31) << 5 | (cx & 31);
        boolean claims = minimap && info.claimChunk(ci), fill = !minimap && info.fillChunk(ci);
        if (!claims && !fill) return false;
        int x0 = cx << 4, z0 = cz << 4;

        int[] rgb = new int[256];
        float[] a = new float[256];
        boolean any = false;

        if (fill) {
            int[] px = XaeroFillPixels.get(dim, cx >> 5, cz >> 5, info.fills());
            if (px != null) {
                int ox = x0 & (R - 1), oz = z0 & (R - 1);
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int p = px[(oz + z) * R + ox + x];
                        int alpha = p >>> 24;
                        if (alpha == 0) continue;
                        if (discovered && alpha != XaeroFillPixels.OVERRIDE_ALPHA) continue; // real map wins
                        rgb[z << 4 | x] = p & 0xFFFFFF;
                        a[z << 4 | x] = 1f;
                        any = true;
                    }
                }
            }
        }

        if (claims) {
            List<ClaimShape> shapes = chunkShapes(dim, x0, z0);
            // big claims first so sub-claims (drawn on top) stay visible
            if (shapes.size() > 1) shapes.sort(Comparator.comparingLong(XaeroClaimRenderer::area).reversed());
            boolean[] inside = new boolean[M * M];
            for (ClaimShape s : shapes) {
                if (s.fillOpacity() <= 0 && s.strokeOpacity() <= 0) continue;
                if (!mask(s, x0 - 1, z0 - 1, inside)) continue;
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int m = (z + 1) * M + (x + 1);
                        if (!inside[m]) continue;
                        boolean edge = !inside[m - 1] || !inside[m + 1] || !inside[m - M] || !inside[m + M];
                        int color = edge ? s.strokeColor() : s.fillColor();
                        float alpha = edge ? Math.max(s.strokeOpacity(), s.fillOpacity()) : s.fillOpacity();
                        if (alpha <= 0) continue;
                        int i = z << 4 | x;
                        float outA = alpha + a[i] * (1 - alpha);
                        float keep = a[i] * (1 - alpha) / outA, mine = alpha / outA;
                        int c = rgb[i];
                        int r = Math.round(((color >> 16) & 255) * mine + ((c >> 16) & 255) * keep);
                        int g = Math.round(((color >> 8) & 255) * mine + ((c >> 8) & 255) * keep);
                        int b = Math.round((color & 255) * mine + (c & 255) * keep);
                        rgb[i] = Math.min(r, 255) << 16 | Math.min(g, 255) << 8 | Math.min(b, 255);
                        a[i] = outA;
                        any = true;
                    }
                }
            }
        }
        if (!any) return false;
        for (int i = 0; i < 256; i++) {
            int c = rgb[i];
            // Xaero highlight format: blue, green, red, alpha from the high byte down
            out[i] = a[i] <= 0 ? 0 : (c & 255) << 24 | ((c >> 8) & 255) << 16 | ((c >> 16) & 255) << 8
                    | Math.round(a[i] * 255) & 255;
        }
        return true;
    }

    public static Component tooltip(ResourceKey<Level> dim, int x, int z, boolean minimap) {
        if (!claimsOn(minimap)) return null;
        List<ClaimShape> hits = new ArrayList<>();
        for (ClaimShape s : chunkShapes(dim, x & ~15, z & ~15)) {
            if (!s.title().isEmpty() && contains(s, x + 0.5, z + 0.5)) hits.add(s);
        }
        if (hits.isEmpty()) return null;
        hits.sort(Comparator.comparingLong(XaeroClaimRenderer::area));
        StringBuilder sb = new StringBuilder();
        for (ClaimShape s : hits) {
            String t = s.title().replace('\n', ' ');
            if (sb.indexOf(t) >= 0) continue;
            if (!sb.isEmpty()) sb.append(" | ");
            sb.append(t);
        }
        return Component.literal(sb.toString());
    }

    private static List<ClaimShape> chunkShapes(ResourceKey<Level> dim, int x0, int z0) {
        ClaimIndex index = ClaimData.index();
        List<ClaimShape> out = new ArrayList<>();
        for (ClaimShape s : index.cell(dim, x0 >> REGION_SHIFT, z0 >> REGION_SHIFT)) {
            if (overlaps(s, x0 - 1, z0 - 1, x0 + 17, z0 + 17)) out.add(s);
        }
        for (ClaimShape s : index.large(dim)) {
            if (overlaps(s, x0 - 1, z0 - 1, x0 + 17, z0 + 17)) out.add(s);
        }
        return out;
    }

    private static boolean overlaps(ClaimShape s, int x1, int z1, int x2, int z2) {
        return s.maxX() > x1 && s.minX() < x2 && s.maxZ() > z1 && s.minZ() < z2;
    }

    private static long area(ClaimShape s) {
        return (long) (s.maxX() - s.minX()) * (s.maxZ() - s.minZ());
    }

    private static boolean mask(ClaimShape s, int ox, int oz, boolean[] inside) {
        boolean any = false;
        if (isRectangle(s)) {
            for (int z = 0; z < M; z++) {
                int bz = oz + z;
                boolean zIn = bz >= s.minZ() && bz < s.maxZ();
                for (int x = 0; x < M; x++) {
                    int bx = ox + x;
                    boolean in = zIn && bx >= s.minX() && bx < s.maxX();
                    inside[z * M + x] = in;
                    any |= in;
                }
            }
            return any;
        }
        for (int z = 0; z < M; z++) {
            for (int x = 0; x < M; x++) {
                boolean in = contains(s, ox + x + 0.5, oz + z + 0.5);
                inside[z * M + x] = in;
                any |= in;
            }
        }
        return any;
    }

    private static boolean isRectangle(ClaimShape s) {
        if (!s.holes().isEmpty() || s.outline().size() != 4) return false;
        for (int[] p : s.outline()) {
            if ((p[0] != s.minX() && p[0] != s.maxX()) || (p[1] != s.minZ() && p[1] != s.maxZ())) return false;
        }
        return true;
    }

    static boolean contains(ClaimShape s, double x, double z) {
        if (x < s.minX() || x > s.maxX() || z < s.minZ() || z > s.maxZ()) return false;
        if (!inRing(s.outline(), x, z)) return false;
        for (List<int[]> hole : s.holes()) if (inRing(hole, x, z)) return false;
        return true;
    }

    private static boolean inRing(List<int[]> ring, double x, double z) {
        boolean in = false;
        for (int i = 0, j = ring.size() - 1; i < ring.size(); j = i++) {
            int[] a = ring.get(i), b = ring.get(j);
            if ((a[1] > z) != (b[1] > z)) {
                double cross = (double) (b[0] - a[0]) * (z - a[1]) / (b[1] - a[1]) + a[0];
                if (x < cross) in = !in;
            }
        }
        return in;
    }
}
