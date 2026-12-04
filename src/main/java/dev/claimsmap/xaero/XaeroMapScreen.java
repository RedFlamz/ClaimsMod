package dev.claimsmap.xaero;

import dev.claimsmap.ActiveMap;
import dev.claimsmap.ClaimData;
import dev.claimsmap.ClaimsConfig;
import dev.claimsmap.ClaimsMapClient;
import dev.claimsmap.MapIntegrations;
import dev.claimsmap.Msg;
import dev.claimsmap.ServerSelectScreen;
import dev.claimsmap.fill.FillAreas;
import dev.claimsmap.fill.FillImporter;
import dev.claimsmap.fill.FillStore;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.joml.Matrix4f;
import xaero.map.gui.GuiMap;
import xaero.map.gui.IRightClickableElement;
import xaero.map.gui.dropdown.rightclick.RightClickOption;

import java.util.List;

/**
 * Map Claims controls on Xaero's fullscreen World Map: layer buttons in the left side bar and "Map Claims" /
 * "Map Fill" entries in the right-click menu (called from {@code GuiMapMixin}). Only loaded with Xaero's World Map.
 * <p>
 * Selecting a fill area: right-click one corner > "Map Fill: start area here", then right-click the opposite
 * corner > "Map Fill: fill to here".
 */
public final class XaeroMapScreen {
    private static final Identifier CLAIMS_ICON = Identifier.fromNamespaceAndPath(ClaimsMapClient.MOD_ID, "textures/gui/claims.png");
    private static final Identifier FILL_ICON = Identifier.fromNamespaceAndPath(ClaimsMapClient.MOD_ID, "textures/gui/fill.png");
    private static final Identifier SERVER_ICON = Identifier.fromNamespaceAndPath(ClaimsMapClient.MOD_ID, "textures/gui/server.png");

    /** First corner of a fill selection in progress, or null. */
    private static ResourceKey<Level> cornerDim;
    private static int cornerX, cornerZ;
    private static boolean selecting;

    private XaeroMapScreen() {
    }

    // ---------------------------------------------------------------- side bar

    /** Adds the buttons above Xaero's own ones in the bottom-left column (free slots at height-140 and up). */
    public static void addButtons(GuiMap screen) {
        int x = 0, y = screen.height - 140;
        if (y < 40) return; // window too small: Xaero's own buttons already fill the column
        screen.addButton(new MapLayerButton(x, y - 40, SERVER_ICON, null,
                () -> Minecraft.getInstance().setScreen(new ServerSelectScreen(screen, false)),
                () -> Component.literal("Map Claims - server: " + ActiveMap.displayName()
                        + "\n" + (ActiveMap.detected() != null ? "Detected from the tab list" : "Click to choose which server this is"))));
        screen.addButton(new MapLayerButton(x, y - 20, FILL_ICON, () -> ClaimsConfig.get().showFills,
                () -> ClaimsMapClient.setFillsShown(!ClaimsConfig.get().showFills),
                () -> Component.literal("Map Fill: " + (ClaimsConfig.get().showFills ? "Shown" : "Hidden")
                        + "\n" + FillAreas.count() + " filled areas. Right-click the map > Map Fill to add one")));
        screen.addButton(new MapLayerButton(x, y, CLAIMS_ICON, () -> ClaimsConfig.get().showClaims,
                () -> ClaimsMapClient.setClaimsShown(!ClaimsConfig.get().showClaims),
                () -> Component.literal("Claims: " + (ClaimsConfig.get().showClaims ? "Shown" : "Hidden")
                        + "\n" + ClaimData.statusLine())));
    }

    // ---------------------------------------------------------------- right-click menu

