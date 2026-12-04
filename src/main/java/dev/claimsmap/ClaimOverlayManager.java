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

// JourneyMap claim overlays - only touch this when JourneyMap is installed
public final class ClaimOverlayManager {
    private static final ClaimOverlayManager INSTANCE = new ClaimOverlayManager();

    private static final int CELL_SHIFT = ClaimIndex.CELL_SHIFT;
    private static final double MIN_PIXELS = 1.5;
    private static final long TICK_BUDGET_NANOS = 4_000_000L;

    private IClientAPI api;
    private IThemeButton button;

    private final Map<Context.UI, Window> windows = new EnumMap<>(Context.UI.class);

    private final Map<String, PolygonOverlay> shown = new HashMap<>();
    private final Map<String, PolygonOverlay> overlayCache = new HashMap<>();
    private final Map<String, ShapeProperties> styleCache = new HashMap<>();
    private final ArrayDeque<ClaimShape> pendingAdds = new ArrayDeque<>();
    private final ArrayDeque<String> pendingRemovals = new ArrayDeque<>();
    private boolean dirty;

    private record Window(ResourceKey<Level> dim, int minX, int minZ, int maxX, int maxZ,
                          double minBlocks, double centerX, double centerZ) {
        boolean contains(double x1, double z1, double x2, double z2) {
            return x1 >= minX && z1 >= minZ && x2 <= maxX && z2 <= maxZ;
        }
    }

    public static ClaimOverlayManager get() {
        return INSTANCE;
    }

    void setApi(IClientAPI api) {
        this.api = api;
    }

