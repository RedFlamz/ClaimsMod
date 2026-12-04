package dev.claimsmap;

import dev.claimsmap.fill.FillImporter;
import dev.claimsmap.fill.FillAreas;
import dev.claimsmap.fill.FillStore;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Settings screen (opened from Mod Menu). All changes apply immediately on Save / Force Reload. */
public class ClaimsConfigScreen extends Screen {
    private static final int LABEL_W = 120;
    private static final int FIELD_W = 200;
    private static final int ROW_H = 22;
    private static final int TOP = 30;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GREY = 0xFFA0A0A0;
    private static final int RED = 0xFFFF5555;
    private static final int GREEN = 0xFF55FF55;

    private final Screen parent;
    private final ClaimsConfig working;

    private EditBox refreshBox;
    private EditBox opacityBox;
    private EditBox maxOverlaysBox;

    private final List<Label> labels = new ArrayList<>();
    private int statusY;
    private String message = "";
    private int messageColor = GREY;

    private record Label(String text, int x, int y) {
    }

    public ClaimsConfigScreen(Screen parent) {
        super(Component.literal(ClaimsMapClient.MOD_NAME + " Settings"));
        this.parent = parent;
        this.working = ClaimsConfig.get().copy();
    }

    @Override
    protected void init() {
        labels.clear();
        int left = width / 2 - (LABEL_W + FIELD_W) / 2;
        int fieldX = left + LABEL_W;
        int fullW = LABEL_W + FIELD_W;
        int halfW = (fullW - 4) / 2;
        int y = TOP;

        // Keep anything typed so far if the screen is resized (init() runs again).
        String refresh = refreshBox != null ? refreshBox.getValue() : String.valueOf(working.refreshMinutes);
        String opacity = opacityBox != null ? opacityBox.getValue() : String.valueOf(Math.round(working.defaultFillOpacity * 100));
        String maxOv = maxOverlaysBox != null ? maxOverlaysBox.getValue() : String.valueOf(working.maxOverlays);

        // Server / web map for the current world
        String detectedNote = ActiveMap.detected() != null ? " (detected)" : "";
        Button server = Button.builder(Component.literal("Server for this world: " + ActiveMap.displayName() + detectedNote),
                        b -> minecraft.setScreen(new ServerSelectScreen(this, false)))
                .bounds(left, y, fullW, 20)
                .tooltip(Tooltip.create(Component.literal(ActiveMap.inWorld()
                        ? "Choose which server's web map belongs to the world you're in. Map list: config/claimsmap.json"
                        : "Join a world first")))
                .build();
        server.active = ActiveMap.inWorld();
        addRenderableWidget(server);
        y += ROW_H;

        CycleButton<Boolean> detect = CycleButton.onOffBuilder(working.autoDetectServer)
                .create(left, y, fullW, 20, Component.literal("Auto-detect server (tab list)"),
                        (b, v) -> working.autoDetectServer = v);
        detect.setTooltip(Tooltip.create(Component.literal(
                "On join and when changing server, read the server name (Lotus, Cherry, ...) from the tab list "
                        + "and switch maps automatically")));
        addRenderableWidget(detect);
        y += ROW_H;

        refreshBox = field(fieldX, y, "Refresh time (minutes)", refresh, 5,
                "How often to check for claim changes (1 - 1440 minutes). Unchanged data isn't downloaded again.");
        labels.add(new Label("Refresh (minutes)", left, y + 6));
        y += ROW_H;

        addRenderableWidget(CycleButton.onOffBuilder(working.showClaims)
                .create(left, y, halfW, 20, Component.literal("Claims"), (b, v) -> working.showClaims = v));
        addRenderableWidget(CycleButton.onOffBuilder(working.showOnMinimap)
                .create(left + halfW + 4, y, halfW, 20, Component.literal("On minimap"), (b, v) -> working.showOnMinimap = v));
        y += ROW_H;

        addRenderableWidget(CycleButton.onOffBuilder(working.showWorldBorder)
                .create(left, y, halfW, 20, Component.literal("World border"), (b, v) -> working.showWorldBorder = v));
        CycleButton<Boolean> fillToggle = CycleButton.onOffBuilder(working.showFills)
                .create(left + halfW + 4, y, halfW, 20, Component.literal("Map fill"), (b, v) -> working.showFills = v);
        fillToggle.setTooltip(Tooltip.create(Component.literal(MapIntegrations.fillSupported()
                ? "Show areas filled in from squaremap tiles (right-click the fullscreen map > Map Fill)"
                : "Map fill needs JourneyMap or Xaero's World Map")));
        fillToggle.active = MapIntegrations.fillSupported();
        addRenderableWidget(fillToggle);
        y += ROW_H;

        opacityBox = field(fieldX, y, "Fill opacity (%)", opacity, 3,
                "Claim fill opacity when the map doesn't specify one (0 - 100). squaremap default: 20");
        labels.add(new Label("Fill opacity (%)", left, y + 6));
        y += ROW_H;

        maxOverlaysBox = field(fieldX, y, "Max claims drawn", maxOv, 6,
                "JourneyMap: upper limit of claims drawn at once. When zoomed far out the largest claims are kept. "
                        + "Lower = smoother fullscreen map. (Xaero's maps draw claims into the map itself, no limit.)");
        labels.add(new Label("Max claims drawn", left, y + 6));
        y += ROW_H;

        statusY = y + 1;
        y += 22; // room for the status lines

        int bw = (fullW - 8) / 3;
        addRenderableWidget(Button.builder(Component.literal("Force Reload"), b -> forceReload())
                .bounds(left, y, bw, 20)
                .tooltip(Tooltip.create(Component.literal("Apply settings and fully re-download this server's claims now")))
                .build());
        addRenderableWidget(Button.builder(Component.literal("Save"), b -> {
                    if (apply()) onClose();
                })
                .bounds(left + bw + 4, y, bw, 20)
                .build());
        addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> onClose())
                .bounds(left + 2 * (bw + 4), y, bw, 20)
                .build());
        y += ROW_H;

        Button clearTiles = addRenderableWidget(Button.builder(Component.literal("Clear tile cache"), b -> confirm(
                        "Delete downloaded squaremap tiles for " + ActiveMap.displayName() + "?",
                        "Existing filled areas are kept. Future imports will download tiles again.",
                        () -> {
                            FillStore.deleteTileCache();
                            setMessage("Tile cache cleared", GREEN);
                        }))
                .bounds(left, y, halfW, 20)
                .tooltip(Tooltip.create(Component.literal("Delete cached squaremap tiles so the next import downloads fresh ones")))
                .build());
        Button deleteFills = addRenderableWidget(Button.builder(Component.literal("Delete all map fills"), b -> confirm(
                        "Delete ALL filled map areas for " + ActiveMap.displayName() + "?",
                        "This removes every area filled in from squaremap tiles on this server. This can't be undone.",
                        () -> {
                            FillAreas.deleteAll();
                            setMessage("All map fills deleted", GREEN);
                        }))
                .bounds(left + halfW + 4, y, halfW, 20)
                .tooltip(Tooltip.create(Component.literal("To delete one area: right-click it on the fullscreen map > Map Fill")))
                .build());
        clearTiles.active = MapIntegrations.fillSupported();
        deleteFills.active = MapIntegrations.fillSupported();
    }

    private void confirm(String title, String detail, Runnable action) {
        minecraft.setScreen(new ConfirmScreen(yes -> {
            if (yes) action.run();
            minecraft.setScreen(this);
        }, Component.literal(title), Component.literal(detail)));
    }

    private EditBox field(int x, int y, String name, String value, int maxLen, String tooltip) {
        EditBox box = new EditBox(font, x, y, FIELD_W, 20, Component.literal(name));
        box.setMaxLength(maxLen);
        box.setValue(value);
        box.setTooltip(Tooltip.create(Component.literal(tooltip)));
        return addRenderableWidget(box);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        g.centeredText(font, title, width / 2, 12, WHITE);
        for (Label l : labels) g.text(font, l.text(), l.x(), l.y(), WHITE);

        String drawn = FillImporter.progress() != null
                ? "map fill: " + FillImporter.progress() : MapIntegrations.drawnSummary();
        g.centeredText(font, ClaimData.statusLine(), width / 2, statusY, GREY);
        g.centeredText(font, message.isEmpty() ? drawn : message, width / 2, statusY + 10,
                message.isEmpty() ? GREY : messageColor);
    }

    // ---------------------------------------------------------------- actions

    private void forceReload() {
        if (!apply()) return;
        if (ActiveMap.url() == null) {
            setMessage("No server map selected for this world", RED);
            return;
        }
        ClaimFetcher.forceReload();
        setMessage("Re-downloading claims for " + ActiveMap.displayName() + " ...", GREEN);
    }

    /** Validate fields and apply them live. Returns false (and shows an error) if something is invalid. */
    private boolean apply() {
        Integer refresh = parseInt(refreshBox.getValue(), 1, 1440);
        if (refresh == null) return fail("Refresh time must be a whole number from 1 to 1440");
        Integer opacity = parseInt(opacityBox.getValue(), 0, 100);
        if (opacity == null) return fail("Fill opacity must be a whole number from 0 to 100");
        Integer maxOv = parseInt(maxOverlaysBox.getValue(), 100, 200000);
        if (maxOv == null) return fail("Max claims drawn must be a number from 100 to 200000");

        working.refreshMinutes = refresh;
        working.defaultFillOpacity = opacity / 100f;
        working.maxOverlays = maxOv;

        ClaimsConfig old = ClaimsConfig.get();
        ClaimsConfig edited = working.copy();
        edited.sanitize();

        boolean needsReparse = old.showWorldBorder != edited.showWorldBorder
                || Math.abs(old.defaultFillOpacity - edited.defaultFillOpacity) > 1e-4;
        boolean intervalChanged = old.refreshMinutes != edited.refreshMinutes;
        boolean minimapChanged = old.showOnMinimap != edited.showOnMinimap;

        ClaimsConfig.replace(edited);
        MapIntegrations.onSettingsChanged(minimapChanged);
        if (needsReparse) {
            ClaimFetcher.reparse(); // style comes from parsing; uses the cached files, no download
        } else if (intervalChanged) {
            ClaimFetcher.reschedule(false);
        }
        setMessage("Settings saved", GREEN);
        return true;
    }

    private boolean fail(String msg) {
        setMessage(msg, RED);
        return false;
    }

    private void setMessage(String msg, int color) {
        message = msg;
        messageColor = color;
    }

    private static Integer parseInt(String s, int min, int max) {
        try {
            int v = Integer.parseInt(s.trim().replace("%", "").toLowerCase(Locale.ROOT));
            return v < min || v > max ? null : v;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }
}