    public static void addRightClickOptions(GuiMap screen, List<RightClickOption> options, int x, int z,
                                            ResourceKey<Level> dim) {
        if (dim == null) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null) return;
            dim = mc.level.dimension();
        }
        ResourceKey<Level> d = dim;
        boolean hasMap = ActiveMap.current() != null;
        boolean busy = FillImporter.isBusy();

        options.add(option(options, screen, "gui.claimsmap.server", s ->
                Minecraft.getInstance().setScreen(new ServerSelectScreen(s, false)), ActiveMap.displayName()));

        if (!selecting) {
            options.add(option(options, screen, "gui.claimsmap.fill_start", s -> startSelection(d, x, z))
                    .setActive(hasMap && !busy));
        } else {
            int w = Math.abs(x - cornerX) + 1, h = Math.abs(z - cornerZ) + 1;
            boolean sameDim = d.equals(cornerDim);
            options.add(option(options, screen, "gui.claimsmap.fill_empty", s -> finishSelection(d, x, z, false), w, h)
                    .setActive(sameDim && !busy));
            options.add(option(options, screen, "gui.claimsmap.fill_override", s -> finishSelection(d, x, z, true), w, h)
                    .setActive(sameDim && !busy));
            options.add(option(options, screen, "gui.claimsmap.fill_cancel", s -> {
                selecting = false;
                Msg.info("Selection cancelled.");
            }));
        }

        List<FillStore.FillArea> here = FillAreas.at(d, x, z);
        if (!here.isEmpty()) {
            FillStore.FillArea a = here.get(0); // newest on top
            options.add(option(options, screen, "gui.claimsmap.fill_reimport", s ->
                    FillImporter.start(MapIntegrations.fillImagery(), d, a.minX, a.minZ, a.maxX, a.maxZ, a.override, a.id),
                    a.id).setActive(!busy));
            options.add(option(options, screen, "gui.claimsmap.fill_delete", s -> {
                FillAreas.delete(a.id);
                Msg.ok("Deleted filled area #" + a.id + " (" + a.size() + " blocks).");
            }, a.id));
        }
    }

    // ---------------------------------------------------------------- selection preview

    /** Block under the mouse on the fullscreen map this frame (set by GuiMapMixin). */
    private static int mouseX, mouseZ;
    private static ResourceKey<Level> mouseDim;

    public static void setMouse(int x, int z, ResourceKey<Level> dim) {
        mouseX = x;
        mouseZ = z;
        mouseDim = dim;
    }

    /** While picking the second corner, a rectangle from corner 1 to the mouse (drawn by XaeroClaimOverlay). */
    static void drawSelection(Matrix4f pose, VertexConsumer vc, int camX, int camZ, double line) {
        if (!selecting || cornerDim == null || !cornerDim.equals(mouseDim)) return;
        float x1 = Math.min(cornerX, mouseX) - camX, x2 = Math.max(cornerX, mouseX) + 1 - camX;
        float z1 = Math.min(cornerZ, mouseZ) - camZ, z2 = Math.max(cornerZ, mouseZ) + 1 - camZ;
        float t = (float) Math.max(line, 0.01);
        int c = 0x00C8FF;
        XaeroClaimOverlay.quad(pose, vc, x1, z1, x2, z2, c, 0.15f);
        XaeroClaimOverlay.quad(pose, vc, x1, z1, x2, z1 + t, c, 1f);
        XaeroClaimOverlay.quad(pose, vc, x1, z2 - t, x2, z2, c, 1f);
        XaeroClaimOverlay.quad(pose, vc, x1, z1 + t, x1 + t, z2 - t, c, 1f);
        XaeroClaimOverlay.quad(pose, vc, x2 - t, z1 + t, x2, z2 - t, c, 1f);
    }

    private static void startSelection(ResourceKey<Level> dim, int x, int z) {
        selecting = true;
        cornerDim = dim;
        cornerX = x;
        cornerZ = z;
        Msg.info("Map Fill: first corner set at " + x + ", " + z
                + ". Move to the opposite corner and right-click > \"Map Fill: fill to here\".");
    }

    private static void finishSelection(ResourceKey<Level> dim, int x, int z, boolean override) {
        selecting = false;
        if (!dim.equals(cornerDim)) {
            Msg.error("Both corners must be in the same dimension - selection cancelled.");
            return;
        }
        FillImporter.start(MapIntegrations.fillImagery(), dim, cornerX, cornerZ, x, z, override);
    }

    private interface Action {
        void run(Screen screen);
    }

    private static RightClickOption option(List<RightClickOption> options, IRightClickableElement target,
                                           String key, Action action, Object... args) {
        RightClickOption o = new RightClickOption(key, options.size(), target) {
            @Override
            public void onAction(Screen screen) {
                action.run(screen);
            }
        };
        if (args.length > 0) o.setNameFormatArgs(args);
        return o;
    }
}
