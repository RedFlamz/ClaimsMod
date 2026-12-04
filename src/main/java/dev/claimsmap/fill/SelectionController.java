package dev.claimsmap.fill;

import dev.claimsmap.ActiveMap;
import dev.claimsmap.ClaimsMapClient;
import dev.claimsmap.ServerSelectScreen;
import dev.claimsmap.Msg;
import journeymap.api.v2.client.IClientAPI;
import journeymap.api.v2.client.display.Context;
import journeymap.api.v2.client.display.PolygonOverlay;
import journeymap.api.v2.client.event.FullscreenMapEvent;
import journeymap.api.v2.client.event.FullscreenRenderEvent;
import journeymap.api.v2.client.event.PopupMenuEvent;
import journeymap.api.v2.client.fullscreen.ModPopupMenu;
import journeymap.api.v2.client.model.MapPolygon;
import journeymap.api.v2.client.model.ShapeProperties;
import journeymap.api.v2.client.model.TextProperties;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * Right-click menu entries on the fullscreen map plus the drag-to-select interaction used to create map fills.
 */
public final class SelectionController {
    private static final SelectionController INSTANCE = new SelectionController();

    /** PICK_FIRST: waiting for corner 1. PICK_SECOND: corner 1 set, rectangle follows the cursor. */
    private enum Mode {NONE, PICK_FIRST, PICK_SECOND}

    /** A press only counts as a point if the cursor moved less than this (window pixels); otherwise it was a pan. */
    private static final double CLICK_TOLERANCE = 5;

    private IClientAPI api;
    private Mode mode = Mode.NONE;
    private boolean override;
    private ResourceKey<Level> dim;
    private BlockPos start, end;
    private PolygonOverlay preview;

    // Pending left press (decided on release: click = set point, drag = JourneyMap pans the map).
    private boolean pressed;
    private BlockPos pressPos;
    private ResourceKey<Level> pressDim;
    private double pressX, pressY;

    public static SelectionController get() {
        return INSTANCE;
    }

    public void setApi(IClientAPI api) {
        this.api = api;
    }

    // ---------------------------------------------------------------- right-click menu

    public void onPopupMenu(PopupMenuEvent.FullscreenPopupMenuEvent event) {
        ResourceKey<Level> menuDim = event.getFullscreen() != null && event.getFullscreen().getUiState() != null
                ? event.getFullscreen().getUiState().dimension : null;
        event.getPopupMenu().addMenuItem("Claims map: server (" + ActiveMap.displayName() + ")...",
                pos -> Minecraft.getInstance().setScreen(new ServerSelectScreen(Minecraft.getInstance().screen, false)));
        ModPopupMenu menu = event.getPopupMenu().createSubItemList("Map Fill (squaremap)");
        menu.addMenuItem("Select area to fill (empty map only)", pos -> arm(false));
        menu.addMenuItem("Select area to fill (override existing)", pos -> arm(true));
        menu.addMenuItem("Re-import filled area here (update colours)", pos -> reimportAt(menuDim, pos));
        menu.addMenuItem("Delete filled area here", pos -> deleteAt(menuDim, pos));
    }

    private void reimportAt(ResourceKey<Level> menuDim, BlockPos pos) {
        ResourceKey<Level> d = menuDim != null ? menuDim
                : Minecraft.getInstance().level != null ? Minecraft.getInstance().level.dimension() : null;
        if (d == null || pos == null || api == null) return;
        List<FillStore.FillArea> hits = FillAreas.at(d, pos.getX(), pos.getZ());
        if (hits.isEmpty()) {
            Msg.info("There is no filled area at " + pos.getX() + ", " + pos.getZ() + ".");
            return;
        }
        FillStore.FillArea a = hits.get(0);
        // Note: "empty map only" re-checks against JourneyMap now, so parts explored since then stay real map.
        FillImporter.start(new JourneyMapImagery(api), d, a.minX, a.minZ, a.maxX, a.maxZ, a.override, a.id);
    }

    private void arm(boolean override) {
        if (FillImporter.isBusy()) {
            Msg.error("An import is already running, please wait for it to finish.");
            return;
        }
        this.override = override;
        this.mode = Mode.PICK_FIRST;
        this.pressed = false;
        this.start = this.end = null;
        removePreview();
    }

    private void deleteAt(ResourceKey<Level> menuDim, BlockPos pos) {
        ResourceKey<Level> d = menuDim != null ? menuDim
                : Minecraft.getInstance().level != null ? Minecraft.getInstance().level.dimension() : null;
        if (d == null || pos == null) return;
        List<FillStore.FillArea> hits = FillAreas.at(d, pos.getX(), pos.getZ());
        if (hits.isEmpty()) {
            Msg.info("There is no filled area at " + pos.getX() + ", " + pos.getZ() + ".");
            return;
        }
        FillStore.FillArea a = hits.get(0); // newest one on top
        FillAreas.delete(a.id);
        Msg.ok("Deleted filled area #" + a.id + " (" + a.size() + " blocks).");
    }

    // ---------------------------------------------------------------- mouse

