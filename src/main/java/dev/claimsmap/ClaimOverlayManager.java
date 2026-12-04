package dev.claimsmap;

import journeymap.api.v2.client.IClientAPI;
import journeymap.api.v2.client.display.Context;
import journeymap.api.v2.client.display.PolygonOverlay;
import journeymap.api.v2.client.fullscreen.IThemeButton;
import journeymap.api.v2.client.model.MapPolygon;
import journeymap.api.v2.client.model.ShapeProperties;
import journeymap.api.v2.client.util.UIState;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Owns all JourneyMap claim overlays (JourneyMap only - never touch this class unless
 * {@link MapIntegrations#JOURNEYMAP}). The claim data itself lives in {@link ClaimData}. Client thread only.
 *
 * <h2>Performance strategy</h2>
 * <ul>
 *   <li><b>Spatial grid:</b> claims are bucketed into 512-block cells so a view only touches nearby claims.</li>
 *   <li><b>Loaded windows with hysteresis:</b> each view (minimap / fullscreen) loads a region larger than what is
 *       visible. Panning inside that region does no work at all; only leaving it (or a significant zoom change)
 *       triggers a recompute.</li>
 *   <li><b>Level of detail that follows the zoom</b> (per view - minimap and fullscreen zoom independently):
 *       zoomed in, outlines get thicker (up to 3 px); zoomed out, small claims lose their outline and the
 *       tiniest are skipped, so the map stays readable and cheap. At most {@link ClaimsConfig#maxOverlays}
 *       overlays exist at once (largest claims win). JourneyMap only - Xaero's maps draw claims in block units,
 *       which scale with zoom by themselves.</li>
 *   <li><b>Time-sliced updates:</b> overlay additions/removals are queued and applied a few milliseconds per tick,
 *       closest-to-view first, so a large change never causes a frame spike.</li>
 *   <li><b>Object reuse:</b> overlays and shape styles are cached and reused; unchanged claims survive data
 *       refreshes without being recreated.</li>
 * </ul>
 */
public final class ClaimOverlayManager {
    private static final ClaimOverlayManager INSTANCE = new ClaimOverlayManager();


    private static final double MIN_PIXELS = 1.5;
    /** Zoomed far out (below this many pixels per block) claims smaller than {@link #MIN_PIXELS_FAR} are skipped. */
    private static final double FAR_PPB = 0.25;
    private static final double MIN_PIXELS_FAR = 3;
    private static final char SEP = '\u0001';
    /** Per-tick time budget for registering/removing overlays with JourneyMap. */
    private static final long TICK_BUDGET_NANOS = 4_000_000L;

    private IClientAPI api;
    private IThemeButton button;

    // ---- views
    private final Map<Context.UI, Window> windows = new EnumMap<>(Context.UI.class);

    // ---- overlays
    private final Map<String, PolygonOverlay> shown = new HashMap<>();
    private final Map<String, PolygonOverlay> overlayCache = new HashMap<>();
    private final Map<String, ShapeProperties> styleCache = new HashMap<>();
    private final ArrayDeque<Want> pendingAdds = new ArrayDeque<>();
    private final ArrayDeque<String> pendingRemovals = new ArrayDeque<>();
    private boolean dirty;

    /** The region loaded for one map view, with the zoom (pixels per block) it was loaded at. */
    private record Window(ResourceKey<Level> dim, int minX, int minZ, int maxX, int maxZ,
                          double minBlocks, double centerX, double centerZ, double ppb) {
        boolean contains(double x1, double z1, double x2, double z2) {
            return x1 >= minX && z1 >= minZ && x2 <= maxX && z2 <= maxZ;
        }
    }

    /** One overlay to show: a claim, drawn with an outline of {@code strokeWidth} px (0 = none), in one view. */
    private record Want(ClaimShape shape, float strokeWidth, Context.UI ui) {
        String key() {
            return shape.key() + SEP + strokeWidth + SEP + ui.name();
        }
    }

    private static String shapeKeyOf(String overlayKey) {
        int a = overlayKey.lastIndexOf(SEP);
        int b = a > 0 ? overlayKey.lastIndexOf(SEP, a - 1) : -1;
        return b >= 0 ? overlayKey.substring(0, b) : overlayKey;
    }

    // ================================================================ level of detail

    /** Zoom step of a view; a window is reloaded when its view crosses into another step. */
    private static int lodStep(double ppb) {
        if (ppb >= 6) return 4;
        if (ppb >= 3) return 3;
        if (ppb >= 1) return 2;
        if (ppb >= FAR_PPB) return 1;
        return 0;
    }

    /** Outline width in pixels for claim {@code s} at {@code ppb} pixels per block (0 = fill only). */
    private static float strokeFor(ClaimShape s, double ppb) {
        if (s.strokeOpacity() <= 0) return 0;
        float base = Math.max(1f, s.strokeWidth());
        double screen = Math.max(s.maxX() - s.minX(), s.maxZ() - s.minZ()) * ppb;
        return switch (lodStep(ppb)) {
            case 4 -> base * 3;
            case 3 -> base * 2;
            case 2 -> base;
            case 1 -> screen >= 8 ? base : 0;
            default -> screen >= 16 ? base : 0;
        };
    }

    public static ClaimOverlayManager get() {
        return INSTANCE;
    }

    // ================================================================ inputs

    void setApi(IClientAPI api) {
        this.api = api;
    }

    /** New claim data arrived (already stored in {@link ClaimData}). */
    void onDataChanged(ClaimIndex newIndex) {
        // Keys encode geometry + style + title, so anything still present is unchanged and can stay on the map.
        overlayCache.keySet().removeIf(k -> !newIndex.keys.contains(shapeKeyOf(k)));
        dirty = true;
        updateButtonTooltip();
    }

    /** The world's map changed (or the player left): drop everything from the previous map. */
    void onMapChanged() {
        clearOverlays();
        overlayCache.clear();
        updateButtonTooltip();
    }

    void onDisplayUpdate(UIState state) {
        if (state == null || state.ui == null || state.ui == Context.UI.Webmap) return;
        if (!state.active || state.dimension == null || state.blockBounds == null) {
            if (windows.remove(state.ui) != null) dirty = true;
            return;
        }
        double viewW = state.blockBounds.maxX - state.blockBounds.minX;
        double pixelsPerBlock = state.displayBounds != null && state.displayBounds.width > 0 && viewW > 0
                ? state.displayBounds.width / viewW : 0;
        double minPixels = pixelsPerBlock > 0 && pixelsPerBlock < FAR_PPB ? MIN_PIXELS_FAR : MIN_PIXELS;
        double minBlocks = pixelsPerBlock > 0 ? minPixels / pixelsPerBlock : 0;
        Window w = windows.get(state.ui);
        boolean needsReload = w == null
                || !w.dim().equals(state.dimension)
                // keep a small margin so we reload slightly before the edge becomes visible
                || !w.contains(state.blockBounds.minX - 32, state.blockBounds.minZ - 32,
                state.blockBounds.maxX + 32, state.blockBounds.maxZ + 32)
                // zoomed in a lot since the window was built: shrink it so far-away claims are released
                || (w.maxX() - w.minX()) > Math.max(4 * viewW, 4096)
                || lodChanged(w.minBlocks(), minBlocks)
                || lodStep(w.ppb()) != lodStep(pixelsPerBlock);
        if (needsReload) {
            windows.put(state.ui, newWindow(state, minBlocks, pixelsPerBlock));
            dirty = true;
        }
    }

    void onMappingChanged() {
        windows.clear();
        clearOverlays();
    }

    void setButton(IThemeButton button) {
        this.button = button;
        updateButtonTooltip();
    }


    /** Re-evaluate what should be visible (e.g. after a settings change). */
    public void markDirty() {
        dirty = true;
    }

    /** Throw away every overlay and rebuild (needed when overlay properties such as active UIs change). */
    public void rebuildOverlays() {
        clearOverlays();
        overlayCache.clear();
        styleCache.clear();
        dirty = true;
    }

    // ================================================================ per tick

    /** Called every client tick. Recomputes when needed and applies queued changes within a time budget. */
    public void tick() {
        if (api == null) return;
        if (dirty) {
            dirty = false;
            recompute();
        }
        if (pendingRemovals.isEmpty() && pendingAdds.isEmpty()) return;

        long deadline = System.nanoTime() + TICK_BUDGET_NANOS;
        int ops = 0;
        while (!pendingRemovals.isEmpty()) {
            PolygonOverlay o = shown.remove(pendingRemovals.poll());
            if (o != null) api.remove(o);
            if ((++ops & 63) == 0 && System.nanoTime() > deadline) return;
        }
        while (!pendingAdds.isEmpty()) {
            Want want = pendingAdds.poll();
            String key = want.key();
            if (shown.containsKey(key)) continue;
            PolygonOverlay overlay = overlayCache.computeIfAbsent(key, k -> createOverlay(want));
            try {
                api.show(overlay);
                shown.put(key, overlay);
            } catch (Exception ex) {
                ClaimsMapClient.LOGGER.warn("JourneyMap rejected claim overlay: {}", ex.toString());
                pendingAdds.clear();
                return;
            }
            if ((++ops & 15) == 0 && System.nanoTime() > deadline) return;
        }
    }

    private void recompute() {
        ClaimsConfig cfg = ClaimsConfig.get();
        Map<String, Want> desired = new HashMap<>();
        if (cfg.showClaims && ClaimData.hasMap()) {
            for (Map.Entry<Context.UI, Window> e : windows.entrySet()) {
                if (e.getKey() == Context.UI.Minimap && !cfg.showOnMinimap) continue;
                collect(e.getKey(), e.getValue(), desired);
            }
        }

        List<Want> list = new ArrayList<>(desired.values());
        if (list.size() > cfg.maxOverlays) {
            // Too many to show smoothly: keep the biggest claims (the ones you can actually see when zoomed out).
            list.sort(Comparator.comparingLong((Want w) -> area(w.shape())).reversed());
            list = new ArrayList<>(list.subList(0, cfg.maxOverlays));
            desired.clear();
            for (Want w : list) desired.put(w.key(), w);
        }

        pendingRemovals.clear();
        for (String key : shown.keySet()) {
            if (!desired.containsKey(key)) pendingRemovals.add(key);
        }

        // Add closest-to-the-player's-view first so what you're looking at appears immediately.
        Window focus = windows.getOrDefault(Context.UI.Fullscreen, windows.get(Context.UI.Minimap));
        list.removeIf(w -> shown.containsKey(w.key()));
        if (focus != null) {
            double cx = focus.centerX(), cz = focus.centerZ();
            list.sort(Comparator.comparingDouble(w -> dist2(w.shape(), cx, cz)));
        }
        pendingAdds.clear();
        pendingAdds.addAll(list);
    }

    private void collect(Context.UI ui, Window w, Map<String, Want> out) {
        // forEachInBox reports each claim once even if it spans several grid cells.
        ClaimData.index().forEachInBox(w.dim(), w.minX(), w.minZ(), w.maxX() + 1, w.maxZ() + 1, s -> {
            if (Math.max(s.maxX() - s.minX(), s.maxZ() - s.minZ()) < w.minBlocks()) return;
            Want want = new Want(s, strokeFor(s, w.ppb()), ui);
            if (want.strokeWidth() == 0 && s.fillOpacity() <= 0) return; // outline-only shape with no outline
            out.putIfAbsent(want.key(), want);
        });
    }

    private static Window newWindow(UIState state, double minBlocks, double ppb) {
        double w = state.blockBounds.maxX - state.blockBounds.minX;
        double h = state.blockBounds.maxZ - state.blockBounds.minZ;
        // Load a generous area around the view so normal panning stays inside it.
        double padX = Math.max(384, w * 0.75), padZ = Math.max(384, h * 0.75);
        return new Window(state.dimension,
                (int) Math.floor(state.blockBounds.minX - padX), (int) Math.floor(state.blockBounds.minZ - padZ),
                (int) Math.ceil(state.blockBounds.maxX + padX), (int) Math.ceil(state.blockBounds.maxZ + padZ),
                minBlocks,
                (state.blockBounds.minX + state.blockBounds.maxX) / 2, (state.blockBounds.minZ + state.blockBounds.maxZ) / 2,
                ppb);
    }

    private static boolean lodChanged(double oldMin, double newMin) {
        if (oldMin <= 0.5 && newMin <= 0.5) return false; // zoomed in: everything is visible anyway
        double ratio = (newMin + 1e-6) / (oldMin + 1e-6);
        return ratio > 1.5 || ratio < 0.66;
    }


    private static long area(ClaimShape s) {
        return (long) (s.maxX() - s.minX()) * (s.maxZ() - s.minZ());
    }

    private static double dist2(ClaimShape s, double x, double z) {
        double dx = (s.minX() + s.maxX()) * 0.5 - x, dz = (s.minZ() + s.maxZ()) * 0.5 - z;
        return dx * dx + dz * dz;
    }

    // ================================================================ overlays

    private PolygonOverlay createOverlay(Want want) {
        ClaimShape s = want.shape();
        MapPolygon outer = toPolygon(s.outline());
        ShapeProperties props = style(s, want.strokeWidth());
        PolygonOverlay overlay;
        if (s.holes().isEmpty()) {
            overlay = new PolygonOverlay(ClaimsMapClient.MOD_ID, s.dimension(), props, outer);
        } else {
            List<MapPolygon> holes = new ArrayList<>(s.holes().size());
            for (List<int[]> h : s.holes()) holes.add(toPolygon(h));
            overlay = new PolygonOverlay(ClaimsMapClient.MOD_ID, s.dimension(), props, outer, holes);
        }
        overlay.setOverlayGroupName("Claims");
        if (!s.title().isEmpty()) overlay.setTitle(s.title());
        // One overlay per view, so the minimap and the fullscreen map each get the detail for their own zoom.
        overlay.setActiveUIs(want.ui());
        return overlay;
    }

    /** Claims share a handful of styles; reuse one ShapeProperties per style and outline width. */
    private ShapeProperties style(ClaimShape s, float strokeWidth) {
        String key = s.strokeColor() + "/" + s.fillColor() + "/" + s.strokeOpacity() + "/" + s.fillOpacity() + "/" + strokeWidth;
        return styleCache.computeIfAbsent(key, k -> new ShapeProperties()
                .setStrokeColor(s.strokeColor())
                .setStrokeOpacity(strokeWidth > 0 ? s.strokeOpacity() : 0f)
                .setStrokeWidth(strokeWidth)
                .setFillColor(s.fillColor())
                .setFillOpacity(s.fillOpacity()));
    }

    private static MapPolygon toPolygon(List<int[]> pts) {
        List<BlockPos> list = new ArrayList<>(pts.size());
        for (int[] p : pts) list.add(new BlockPos(p[0], 64, p[1]));
        return new MapPolygon(list);
    }

    private void clearOverlays() {
        // Remove only our own claim overlays: map fill and the selection preview are polygons from this mod too.
        if (api != null) for (PolygonOverlay o : shown.values()) api.remove(o);
        shown.clear();
        pendingAdds.clear();
        pendingRemovals.clear();
        dirty = true;
    }

    // ================================================================ status

    public int shownCount() {
        return shown.size();
    }

    void updateButtonTooltip() {
        if (button == null) return;
        ClaimsConfig cfg = ClaimsConfig.get();
        // Claims can also be toggled by key binding or in the settings screen: keep the side button in sync.
        if (!Boolean.valueOf(cfg.showClaims).equals(button.getToggled())) button.setToggled(cfg.showClaims);
        button.setTooltip("Toggle land claims overlay", ClaimData.statusLine(),
                "Checks for changes every " + cfg.refreshMinutes + " min");
    }

}
