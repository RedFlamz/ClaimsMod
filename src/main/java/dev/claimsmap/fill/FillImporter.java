package dev.claimsmap.fill;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.claimsmap.ActiveMap;
import dev.claimsmap.ClaimFetcher;
import dev.claimsmap.ClaimsConfig;
import dev.claimsmap.ClaimsMapClient;
import dev.claimsmap.Msg;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Builds a filled area from squaremap tiles:
 * <ol>
 *   <li>download the squaremap tiles covering the selection (cached on disk, never downloaded twice)</li>
 *   <li>ask the local map (JourneyMap) for its own imagery of the same regions, if available</li>
 *   <li>learn a squaremap -> JourneyMap colour mapping from pixels both maps have</li>
 *   <li>write images containing the colour-adjusted squaremap pixels for the parts of the selection
 *       JourneyMap has no data for (or everything, in override mode)</li>
 * </ol>
 * Filled areas are static: they are only created here, never refreshed automatically.
 */
public final class FillImporter {
    private static final int R = FillStore.REGION;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ClaimsMap-Import");
        t.setDaemon(true);
        return t;
    });

    private static volatile boolean busy;
    private static volatile String progress;
    private static final Map<String, Integer> MAX_ZOOM = new HashMap<>();

    private FillImporter() {
    }

    public static boolean isBusy() {
        return busy;
    }

    /** Current progress text, or null when idle. */
    public static String progress() {
        return progress;
    }

    /**
     * The local map's own imagery, used to learn colours and to leave explored parts alone. JourneyMap provides
     * it ({@link JourneyMapImagery}); Xaero's maps don't, so their fills keep every squaremap pixel and Xaero
     * decides at draw time to show them only on chunks it hasn't explored.
     */
    public interface Imagery {
        /** ARGB 512x512 for region (rx, rz), transparent where unexplored, or null. Called off the client thread. */
        int[] region(ResourceKey<Level> dim, int rx, int rz);

        String name();
    }

    /** @param imagery the local map's imagery, or null (no comparison: saved colour statistics only) */
    public static void start(Imagery imagery, ResourceKey<Level> dim, int x1, int z1, int x2, int z2, boolean override) {
        start(imagery, dim, x1, z1, x2, z2, override, 0);
    }

    /** @param replaceId if &gt; 0, this existing area is deleted once the new one has been built successfully */
    public static void start(Imagery imagery, ResourceKey<Level> dim, int x1, int z1, int x2, int z2, boolean override,
                             int replaceId) {
        if (busy) {
            Msg.error("An import is already running, please wait for it to finish.");
            return;
        }
        int minX = Math.min(x1, x2), maxX = Math.max(x1, x2);
        int minZ = Math.min(z1, z2), maxZ = Math.max(z1, z2);
        int max = ClaimsConfig.get().maxFillSize;
        if (maxX - minX + 1 > max || maxZ - minZ + 1 > max) {
            Msg.error("Selection is " + (maxX - minX + 1) + "x" + (maxZ - minZ + 1)
                    + " blocks; the limit is " + max + "x" + max + " (maxFillSize in config/claimsmap.json).");
            return;
        }
        if (maxX - minX < 1 || maxZ - minZ < 1) {
            Msg.error("Selection too small - click two different corners.");
            return;
        }
        String base = ActiveMap.url();
        if (base == null) {
            Msg.error("No web map selected for this world - use the Server button on the fullscreen map first.");
            return;
        }
        busy = true;
        progress = "Starting import...";
        EXECUTOR.execute(() -> {
            try {
                run(imagery, base, dim, minX, minZ, maxX, maxZ, override, replaceId);
            } catch (Throwable t) {
                ClaimsMapClient.LOGGER.warn("Map fill import failed", t);
                Msg.error("Import failed: " + t.getMessage());
            } finally {
                busy = false;
                progress = null;
            }
        });
    }

    private static void run(Imagery imagery, String base, ResourceKey<Level> dim, int minX, int minZ, int maxX, int maxZ,
                            boolean override, int replaceId) throws Exception {
        String dimId = dim.identifier().toString();
        String world = dim.identifier().getNamespace() + "_" + dim.identifier().getPath();
        int zoom = maxZoom(base, world);

        int rx0 = Math.floorDiv(minX, R), rx1 = Math.floorDiv(maxX, R);
        int rz0 = Math.floorDiv(minZ, R), rz1 = Math.floorDiv(maxZ, R);
        List<int[]> regions = new ArrayList<>();
        for (int rx = rx0; rx <= rx1; rx++) for (int rz = rz0; rz <= rz1; rz++) regions.add(new int[]{rx, rz});
        int n = regions.size();

        Msg.info("Importing " + (maxX - minX + 1) + "x" + (maxZ - minZ + 1) + " blocks (" + n + " map tile"
                + (n == 1 ? "" : "s") + (override ? ", override mode" : "") + ")...");

        // Also learn colours from a ring of surrounding tiles (same biomes nearby = better local match),
        // unless the selection is already large.
        List<int[]> calibrationOnly = new ArrayList<>();
        if (n <= 36) {
            for (int rx = rx0 - 1; rx <= rx1 + 1; rx++) {
                for (int rz = rz0 - 1; rz <= rz1 + 1; rz++) {
                    if (rx < rx0 || rx > rx1 || rz < rz0 || rz > rz1) calibrationOnly.add(new int[]{rx, rz});
                }
            }
        }
        List<int[]> pass1 = new ArrayList<>(regions);
        pass1.addAll(calibrationOnly);
        int total = pass1.size();

        // ---- pass 1: fetch tiles + JourneyMap imagery, learn colours locally, remember where JourneyMap has data
        ColorCalibration global = ColorCalibration.load(dimId);
        ColorCalibration local = new ColorCalibration();
        Map<Long, BitSet> jmHasData = new HashMap<>();
        int[] counts = prefetch(base, world, zoom, pass1); // parallel download of tiles not cached yet
        int downloaded = counts[0], cached = counts[1];
        for (int i = 0; i < total; i++) {
            int rx = pass1.get(i)[0], rz = pass1.get(i)[1];
            if (imagery == null) break; // nothing to compare with: keep every squaremap pixel
            progress = "Comparing with " + imagery.name() + " " + (i + 1) + "/" + total + "...";
            TileResult tile = tile(base, world, zoom, rx, rz);
            if (tile.pixels == null && i >= n) continue; // nothing to learn from
            int[] jm = imagery.region(dim, rx, rz);
            BitSet mask = new BitSet(R * R);
            if (jm != null) {
                float[] tex = tile.pixels == null ? null : ColorCalibration.texture(tile.pixels, R);
                for (int p = 0; p < R * R; p++) {
                    int a = jm[p] >>> 24;
                    if (a == 0) continue;
                    mask.set(p);
                    int s = tile.pixels == null ? 0 : tile.pixels[p];
                    if (a == 255 && hasData(s)) local.add(s, tex[p], jm[p]);
                }
            }
            if (i < n) jmHasData.put(key(rx, rz), mask);
        }
        // Model: local statistics first, the saved global statistics fill in materials not seen locally.
        ColorCalibration cal = local.copy();
        cal.merge(global, local.samples() >= 20000 ? 0.25 : 1.0);
        cal.fit();
        if (local.samples() > 0) {
            global.merge(local, 1.0);
            global.save(dimId);
        }

        if (!base.equals(ActiveMap.url())) {
            Msg.error("The server changed during the import - nothing was filled.");
            return;
        }

        // ---- pass 2: build fill images
        FillStore.FillArea area = new FillStore.FillArea();
        area.id = nextId();
        area.dimension = dimId;
        area.minX = minX;
        area.minZ = minZ;
        area.maxX = maxX;
        area.maxZ = maxZ;
        area.override = override;
        area.created = System.currentTimeMillis();

        long filledPixels = 0;
        for (int i = 0; i < n; i++) {
            int rx = regions.get(i)[0], rz = regions.get(i)[1];
            progress = "Building fill " + (i + 1) + "/" + n + "...";
            int[] sq = tile(base, world, zoom, rx, rz).pixels;
            if (sq == null) continue;
            BitSet mask = jmHasData.getOrDefault(key(rx, rz), new BitSet());
            float[] tex = ColorCalibration.texture(sq, R);
            int[] out = new int[R * R];
            int count = 0;
            int bx = rx * R, bz = rz * R;
            int xs = Math.max(minX - bx, 0), xe = Math.min(maxX - bx, R - 1);
            int zs = Math.max(minZ - bz, 0), ze = Math.min(maxZ - bz, R - 1);
            for (int z = zs; z <= ze; z++) {
                for (int x = xs; x <= xe; x++) {
                    int p = z * R + x;
                    int s = sq[p];
                    if (!hasData(s)) continue;
                    if (!override && mask.get(p)) continue;
                    out[p] = 0xFF000000 | (cal.apply(s, tex[p]) & 0xFFFFFF);
                    count++;
                }
            }
            if (count == 0) continue;
            FillStore.writeArgb(FillStore.areaImage(area.id, rx, rz, false), out, R);
            FillStore.writeArgb(FillStore.areaImage(area.id, rx, rz, true), downsample(out), FillStore.LOW);
            area.regions.add(new int[]{rx, rz});
            filledPixels += count;
        }

        String tiles = downloaded + " downloaded, " + cached + " from cache";
        if (area.regions.isEmpty()) {
            Msg.info("Nothing to fill: your map already has data for that area, or squaremap has no tiles there"
                    + " (" + tiles + "). Use \"override\" to replace existing map data.");
            return;
        }
        String calText = imagery == null
                ? (global.samples() >= 500 ? "colours from " + global.samples() + " learned pixels"
                : "squaremap colours (no colour matching without JourneyMap)")
                + "; shown only where your map is unexplored"
                : global.samples() >= 500
                ? "colours matched using " + local.samples() + " nearby pixels (" + global.samples() + " learned in total)"
                : "not enough explored terrain yet to calibrate colours";
        long px = filledPixels;
        Minecraft.getInstance().execute(() -> {
            if (!base.equals(ActiveMap.url())) return; // switched servers meanwhile
            FillAreas.add(area);
            if (replaceId > 0) FillAreas.delete(replaceId);
        });
        Msg.ok((replaceId > 0 ? "Re-imported area #" + replaceId + " as #" : "Filled area #") + area.id + ": " + px + " blocks filled in " + area.regions.size()
                + " tile(s); " + tiles + "; " + calText + ".");
    }

    // ---------------------------------------------------------------- helpers

    /** squaremap draws unrendered chunks inside rendered regions as opaque black. */
    static boolean hasData(int argb) {
        return (argb >>> 24) > 0 && (argb & 0xFFFFFF) != 0;
    }

    private static long key(int rx, int rz) {
        return ((long) rx << 32) ^ (rz & 0xFFFFFFFFL);
    }

    private static int nextId() {
        int max = 0;
        for (FillStore.FillArea a : FillStore.loadAreas()) max = Math.max(max, a.id);
        return max + 1;
    }

    private record TileResult(int[] pixels, boolean downloaded) {
    }

    /** Returns the squaremap tile for a region from the disk cache, downloading it only if never fetched before. */
    private static TileResult tile(String base, String world, int zoom, int rx, int rz) throws Exception {
        boolean downloaded = ensureTile(base, world, zoom, rx, rz);
        Path png = FillStore.tileFile(base, world, zoom, rx, rz, ".png");
        return new TileResult(Files.exists(png) ? FillStore.readArgb(png, R) : null, downloaded);
    }

    /** Make sure a tile is in the disk cache (or marked missing). Returns true if it had to be downloaded. */
    private static boolean ensureTile(String base, String world, int zoom, int rx, int rz) throws Exception {
        Path png = FillStore.tileFile(base, world, zoom, rx, rz, ".png");
        Path missing = FillStore.tileFile(base, world, zoom, rx, rz, ".missing");
        if (Files.exists(png) || Files.exists(missing)) return false;
        String url = base + "/tiles/" + world + "/" + zoom + "/" + rx + "_" + rz + ".png";
        Files.createDirectories(png.getParent());
        try {
            byte[] body = ClaimFetcher.httpGet(url);
            Path tmp = png.resolveSibling(png.getFileName() + "." + Thread.currentThread().threadId() + ".tmp");
            Files.write(tmp, body);
            Files.move(tmp, png, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (ClaimFetcher.HttpStatusException e) {
            if (e.status != 404) throw e;
            Files.writeString(missing, "");
        }
        return true;
    }

    /** Download all uncached tiles with a few parallel connections. Returns {downloaded, fromCache}. */
    private static int[] prefetch(String base, String world, int zoom, List<int[]> regions) throws Exception {
        int[] counts = new int[2];
        List<int[]> todo = new ArrayList<>();
        for (int[] r : regions) {
            boolean cached = Files.exists(FillStore.tileFile(base, world, zoom, r[0], r[1], ".png"))
                    || Files.exists(FillStore.tileFile(base, world, zoom, r[0], r[1], ".missing"));
            if (cached) counts[1]++;
            else todo.add(r);
        }
        if (todo.isEmpty()) return counts;
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(4, todo.size()), r -> {
            Thread t = new Thread(r, "ClaimsMap-TileDownload");
            t.setDaemon(true);
            return t;
        });
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int[] r : todo) futures.add(pool.submit(() -> ensureTile(base, world, zoom, r[0], r[1])));
            for (int i = 0; i < futures.size(); i++) {
                progress = "Downloading map tiles " + (i + 1) + "/" + futures.size() + "...";
                futures.get(i).get(2, TimeUnit.MINUTES);
                counts[0]++;
            }
        } finally {
            pool.shutdownNow();
        }
        return counts;
    }

    private static int maxZoom(String base, String world) throws Exception {
        String cacheKey = base + "|" + world;
        synchronized (MAX_ZOOM) {
            Integer z = MAX_ZOOM.get(cacheKey);
            if (z != null) return z;
        }
        int zoom;
        try {
            byte[] body = ClaimFetcher.httpGet(base + "/tiles/" + world + "/settings.json");
            JsonObject o = JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject();
            zoom = o.getAsJsonObject("zoom").get("max").getAsInt();
        } catch (ClaimFetcher.HttpStatusException e) {
            throw new IllegalStateException("the web map has no world named " + world);
        } catch (Exception e) {
            ClaimsMapClient.LOGGER.warn("Could not read zoom settings for {}, assuming 3: {}", world, e.toString());
            zoom = 3;
        }
        synchronized (MAX_ZOOM) {
            MAX_ZOOM.put(cacheKey, zoom);
        }
        return zoom;
    }

    /** 4x4 box filter of opaque pixels -> 128x128 image for zoomed-out display. */
    private static int[] downsample(int[] src) {
        int L = FillStore.LOW, f = R / L;
        int[] out = new int[L * L];
        for (int y = 0; y < L; y++) {
            for (int x = 0; x < L; x++) {
                int r = 0, g = 0, b = 0, c = 0;
                for (int dy = 0; dy < f; dy++) {
                    for (int dx = 0; dx < f; dx++) {
                        int p = src[(y * f + dy) * R + x * f + dx];
                        if ((p >>> 24) == 0) continue;
                        r += (p >> 16) & 255;
                        g += (p >> 8) & 255;
                        b += p & 255;
                        c++;
                    }
                }
                if (c == 0) continue;
                int a = c * 255 / (f * f);
                out[y * L + x] = (a << 24) | ((r / c) << 16) | ((g / c) << 8) | (b / c);
            }
        }
        return out;
    }
}