    void onDataChanged(ClaimIndex newIndex) {
        // keys include geometry + style + title so anything still in the index is unchanged
        overlayCache.keySet().retainAll(newIndex.keys);
        dirty = true;
        updateButtonTooltip();
    }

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
        double minBlocks = pixelsPerBlock > 0 ? MIN_PIXELS / pixelsPerBlock : 0;
        Window w = windows.get(state.ui);
        boolean needsReload = w == null
                || !w.dim().equals(state.dimension)
                || !w.contains(state.blockBounds.minX - 32, state.blockBounds.minZ - 32,
                state.blockBounds.maxX + 32, state.blockBounds.maxZ + 32)
                || (w.maxX() - w.minX()) > Math.max(4 * viewW, 4096)
                || lodChanged(w.minBlocks(), minBlocks);
        if (needsReload) {
            windows.put(state.ui, newWindow(state, minBlocks));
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

    public void markDirty() {
        dirty = true;
    }

    // active UIs are fixed when an overlay is created so changing them means starting over
    public void rebuildOverlays() {
        clearOverlays();
        overlayCache.clear();
        styleCache.clear();
        dirty = true;
    }

    public void tick() {
        if (api == null) return;
        if (dirty) {
            dirty = false;
            recompute();
        }
        if (pendingRemovals.isEmpty() && pendingAdds.isEmpty()) return;

        // spread big changes over several ticks
        long deadline = System.nanoTime() + TICK_BUDGET_NANOS;
        int ops = 0;
        while (!pendingRemovals.isEmpty()) {
            PolygonOverlay o = shown.remove(pendingRemovals.poll());
            if (o != null) api.remove(o);
            if ((++ops & 63) == 0 && System.nanoTime() > deadline) return;
        }
        ClaimsConfig cfg = ClaimsConfig.get();
        while (!pendingAdds.isEmpty()) {
            ClaimShape s = pendingAdds.poll();
            if (shown.containsKey(s.key())) continue;
            PolygonOverlay overlay = overlayCache.computeIfAbsent(s.key(), k -> createOverlay(s, cfg));
            try {
                api.show(overlay);
                shown.put(s.key(), overlay);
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
        Map<String, ClaimShape> desired = new HashMap<>();
        if (cfg.showClaims && ClaimData.hasMap()) {
            for (Map.Entry<Context.UI, Window> e : windows.entrySet()) {
                if (e.getKey() == Context.UI.Minimap && !cfg.showOnMinimap) continue;
                collect(e.getValue(), desired);
            }
        }

        List<ClaimShape> list = new ArrayList<>(desired.values());
        if (list.size() > cfg.maxOverlays) {
            // too many - keep the biggest ones
            list.sort(Comparator.comparingLong(ClaimOverlayManager::area).reversed());
            list = new ArrayList<>(list.subList(0, cfg.maxOverlays));
            desired.clear();
            for (ClaimShape s : list) desired.put(s.key(), s);
        }

        pendingRemovals.clear();
        for (String key : shown.keySet()) {
            if (!desired.containsKey(key)) pendingRemovals.add(key);
        }

        Window focus = windows.getOrDefault(Context.UI.Fullscreen, windows.get(Context.UI.Minimap));
        list.removeIf(s -> shown.containsKey(s.key()));
        if (focus != null) {
            double cx = focus.centerX(), cz = focus.centerZ();
            list.sort(Comparator.comparingDouble(s -> dist2(s, cx, cz)));
        }
        pendingAdds.clear();
        pendingAdds.addAll(list);
    }

    private void collect(Window w, Map<String, ClaimShape> out) {
        ClaimIndex index = ClaimData.index();
        for (ClaimShape s : index.large.getOrDefault(w.dim(), List.of())) {
            if (intersects(s, w)) out.putIfAbsent(s.key(), s);
        }
        Map<Long, List<ClaimShape>> dimGrid = index.grid.get(w.dim());
        if (dimGrid == null) return;
        int cMinX = w.minX() >> CELL_SHIFT, cMaxX = w.maxX() >> CELL_SHIFT;
        int cMinZ = w.minZ() >> CELL_SHIFT, cMaxZ = w.maxZ() >> CELL_SHIFT;
        long cells = (long) (cMaxX - cMinX + 1) * (cMaxZ - cMinZ + 1);
        if (cells > dimGrid.size()) {
            for (List<ClaimShape> list : dimGrid.values()) addAll(list, out, w);
        } else {
            for (int cx = cMinX; cx <= cMaxX; cx++) {
                for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                    List<ClaimShape> list = dimGrid.get(ClaimIndex.cellKey(cx, cz));
                    if (list != null) addAll(list, out, w);
                }
            }
        }
    }

    private static void addAll(List<ClaimShape> list, Map<String, ClaimShape> out, Window w) {
        for (ClaimShape s : list) {
            if (!intersects(s, w)) continue;
            if (Math.max(s.maxX() - s.minX(), s.maxZ() - s.minZ()) < w.minBlocks()) continue;
            out.putIfAbsent(s.key(), s);
        }
    }

    private static Window newWindow(UIState state, double minBlocks) {
        double w = state.blockBounds.maxX - state.blockBounds.minX;
        double h = state.blockBounds.maxZ - state.blockBounds.minZ;
        double padX = Math.max(384, w * 0.75), padZ = Math.max(384, h * 0.75);
        return new Window(state.dimension,
                (int) Math.floor(state.blockBounds.minX - padX), (int) Math.floor(state.blockBounds.minZ - padZ),
                (int) Math.ceil(state.blockBounds.maxX + padX), (int) Math.ceil(state.blockBounds.maxZ + padZ),
                minBlocks,
                (state.blockBounds.minX + state.blockBounds.maxX) / 2, (state.blockBounds.minZ + state.blockBounds.maxZ) / 2);
    }

    private static boolean lodChanged(double oldMin, double newMin) {
        if (oldMin <= 0.5 && newMin <= 0.5) return false;
        double ratio = (newMin + 1e-6) / (oldMin + 1e-6);
        return ratio > 1.5 || ratio < 0.66;
    }

    private static boolean intersects(ClaimShape s, Window w) {
        return s.maxX() >= w.minX() && s.minX() <= w.maxX() && s.maxZ() >= w.minZ() && s.minZ() <= w.maxZ();
    }

    private static long area(ClaimShape s) {
        return (long) (s.maxX() - s.minX()) * (s.maxZ() - s.minZ());
    }

    private static double dist2(ClaimShape s, double x, double z) {
        double dx = (s.minX() + s.maxX()) * 0.5 - x, dz = (s.minZ() + s.maxZ()) * 0.5 - z;
        return dx * dx + dz * dz;
    }

    private PolygonOverlay createOverlay(ClaimShape s, ClaimsConfig cfg) {
        MapPolygon outer = toPolygon(s.outline());
        ShapeProperties props = style(s);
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
        if (cfg.showOnMinimap) {
            overlay.setActiveUIs(Context.UI.Fullscreen, Context.UI.Minimap);
        } else {
            overlay.setActiveUIs(Context.UI.Fullscreen);
        }
        return overlay;
    }

    private ShapeProperties style(ClaimShape s) {
        String key = s.strokeColor() + "/" + s.fillColor() + "/" + s.strokeOpacity() + "/" + s.fillOpacity() + "/" + s.strokeWidth();
        return styleCache.computeIfAbsent(key, k -> new ShapeProperties()
                .setStrokeColor(s.strokeColor())
                .setStrokeOpacity(s.strokeOpacity())
                .setStrokeWidth(s.strokeWidth())
                .setFillColor(s.fillColor())
                .setFillOpacity(s.fillOpacity()));
    }

    private static MapPolygon toPolygon(List<int[]> pts) {
        List<BlockPos> list = new ArrayList<>(pts.size());
        for (int[] p : pts) list.add(new BlockPos(p[0], 64, p[1]));
        return new MapPolygon(list);
    }

    private void clearOverlays() {
        if (api != null) for (PolygonOverlay o : shown.values()) api.remove(o);
        shown.clear();
        pendingAdds.clear();
        pendingRemovals.clear();
        dirty = true;
    }

    public int shownCount() {
        return shown.size();
    }

    void updateButtonTooltip() {
        if (button == null) return;
        ClaimsConfig cfg = ClaimsConfig.get();
        // keep the side button in sync if claims were toggled some other way
        if (!Boolean.valueOf(cfg.showClaims).equals(button.getToggled())) button.setToggled(cfg.showClaims);
        button.setTooltip("Toggle land claims overlay", ClaimData.statusLine(),
                "Checks for changes every " + cfg.refreshMinutes + " min");
    }
}
