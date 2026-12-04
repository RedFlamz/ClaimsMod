package dev.claimsmap.xaero;

import dev.claimsmap.ClaimsMapClient;
import dev.claimsmap.fill.FillAreas;
import dev.claimsmap.fill.FillStore;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Map fill pixels for Xaero, one 512x512 composite per region (all areas touching it, newer on top).
 * <p>
 * Decoding PNGs takes milliseconds, and Xaero asks for colours on the render thread, so images are never read
 * there: a missing region is queued for a background loader and the region's highlight hash is cleared once it
 * is ready, which makes Xaero redraw it. A small LRU keeps the most recently used regions in memory.
 * <p>
 * Pixels are ARGB; alpha 255 = "fill only where the map is unexplored", {@link #OVERRIDE_ALPHA} = override area
 * (drawn over explored terrain too), 0 = nothing.
 */
final class XaeroFillPixels {
    static final int OVERRIDE_ALPHA = 254;
    private static final int R = FillStore.REGION;
    private static final int MAX_REGIONS = 32; // 1 MB each

    private record Key(ResourceKey<Level> dim, int rx, int rz, int generation) {
    }

    private static final Map<Key, int[]> CACHE = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, int[]> eldest) {
            return size() > MAX_REGIONS;
        }
    };
    private static final Set<Key> LOADING = ConcurrentHashMap.newKeySet();
    private static final ExecutorService LOADER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ClaimsMap-XaeroFill");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    private XaeroFillPixels() {
    }

    static boolean isLoaded(ResourceKey<Level> dim, int rx, int rz) {
        synchronized (CACHE) {
            return CACHE.containsKey(new Key(dim, rx, rz, FillAreas.generation()));
        }
    }

    /** The composite for region (rx, rz), or null if it isn't loaded yet (loading is then started). */
    static int[] get(ResourceKey<Level> dim, int rx, int rz, List<FillStore.FillArea> areas) {
        Key key = new Key(dim, rx, rz, FillAreas.generation());
        synchronized (CACHE) {
            int[] px = CACHE.get(key);
            if (px != null) return px;
        }
        if (LOADING.add(key)) {
            List<FillStore.FillArea> copy = List.copyOf(areas);
            LOADER.execute(() -> load(key, copy));
        }
        return null;
    }

    private static void load(Key key, List<FillStore.FillArea> areas) {
        try {
            if (key.generation() != FillAreas.generation()) return; // areas changed meanwhile
            int[] out = new int[R * R];
            for (FillStore.FillArea a : areas) { // sorted oldest first
                int[] px = FillStore.readArgb(FillStore.areaImage(a.id, key.rx(), key.rz(), false), R);
                if (px == null) continue;
                int alpha = a.override ? OVERRIDE_ALPHA : 255;
                for (int i = 0; i < px.length; i++) {
                    if ((px[i] >>> 24) != 0) out[i] = alpha << 24 | (px[i] & 0xFFFFFF);
                }
            }
            synchronized (CACHE) {
                CACHE.put(key, out);
            }
            // Make Xaero re-ask for this region's colours now that the pixels are here.
            Minecraft.getInstance().execute(() -> XaeroIntegration.refreshRegion(key.dim(), key.rx(), key.rz()));
        } catch (Throwable t) {
            ClaimsMapClient.LOGGER.warn("Couldn't load map fill for region {},{}: {}", key.rx(), key.rz(), t.toString());
        } finally {
            LOADING.remove(key);
        }
    }
}
