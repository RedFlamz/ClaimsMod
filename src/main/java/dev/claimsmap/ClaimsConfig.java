package dev.claimsmap;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Simple JSON config stored at config/claimsmap.json. */
public final class ClaimsConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** One web map the player can pick for a world (e.g. one Blossomcraft server behind the hub). */
    public static final class MapProfile {
        public String name;
        public String url;

        public MapProfile() {
        }

        public MapProfile(String name, String url) {
            this.name = name;
            this.url = url;
        }
    }

    /** The web maps to choose from. Edit this list to add/rename servers. */
    public List<MapProfile> maps = defaultMaps();
    /**
     * When joining a world on a server whose address contains this text (case-insensitive) that hasn't been
     * assigned a map yet, ask which map it is. Empty = ask on every multiplayer server.
     */
    public String promptServerMatch = "blossomcraft";
    /**
     * Detect the server on join / server change from the tab list header & footer (Blossomcraft shows the
     * server name there; the own tab name and sidebar title are checked too). A detected server wins over the
     * remembered choice and is remembered for the world.
     */
    public boolean autoDetectServer = true;
    /** How often claims are re-checked (cheap: unchanged data is not downloaded again). */
    public int refreshMinutes = 15;
    /** Whether claims are drawn (toggled by the fullscreen map side button). */
    public boolean showClaims = true;
    /** Draw squaremap polylines such as the world border. */
    public boolean showWorldBorder = true;
    /** Show claims on the minimap as well as the fullscreen map. */
    public boolean showOnMinimap = true;
    /** Fill opacity used when the marker JSON doesn't specify one (squaremap/Leaflet default is 0.2). */
    public float defaultFillOpacity = 0.2f;
    /**
     * Upper bound on claim overlays registered with JourneyMap at once. When more are in view
     * (zoomed far out) the largest claims win. Keeps the fullscreen map smooth.
     */
    public int maxOverlays = 6000;
    /** Show map areas filled in from squaremap tiles. */
    public boolean showFills = true;
    /** Largest selection (blocks per side) allowed for a map fill import. */
    public int maxFillSize = 8192;

    /** Legacy (1.0 - 1.3): single map URL. Migrated into {@link #maps} on load. */
    public String mapUrl;

    static List<MapProfile> defaultMaps() {
        List<MapProfile> l = new ArrayList<>();
        l.add(new MapProfile("Lotus", "https://lotus.blossomcraft.org"));
        l.add(new MapProfile("Cherry", "https://cherry.blossomcraft.org"));
        l.add(new MapProfile("Spirit", "https://spirit.blossomcraft.org"));
        l.add(new MapProfile("Tulip", "https://tulip.blossomcraft.org"));
        return l;
    }

    public MapProfile profile(String name) {
        if (name == null) return null;
        for (MapProfile p : maps) if (p.name.equalsIgnoreCase(name)) return p;
        return null;
    }

    public ClaimsConfig copy() {
        ClaimsConfig c = new ClaimsConfig();
        c.maps = new ArrayList<>();
        for (MapProfile p : maps) c.maps.add(new MapProfile(p.name, p.url));
        c.promptServerMatch = promptServerMatch;
        c.autoDetectServer = autoDetectServer;
        c.refreshMinutes = refreshMinutes;
        c.showClaims = showClaims;
        c.showWorldBorder = showWorldBorder;
        c.showOnMinimap = showOnMinimap;
        c.defaultFillOpacity = defaultFillOpacity;
        c.maxOverlays = maxOverlays;
        c.showFills = showFills;
        c.maxFillSize = maxFillSize;
        return c;
    }

    /** Clamp/normalize values (used after loading and after editing in the config screen). */
    public void sanitize() {
        if (refreshMinutes < 1) refreshMinutes = 1;
        if (refreshMinutes > 24 * 60) refreshMinutes = 24 * 60;
        if (maxOverlays < 100) maxOverlays = 100;
        if (maxFillSize < 512) maxFillSize = 512;
        if (maxFillSize > 32768) maxFillSize = 32768;
        defaultFillOpacity = Math.max(0f, Math.min(1f, defaultFillOpacity));
        if (promptServerMatch == null) promptServerMatch = "";
        if (maps == null || maps.isEmpty()) maps = defaultMaps();
        maps.removeIf(p -> p == null || p.name == null || p.name.isBlank() || p.url == null || p.url.isBlank());
        for (MapProfile p : maps) {
            p.name = p.name.trim();
            p.url = normalizeUrl(p.url);
        }
        // Migrate the old single-URL setting.
        if (mapUrl != null && !mapUrl.isBlank()) {
            String u = normalizeUrl(mapUrl);
            boolean known = maps.stream().anyMatch(p -> p.url.equalsIgnoreCase(u));
            if (!known) maps.add(new MapProfile("Custom", u));
            mapUrl = null;
        }
    }

    public static String normalizeUrl(String url) {
        String u = url.trim();
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://" + u;
        return u;
    }

    /** Replace the live config with {@code edited}, save it to disk. */
    public static void replace(ClaimsConfig edited) {
        edited.sanitize();
        instance = edited;
        edited.save();
    }

    private static ClaimsConfig instance;

    private static Path path() {
        return FabricLoader.getInstance().getConfigDir().resolve("claimsmap.json");
    }

    public static ClaimsConfig get() {
        if (instance == null) instance = load();
        return instance;
    }

    private static ClaimsConfig load() {
        ClaimsConfig cfg = null;
        Path path = path();
        if (Files.exists(path)) {
            try (Reader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                cfg = GSON.fromJson(r, ClaimsConfig.class);
            } catch (Exception e) {
                ClaimsMapClient.LOGGER.warn("Failed to read {}, using defaults", path, e);
            }
        }
        if (cfg == null) cfg = new ClaimsConfig();
        cfg.sanitize();
        instance = cfg;
        cfg.save();
        return cfg;
    }

    public void save() {
        Path path = path();
        try {
            Files.createDirectories(path.getParent());
            try (Writer w = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                GSON.toJson(this, w);
            }
        } catch (Exception e) {
            ClaimsMapClient.LOGGER.warn("Failed to save {}", path, e);
        }
    }
}