    public void onClick(FullscreenMapEvent.ClickEvent e) {
        if (mode == Mode.NONE || e.getStage() != FullscreenMapEvent.Stage.PRE) return;
        if (e.getButton() == 1) { // right click cancels
            cancel("Selection cancelled.");
            e.cancel();
            return;
        }
        if (e.getButton() != 0 || e.getLocation() == null) return;
        // Don't cancel: if the mouse moves before release, JourneyMap pans the map as usual.
        Minecraft mc = Minecraft.getInstance();
        pressed = true;
        pressPos = e.getLocation();
        pressDim = e.getLevel();
        pressX = mc.mouseHandler.xpos();
        pressY = mc.mouseHandler.ypos();
    }

    /** After corner 1 is set, the rectangle follows the cursor. */
    public void onMove(FullscreenMapEvent.MouseMoveEvent e) {
        if (mode != Mode.PICK_SECOND || pressed || e.getInfo() == null) return;
        BlockPos pos = e.getInfo().getBlockPos();
        if (pos == null || (end != null && pos.getX() == end.getX() && pos.getZ() == end.getZ())) return;
        end = pos;
        updatePreview();
    }

    public void tick() {
        if (mode == Mode.NONE) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen == null || mc.level == null) { // fullscreen map closed
            cancel(null);
            return;
        }
        if (pressed && !mc.mouseHandler.isLeftPressed()) {
            pressed = false;
            double dx = mc.mouseHandler.xpos() - pressX, dy = mc.mouseHandler.ypos() - pressY;
            if (dx * dx + dy * dy <= CLICK_TOLERANCE * CLICK_TOLERANCE) pointClicked(pressPos, pressDim);
        }
    }

    private void pointClicked(BlockPos pos, ResourceKey<Level> level) {
        if (pos == null) return;
        if (mode == Mode.PICK_FIRST) {
            dim = level;
            start = pos;
            end = pos;
            mode = Mode.PICK_SECOND;
            updatePreview();
        } else if (mode == Mode.PICK_SECOND) {
            if (level != null && dim != null && !level.equals(dim)) {
                cancel("Both points must be in the same dimension - selection cancelled.");
                return;
            }
            end = pos;
            finish();
        }
    }

    private void finish() {
        mode = Mode.NONE;
        removePreview();
        if (api == null || start == null || end == null || dim == null) return;
        FillImporter.start(new JourneyMapImagery(api), dim, start.getX(), start.getZ(), end.getX(), end.getZ(), override);
    }

    private void cancel(String message) {
        mode = Mode.NONE;
        pressed = false;
        removePreview();
        if (message != null) Msg.info(message);
    }

    // ---------------------------------------------------------------- preview + hints

    private void updatePreview() {
        if (api == null || start == null || end == null) return;
        removePreview();
        int x1 = Math.min(start.getX(), end.getX()), x2 = Math.max(start.getX(), end.getX()) + 1;
        int z1 = Math.min(start.getZ(), end.getZ()), z2 = Math.max(start.getZ(), end.getZ()) + 1;
        MapPolygon poly = new MapPolygon(new BlockPos(x1, 64, z1), new BlockPos(x1, 64, z2),
                new BlockPos(x2, 64, z2), new BlockPos(x2, 64, z1));
        int color = override ? 0xFF8800 : 0x00C8FF;
        ShapeProperties props = new ShapeProperties().setStrokeColor(color).setStrokeOpacity(1f).setStrokeWidth(2f)
                .setFillColor(color).setFillOpacity(0.15f);
        preview = new PolygonOverlay(ClaimsMapClient.MOD_ID, dim, props, poly);
        preview.setActiveUIs(Context.UI.Fullscreen);
        preview.setDisplayOrder(100000);
        preview.setTextProperties(new TextProperties().setOpacity(0f));
        try {
            api.show(preview);
        } catch (Exception ex) {
            preview = null;
        }
    }

    private void removePreview() {
        if (preview != null && api != null) api.remove(preview);
        preview = null;
    }

    public void onRender(FullscreenRenderEvent e) {
        String line1 = null, line2 = null;
        if (mode == Mode.PICK_FIRST) {
            line1 = (override ? "Map Fill (OVERRIDE)" : "Map Fill") + ": click the first corner of the area";
            line2 = "Drag to pan the map, right-click to cancel";
        } else if (mode == Mode.PICK_SECOND && start != null && end != null) {
            int w = Math.abs(end.getX() - start.getX()) + 1, h = Math.abs(end.getZ() - start.getZ()) + 1;
            line1 = "Corner 1: " + start.getX() + ", " + start.getZ() + "  |  " + w + " x " + h + " blocks"
                    + (override ? " (override)" : "");
            line2 = "Click the second corner to import. Drag to pan, right-click to cancel";
        } else if (FillImporter.progress() != null) {
            line1 = "Map Fill: " + FillImporter.progress();
        }
        if (line1 == null) return;
        GuiGraphicsExtractor g = e.getGraphics();
        Minecraft mc = Minecraft.getInstance();
        int cx = mc.getWindow().getGuiScaledWidth() / 2;
        int y = 30;
        g.centeredText(mc.font, line1, cx, y, override && mode != Mode.NONE ? 0xFFFFAA55 : 0xFF55DDFF);
        if (line2 != null) g.centeredText(mc.font, line2, cx, y + 11, 0xFFDDDDDD);
    }
}
