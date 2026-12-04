package dev.claimsmap.fill;

import dev.claimsmap.ClaimData;
import dev.claimsmap.ClaimsConfig;
import dev.claimsmap.ClaimsMapClient;
import journeymap.api.v2.client.IClientAPI;
import journeymap.api.v2.client.display.Context;
import journeymap.api.v2.client.display.PolygonOverlay;
import journeymap.api.v2.client.model.MapPolygon;
import journeymap.api.v2.client.model.ShapeProperties;
import journeymap.api.v2.client.util.UIState;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Shows filled areas (from {@link FillAreas}) on JourneyMap as textured polygons. JourneyMap only. Client thread only (except the PNG loader).
 * <p>
 * Images are loaded lazily for regions near what's on screen, uploaded as textures a few per tick, and
 * released again when they leave the view. Zoomed out, 128x128 versions are used; at most
 * {@link #MAX_FULL_RES} full-resolution textures are kept.
 */
public final class FillOverlayManager {
    private static final FillOverlayManager INSTANCE = new FillOverlayManager();
    private static final int R = FillStore.REGION;
    private static final int MAX_FULL_RES = 48;
    private static final double LOW_RES_BELOW_PPB = 0.35; // pixels per block
    private static final long TICK_BUDGET_NANOS = 3_000_000L;

    private final ExecutorService loader = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ClaimsMap-FillLoader");
        t.setDaemon(true);
        return t;
    });

    private IClientAPI api;

    private record View(ResourceKey<Level> dim, double minX, double minZ, double maxX, double maxZ, double ppb) {
    }

    private record Tile(FillStore.FillArea area, ResourceKey<Level> dim, int rx, int rz, boolean low) {
        String key() {
            return area.id + ":" + rx + ":" + rz + (low ? ":L" : ":F");
        }
    }

    private record Loaded(PolygonOverlay overlay, Identifier texture) {
    }

    private record Ready(Tile tile, int[] pixels) {
    }

    private final Map<Context.UI, View> views = new EnumMap<>(Context.UI.class);
    private final Map<String, Tile> desired = new HashMap<>();
    private final Map<String, Loaded> loaded = new HashMap<>();
    private final Set<String> loading = new HashSet<>();
    private final ConcurrentLinkedQueue<Ready> ready = new ConcurrentLinkedQueue<>();
    private final List<Identifier> pendingRelease = new ArrayList<>();
    private boolean dirty = true;

    public static FillOverlayManager get() {
        return INSTANCE;
    }

    public void setApi(IClientAPI api) {
        this.api = api;
    }


    // ================================================================ inputs

    public void onDisplayUpdate(UIState state) {
        if (state == null || state.ui == null || state.ui == Context.UI.Webmap) return;
        if (!state.active || state.dimension == null || state.blockBounds == null) {
            if (views.remove(state.ui) != null) dirty = true;
            return;
        }
        double w = state.blockBounds.maxX - state.blockBounds.minX;
        double ppb = state.displayBounds != null && w > 0 ? state.displayBounds.width / w : 1;
        View v = new View(state.dimension, state.blockBounds.minX, state.blockBounds.minZ,
                state.blockBounds.maxX, state.blockBounds.maxZ, ppb);
        View old = views.put(state.ui, v);
        if (old == null || !sameRegions(old, v)) dirty = true;
    }

    /** Only recompute when the set of regions in view or the detail level changes. */
    private static boolean sameRegions(View a, View b) {
        return a.dim().equals(b.dim())
                && (a.ppb() < LOW_RES_BELOW_PPB) == (b.ppb() < LOW_RES_BELOW_PPB)
                && Math.floorDiv((int) a.minX() - 256, R) == Math.floorDiv((int) b.minX() - 256, R)
                && Math.floorDiv((int) a.maxX() + 256, R) == Math.floorDiv((int) b.maxX() + 256, R)
                && Math.floorDiv((int) a.minZ() - 256, R) == Math.floorDiv((int) b.minZ() - 256, R)
                && Math.floorDiv((int) a.maxZ() + 256, R) == Math.floorDiv((int) b.maxZ() + 256, R);
    }

    public void onMappingChanged() {
        views.clear();
        unloadAll();
    }

    public void markDirty() {
        dirty = true;
    }

    /** Another web map became active: area ids are per map, so drop every loaded tile. */
    public void onMapChanged() {
        unloadAll();
    }

    /** The filled areas changed (added, deleted, other map): drop tiles of areas that are gone and recompute. */
    public void onAreasChanged() {
        java.util.Set<String> ids = new HashSet<>();
        for (FillStore.FillArea a : FillAreas.all()) ids.add(a.id + ":");
        unloadWhere(k -> !ids.contains(k.substring(0, k.indexOf(':') + 1)));
        dirty = true;
    }
    // ================================================================ per tick

    public void tick() {
        if (!pendingRelease.isEmpty()) {
            Minecraft mc = Minecraft.getInstance();
            for (Identifier id : pendingRelease) mc.getTextureManager().release(id);
            pendingRelease.clear();
        }
        if (api == null) return;
        if (dirty) {
            dirty = false;
            recompute();
        }
        long deadline = System.nanoTime() + TICK_BUDGET_NANOS;
        Ready r;
        while (System.nanoTime() < deadline && (r = ready.poll()) != null) {
            String key = r.tile().key();
            loading.remove(key);
            if (r.pixels() == null || !desired.containsKey(key) || loaded.containsKey(key)) continue;
            upload(r.tile(), r.pixels());
        }
    }

    private void recompute() {
        desired.clear();
        ClaimsConfig cfg = ClaimsConfig.get();
        if (cfg.showFills && ClaimData.hasMap()) {
            List<Tile> full = new ArrayList<>();
            double cx = 0, cz = 0;
            for (View v : views.values()) {
                cx = (v.minX() + v.maxX()) / 2;
                cz = (v.minZ() + v.maxZ()) / 2;
                String d = v.dim().identifier().toString();
                boolean low = v.ppb() < LOW_RES_BELOW_PPB;
                for (FillStore.FillArea a : FillAreas.all()) {
                    if (!a.dimension.equals(d)) continue;
                    if (a.maxX < v.minX() - 256 || a.minX > v.maxX() + 256 || a.maxZ < v.minZ() - 256 || a.minZ > v.maxZ() + 256)
                        continue;
                    for (int[] reg : a.regions) {
                        int x0 = reg[0] * R, z0 = reg[1] * R;
                        if (x0 + R < v.minX() - 256 || x0 > v.maxX() + 256 || z0 + R < v.minZ() - 256 || z0 > v.maxZ() + 256)
                            continue;
                        Tile t = new Tile(a, v.dim(), reg[0], reg[1], low);
                        if (low) desired.putIfAbsent(t.key(), t);
                        else full.add(t);
                    }
                }
            }
            // Limit full-resolution textures; the rest fall back to the low-res version.
            double fx = cx, fz = cz;
            full.sort(Comparator.comparingDouble(t -> sq(t.rx() * R + R / 2.0 - fx) + sq(t.rz() * R + R / 2.0 - fz)));
            for (int i = 0; i < full.size(); i++) {
                Tile t = full.get(i);
                if (i >= MAX_FULL_RES) t = new Tile(t.area(), t.dim(), t.rx(), t.rz(), true);
                desired.putIfAbsent(t.key(), t);
            }
        }

        unloadWhere(k -> !desired.containsKey(k));
        for (Tile t : desired.values()) {
            String key = t.key();
            if (loaded.containsKey(key) || !loading.add(key)) continue;
            loader.execute(() -> {
                int size = t.low() ? FillStore.LOW : R;
                int[] px = FillStore.readArgb(FillStore.areaImage(t.area().id, t.rx(), t.rz(), t.low()), size);
                ready.add(new Ready(t, px));
            });
        }
    }

    private static double sq(double d) {
        return d * d;
    }

    private void upload(Tile t, int[] px) {
        int size = t.low() ? FillStore.LOW : R;
        Identifier id = Identifier.fromNamespaceAndPath(ClaimsMapClient.MOD_ID,
                "fill/" + t.area().id + "/" + t.rx() + "_" + t.rz() + (t.low() ? "_low" : ""));
        NativeImage img = new NativeImage(size, size, false);
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) img.setPixel(x, y, px[y * size + x]);
        Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(() -> "claimsmap fill " + id, img));

        // Drawn as a textured polygon (not an ImageOverlay): JourneyMap renders polygons in their own layer
        // underneath images, so this is the only way to keep claims drawn on top of the fill.
        // Texture mapping: u = (blockX - texturePositionX) / (textureWidth * textureScaleX).
        int x0 = t.rx() * R, z0 = t.rz() * R;
        double scale = (double) R / size;
        ShapeProperties props = new ShapeProperties()
                .setStrokeOpacity(0f).setStrokeWidth(0f)
                .setFillColor(0xFFFFFF).setFillOpacity(1f)
                .setImageLocation(id)
                .setTexturePositionX(x0).setTexturePositionY(z0)
                .setTextureScaleX(scale).setTextureScaleY(scale);
        MapPolygon square = new MapPolygon(new BlockPos(x0, 64, z0), new BlockPos(x0, 64, z0 + R),
                new BlockPos(x0 + R, 64, z0 + R), new BlockPos(x0 + R, 64, z0));
        PolygonOverlay overlay = new PolygonOverlay(ClaimsMapClient.MOD_ID, t.dim(), props, square);
        overlay.setOverlayGroupName("Map fill");
        overlay.setActiveUIs(Context.UI.Fullscreen, Context.UI.Minimap);
        overlay.setActiveMapTypes(Context.MapType.Day);
        overlay.setDisplayOrder(-100000 + t.area().id); // under claims; newer fills on top of older ones
        try {
            api.show(overlay);
            loaded.put(t.key(), new Loaded(overlay, id));
        } catch (Exception e) {
            ClaimsMapClient.LOGGER.warn("JourneyMap rejected fill overlay: {}", e.toString());
            pendingRelease.add(id);
        }
    }

    private void unloadWhere(java.util.function.Predicate<String> pred) {
        Iterator<Map.Entry<String, Loaded>> it = loaded.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Loaded> e = it.next();
            if (!pred.test(e.getKey())) continue;
            if (api != null) api.remove(e.getValue().overlay());
            pendingRelease.add(e.getValue().texture()); // released next tick, after JourneyMap stops drawing it
            it.remove();
        }
    }

    private void unloadAll() {
        unloadWhere(k -> true);
        desired.clear();
        dirty = true;
    }
}
