package dev.claimsmap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.claimsmap.fill.FillStore;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

/**
 * Downloads squaremap marker data for the active map on a background thread.
 * <p>
 * Network use is kept minimal:
 * <ul>
 *   <li>only the map assigned to the current world is fetched, and nothing while not in a world;</li>
 *   <li>responses are cached on disk with their ETag and re-requested with {@code If-None-Match}, so an
 *       unchanged markers.json (~5 MB) costs a tiny "304 Not Modified" instead of a full download;</li>
 *   <li>on joining a world the disk cache is used straight away, so claims appear before any download;</li>
 *   <li>when nothing changed, nothing is re-parsed, re-indexed or redrawn.</li>
 * </ul>
 * Parsing and building the spatial index happen on this thread; the client thread only swaps the result in.
 */
public final class ClaimFetcher {
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(20))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static final ScheduledExecutorService EXECUTOR = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ClaimsMap-Fetcher");
        t.setDaemon(true);
        return t;
    });

    private static ScheduledFuture<?> schedule;
    private static volatile boolean fetching;
    private static volatile boolean forceNext;

    // ---- fetcher-thread-only state
    private record WorldData(List<ClaimShape> shapes) {
    }

    /** map url -> squaremap world name -> parsed data (kept so switching servers back and forth is instant). */
    private static final Map<String, Map<String, WorldData>> CACHE = new HashMap<>();
    /** The map url whose data the overlay manager currently has. */
    private static String publishedUrl;

    private ClaimFetcher() {
    }

    public static synchronized void start() {
        if (schedule != null) return;
        reschedule(true);
    }

    /**
     * (Re)start the periodic refresh using the current config interval.
     *
     * @param fetchNow fetch immediately; otherwise the first fetch happens after one interval
     */
    public static synchronized void reschedule(boolean fetchNow) {
        if (schedule != null) schedule.cancel(false);
        int minutes = ClaimsConfig.get().refreshMinutes;
        schedule = EXECUTOR.scheduleWithFixedDelay(ClaimFetcher::fetchSafely, fetchNow ? 0 : minutes, minutes, TimeUnit.MINUTES);
    }

    /** Force an immediate full re-download (ignoring caches) and restart the refresh timer from now. */
    public static void forceReload() {
        forceNext = true;
        reschedule(true);
    }

    /** Re-parse from the cached files (style settings changed); downloads only if the server has new data. */
    public static void reparse() {
        EXECUTOR.execute(() -> {
            CACHE.clear();
            publishedUrl = null;
        });
        reschedule(true);
    }

    /** The world's map changed: publish that map's data (from cache if possible) right away. */
    public static void onMapChanged() {
        EXECUTOR.execute(() -> publishedUrl = null);
        reschedule(true);
    }

    public static boolean isFetching() {
        return fetching;
    }

    private static void fetchSafely() {
        String url = ActiveMap.url();
        if (url == null) return; // not in a world with a map: no network use at all
        boolean force = forceNext;
        forceNext = false;
        fetching = true;
        try {
            long t0 = System.currentTimeMillis();
            Map<String, WorldData> worlds = CACHE.computeIfAbsent(url, k -> new HashMap<>());
            boolean changed = !url.equals(publishedUrl);
            long[] downloaded = {0};
            String error = null;

            List<String> names;
            try {
                names = worldNames(url, force, downloaded);
            } catch (IOException e) {
                names = new ArrayList<>(worlds.keySet());
                if (names.isEmpty()) names = cachedWorldNames(url);
                error = e.toString();
            }
            if (worlds.keySet().retainAll(names)) changed = true;

            for (String name : names) {
                ResourceKey<Level> dim = worldToDimension(name);
                if (dim == null) continue;
                WorldData before = worlds.get(name);
                try {
                    WorldData now = fetchWorld(url, name, dim, before, force, downloaded);
                    if (now != before) {
                        worlds.put(name, now);
                        changed = true;
                    }
                } catch (IOException e) {
                    error = e.toString();
                }
            }

            if (!url.equals(ActiveMap.url())) return; // player switched maps meanwhile
            String err = error;
            if (!changed) {
                ClaimsMapClient.LOGGER.debug("Claims for {} unchanged ({} bytes transferred)", url, downloaded[0]);
                Minecraft.getInstance().execute(() -> {
                    if (err == null) ClaimData.setUnchanged(url);
                    else ClaimData.setFetchError(err);
                });
                return;
            }
            List<ClaimShape> all = new ArrayList<>();
            for (WorldData d : worlds.values()) all.addAll(d.shapes());
            ClaimIndex index = ClaimIndex.build(all);
            publishedUrl = url;
            ClaimsMapClient.LOGGER.info("Claims for {}: {} shapes, {} KB downloaded, {} ms", url, all.size(),
                    downloaded[0] / 1024, System.currentTimeMillis() - t0);
            Minecraft.getInstance().execute(() -> {
                ClaimData.setData(url, index);
                if (err != null) ClaimData.setFetchError(err);
            });
        } catch (Throwable t) {
            ClaimsMapClient.LOGGER.warn("Failed to fetch claims: {}", t.toString());
            Minecraft.getInstance().execute(() -> ClaimData.setFetchError(t.toString()));
        } finally {
            fetching = false;
        }
    }

    // ---------------------------------------------------------------- cached downloads

    private static Path cacheDir(String url) {
        return FillStore.rootFor(url).resolve("markers");
    }

    private static List<String> worldNames(String url, boolean force, long[] downloaded) throws IOException, InterruptedException {
        Path file = cacheDir(url).resolve("settings.json");
        byte[] body = conditionalGet(url + "/tiles/settings.json", file, force, downloaded);
        if (body == null) body = Files.readAllBytes(file);
        List<String> worlds = new ArrayList<>();
        JsonObject settings = JsonParser.parseString(new String(body, StandardCharsets.UTF_8)).getAsJsonObject();
        for (JsonElement w : settings.getAsJsonArray("worlds")) worlds.add(w.getAsJsonObject().get("name").getAsString());
        if (worlds.isEmpty()) worlds.add("minecraft_overworld");
        return worlds;
    }

    /** Offline fallback: worlds we have cached marker files for. */
    private static List<String> cachedWorldNames(String url) {
        List<String> names = new ArrayList<>();
        try (var s = Files.list(cacheDir(url))) {
            s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".markers.json"))
                    .forEach(n -> names.add(n.substring(0, n.length() - ".markers.json".length())));
        } catch (IOException ignored) {
        }
        return names;
    }

    private static WorldData fetchWorld(String url, String name, ResourceKey<Level> dim, WorldData mem, boolean force,
                                        long[] downloaded) throws IOException, InterruptedException {
        Path file = cacheDir(url).resolve(FillStore.safeName(name) + ".markers.json");
        byte[] body;
        try {
            // Without parsed data in memory we still send the ETag: on 304 the disk copy is parsed instead.
            body = conditionalGet(url + "/tiles/" + name + "/markers.json", file, force, downloaded);
        } catch (HttpStatusException e) {
            if (e.status == 404) return mem != null && mem.shapes().isEmpty() ? mem : new WorldData(List.of());
            if (mem != null) throw e;
            body = readIfExists(file); // server error: fall back to the last copy we have
            if (body == null) throw e;
        } catch (IOException e) {
            if (mem != null) throw e; // keep showing what we have; caller reports the error
            body = readIfExists(file); // offline: use the disk copy so claims still show
            if (body == null) throw e;
        }
        if (body == null) { // 304 Not Modified
            if (mem != null) return mem;
            body = Files.readAllBytes(file);
        }
        return new WorldData(parseWorld(body, dim));
    }

    private static byte[] readIfExists(Path f) {
        try {
            return Files.exists(f) ? Files.readAllBytes(f) : null;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * GET with {@code If-None-Match} using the ETag stored next to {@code cacheFile}.
     *
     * @return the new body (also written to the cache), or null if the server says it is unchanged (304)
     */
    private static byte[] conditionalGet(String url, Path cacheFile, boolean force, long[] downloaded)
            throws IOException, InterruptedException {
        Path etagFile = cacheFile.resolveSibling(cacheFile.getFileName() + ".etag");
        String etag = null;
        if (!force && Files.exists(cacheFile) && Files.exists(etagFile)) etag = Files.readString(etagFile).trim();
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(60))
                .header("User-Agent", "MapClaims/beta-1.2")
                .header("Accept-Encoding", "gzip");
        if (etag != null && !etag.isEmpty()) b.header("If-None-Match", etag);
        HttpResponse<InputStream> resp = HTTP.send(b.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream raw = resp.body()) {
            if (resp.statusCode() == 304) return null;
            if (resp.statusCode() != 200) throw new HttpStatusException(resp.statusCode(), url);
            boolean gzip = resp.headers().firstValue("Content-Encoding").map(v -> v.toLowerCase(Locale.ROOT).contains("gzip")).orElse(false);
            byte[] body;
            try (InputStream in = gzip ? new GZIPInputStream(raw) : raw) {
                body = in.readAllBytes();
            }
            downloaded[0] += body.length;
            Files.createDirectories(cacheFile.getParent());
            Path tmp = cacheFile.resolveSibling(cacheFile.getFileName() + ".tmp");
            Files.write(tmp, body);
            Files.move(tmp, cacheFile, StandardCopyOption.REPLACE_EXISTING);
            String newTag = resp.headers().firstValue("ETag").orElse(null);
            if (newTag != null) Files.writeString(etagFile, newTag);
            else Files.deleteIfExists(etagFile);
            return body;
        }
    }

    private static List<ClaimShape> parseWorld(byte[] body, ResourceKey<Level> dim) {
        List<ClaimShape> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        JsonElement root = JsonParser.parseReader(new InputStreamReader(new ByteArrayInputStream(body), StandardCharsets.UTF_8));
        if (!root.isJsonArray()) return out;
        for (JsonElement layerEl : root.getAsJsonArray()) {
            JsonObject layer = layerEl.getAsJsonObject();
            String layerId = str(layer, "id", "layer");
            JsonArray markers = layer.getAsJsonArray("markers");
            if (markers == null) continue;
            for (JsonElement m : markers) {
                try {
                    parseMarker(dim, layerId, m.getAsJsonObject(), out, seen);
                } catch (Exception e) {
                    ClaimsMapClient.LOGGER.debug("Skipping bad marker in {}: {}", layerId, e.toString());
                }
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- plain HTTP (used by map fill)

    /** Thrown for non-200 responses so callers can tell "not found" apart from network errors. */
    public static final class HttpStatusException extends IOException {
        public final int status;

        HttpStatusException(int status, String url) {
            super("HTTP " + status + " for " + url);
            this.status = status;
        }
    }

    /** GET a URL and return the (decompressed) body. Throws {@link HttpStatusException} for non-200 responses. */
    public static byte[] httpGet(String url) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(60))
                .header("User-Agent", "MapClaims/beta-1.2")
                .header("Accept-Encoding", "gzip")
                .GET().build();
        HttpResponse<InputStream> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream raw = resp.body()) {
            if (resp.statusCode() != 200) throw new HttpStatusException(resp.statusCode(), url);
            boolean gzip = resp.headers().firstValue("Content-Encoding").map(v -> v.toLowerCase(Locale.ROOT).contains("gzip")).orElse(false);
            try (InputStream in = gzip ? new GZIPInputStream(raw) : raw) {
                return in.readAllBytes();
            }
        }
    }

    /** squaremap names worlds like "minecraft_overworld" (the dimension key with ':' replaced by '_'). */
    static ResourceKey<Level> worldToDimension(String world) {
        int i = world.indexOf('_');
        String id = i > 0 ? world.substring(0, i) + ":" + world.substring(i + 1) : "minecraft:" + world;
        Identifier loc = Identifier.tryParse(id);
        return loc == null ? null : ResourceKey.create(Registries.DIMENSION, loc);
    }

    // ---------------------------------------------------------------- marker parsing

    private static void parseMarker(ResourceKey<Level> dim, String layer, JsonObject m, List<ClaimShape> out, Set<String> seen) {
        String type = str(m, "type", "");
        ClaimsConfig cfg = ClaimsConfig.get();

        int stroke = color(m, "color", 0x3388FF);
        float strokeOpacity = num(m, "opacity", 1f);
        float weight = num(m, "weight", 3f);
        int fill = color(m, "fillColor", stroke);
        float fillOpacity = num(m, "fillOpacity", cfg.defaultFillOpacity);
        boolean fillEnabled = !m.has("fill") || m.get("fill").getAsBoolean();
        boolean strokeEnabled = !m.has("stroke") || m.get("stroke").getAsBoolean();
        if (!fillEnabled) fillOpacity = 0f;
        if (!strokeEnabled) strokeOpacity = 0f;
        String title = stripHtml(m.has("popup") ? str(m, "popup", "") : str(m, "tooltip", ""));

        switch (type) {
            case "rectangle" -> {
                JsonArray pts = m.getAsJsonArray("points");
                int[] a = point(pts.get(0));
                int[] b = point(pts.get(1));
                int x1 = Math.min(a[0], b[0]), x2 = Math.max(a[0], b[0]);
                int z1 = Math.min(a[1], b[1]), z2 = Math.max(a[1], b[1]);
                // Counter-clockwise on screen (z grows downward).
                List<int[]> ring = List.of(new int[]{x1, z1}, new int[]{x1, z2}, new int[]{x2, z2}, new int[]{x2, z1});
                add(out, seen, dim, layer, ring, List.of(), stroke, strokeOpacity, weight, fill, fillOpacity, title);
            }
            case "polygon" -> {
                List<List<int[]>> rings = rings(m.get("points"));
                if (rings.isEmpty()) return;
                add(out, seen, dim, layer, rings.get(0), rings.subList(1, rings.size()), stroke, strokeOpacity, weight, fill, fillOpacity, title);
            }
            case "multipolygon" -> {
                for (JsonElement poly : m.getAsJsonArray("points")) {
                    List<List<int[]>> rings = rings(poly);
                    if (rings.isEmpty()) continue;
                    add(out, seen, dim, layer, rings.get(0), rings.subList(1, rings.size()), stroke, strokeOpacity, weight, fill, fillOpacity, title);
                }
            }
            case "polyline", "multipolyline" -> {
                if (!cfg.showWorldBorder) return;
                // Map mods have no line primitive: draw closed lines as unfilled polygons. No title: JourneyMap
                // hit-tests the whole polygon area, so a titled world border would show "World Border" everywhere
                // inside it and prepend it to every claim's tooltip.
                for (List<int[]> line : rings(m.get("points"))) {
                    if (line.size() >= 3) {
                        add(out, seen, dim, layer, line, List.of(), stroke, strokeOpacity, Math.max(weight, 2f), stroke, 0f, "");
                    }
                }
            }
            case "circle", "ellipse" -> {
                int[] c = point(m.get("center"));
                double rx, rz;
                if (m.has("radius")) {
                    rx = rz = m.get("radius").getAsDouble();
                } else {
                    rx = m.has("radiusX") ? m.get("radiusX").getAsDouble() : 8;
                    rz = m.has("radiusZ") ? m.get("radiusZ").getAsDouble() : rx;
                }
                List<int[]> ring = new ArrayList<>();
                for (int i = 0; i < 32; i++) {
                    double ang = -2 * Math.PI * i / 32.0;
                    ring.add(new int[]{(int) Math.round(c[0] + rx * Math.cos(ang)), (int) Math.round(c[1] + rz * Math.sin(ang))});
                }
                add(out, seen, dim, layer, ring, List.of(), stroke, strokeOpacity, weight, fill, fillOpacity, title);
            }
            default -> {
                // icons etc. are not drawn
            }
        }
    }

    private static void add(List<ClaimShape> out, Set<String> seen, ResourceKey<Level> dim, String layer,
                            List<int[]> ring, List<List<int[]>> holes,
                            int stroke, float strokeOpacity, float weight, int fill, float fillOpacity, String title) {
        if (ring.size() < 3) return;
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        StringBuilder key = new StringBuilder(dim.identifier().toString()).append('|').append(layer).append('|');
        for (int[] p : ring) {
            minX = Math.min(minX, p[0]);
            maxX = Math.max(maxX, p[0]);
            minZ = Math.min(minZ, p[1]);
            maxZ = Math.max(maxZ, p[1]);
            key.append(p[0]).append(',').append(p[1]).append(';');
        }
        key.append('|').append(Integer.toHexString(stroke)).append(Integer.toHexString(fill)).append('|').append(title.hashCode());
        String k = key.toString();
        if (!seen.add(k)) return;
        out.add(new ClaimShape(k, dim, ring, holes, minX, minZ, maxX, maxZ,
                stroke, clamp01(strokeOpacity), weight, fill, clamp01(fillOpacity), title, layer));
    }

    /** Accepts a single ring ([{x,z},...]) or a list of rings ([[{x,z},...],...]). */
    private static List<List<int[]>> rings(JsonElement el) {
        List<List<int[]>> rings = new ArrayList<>();
        if (el == null || !el.isJsonArray()) return rings;
        JsonArray arr = el.getAsJsonArray();
        if (arr.isEmpty()) return rings;
        if (arr.get(0).isJsonObject()) {
            rings.add(ring(arr));
        } else {
            for (JsonElement r : arr) {
                if (r.isJsonArray()) {
                    JsonArray ra = r.getAsJsonArray();
                    if (!ra.isEmpty() && ra.get(0).isJsonObject()) rings.add(ring(ra));
                }
            }
        }
        return rings;
    }

    private static List<int[]> ring(JsonArray arr) {
        List<int[]> pts = new ArrayList<>(arr.size());
        for (JsonElement p : arr) pts.add(point(p));
        // drop explicit closing point
        if (pts.size() > 1) {
            int[] f = pts.get(0), l = pts.get(pts.size() - 1);
            if (f[0] == l[0] && f[1] == l[1]) pts.remove(pts.size() - 1);
        }
        return pts;
    }

    private static int[] point(JsonElement el) {
        JsonObject o = el.getAsJsonObject();
        return new int[]{(int) Math.round(o.get("x").getAsDouble()), (int) Math.round(o.get("z").getAsDouble())};
    }

    private static String str(JsonObject o, String k, String def) {
        JsonElement e = o.get(k);
        return e == null || e.isJsonNull() ? def : e.getAsString();
    }

    private static float num(JsonObject o, String k, float def) {
        JsonElement e = o.get(k);
        return e == null || e.isJsonNull() ? def : e.getAsFloat();
    }

    private static int color(JsonObject o, String k, int def) {
        String s = str(o, k, null);
        if (s == null) return def;
        s = s.trim();
        if (s.startsWith("#")) s = s.substring(1);
        try {
            if (s.length() == 3) {
                s = "" + s.charAt(0) + s.charAt(0) + s.charAt(1) + s.charAt(1) + s.charAt(2) + s.charAt(2);
            }
            if (s.length() == 8) s = s.substring(0, 6);
            return Integer.parseInt(s, 16) & 0xFFFFFF;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static float clamp01(float f) {
        return Math.max(0f, Math.min(1f, f));
    }

    static String stripHtml(String html) {
        if (html == null || html.isEmpty()) return "";
        String s = html.replaceAll("(?i)<br\\s*/?>", "\n").replaceAll("<[^>]*>", "");
        s = s.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&");
        return s.trim();
    }
}
