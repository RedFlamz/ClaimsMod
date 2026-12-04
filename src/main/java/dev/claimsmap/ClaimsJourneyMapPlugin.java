package dev.claimsmap;

import dev.claimsmap.fill.FillAreas;
import dev.claimsmap.fill.FillImporter;
import dev.claimsmap.fill.JourneyMapImagery;
import dev.claimsmap.fill.FillOverlayManager;
import dev.claimsmap.fill.SelectionController;
import journeymap.api.v2.client.IClientAPI;
import journeymap.api.v2.client.IClientPlugin;
import journeymap.api.v2.client.display.Context;
import journeymap.api.v2.client.util.UIState;
import journeymap.api.v2.client.event.FullscreenDisplayEvent;
import journeymap.api.v2.client.event.MappingEvent;
import journeymap.api.v2.client.fullscreen.IThemeButton;
import journeymap.api.v2.common.JourneyMapPlugin;
import journeymap.api.v2.common.event.ClientEventRegistry;
import journeymap.api.v2.common.event.FullscreenEventRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

@JourneyMapPlugin(apiVersion = IClientAPI.API_VERSION)
public class ClaimsJourneyMapPlugin implements IClientPlugin {
    private static final Identifier CLAIMS_ICON =
            Identifier.fromNamespaceAndPath(ClaimsMapClient.MOD_ID, "textures/gui/claims.png");
    private static final Identifier FILL_ICON =
            Identifier.fromNamespaceAndPath(ClaimsMapClient.MOD_ID, "textures/gui/fill.png");
    private static final Identifier SERVER_ICON =
            Identifier.fromNamespaceAndPath(ClaimsMapClient.MOD_ID, "textures/gui/server.png");

    private static IClientAPI api;

    @Override
    public String getModId() {
        return ClaimsMapClient.MOD_ID;
    }


    static void tick() {
        pollViews();
        ClaimOverlayManager.get().tick();
        FillOverlayManager.get().tick();
        SelectionController.get().tick();
    }

    static void onClaimsChanged(ClaimIndex index) {
        ClaimOverlayManager.get().onDataChanged(index);
    }

    static void onStatusChanged() {
        ClaimOverlayManager.get().updateButtonTooltip();
    }

    static void onMapChanged() {
        ClaimOverlayManager.get().onMapChanged();
        FillOverlayManager.get().onMapChanged();
    }

    static void onFillsChanged() {
        FillOverlayManager.get().onAreasChanged();
    }

    static void onSettingsChanged(boolean minimapChanged) {
        ClaimOverlayManager manager = ClaimOverlayManager.get();
        if (minimapChanged) {
            manager.rebuildOverlays();
        } else {
            manager.markDirty();
        }
        manager.updateButtonTooltip();
        FillOverlayManager.get().markDirty();
    }

    static FillImporter.Imagery imagery() {
        return api == null ? null : new JourneyMapImagery(api);
    }

    static String drawnSummary() {
        return "JourneyMap: " + ClaimOverlayManager.get().shownCount() + " drawn, "
                + FillAreas.count() + " filled areas";
    }

    private static void pollViews() {
        if (api == null) return;
        for (Context.UI ui : new Context.UI[]{Context.UI.Fullscreen, Context.UI.Minimap}) {
            UIState state;
            try {
                state = api.getUIState(ui);
            } catch (Exception e) {
                continue;
            }
            if (state == null) continue;
            ClaimOverlayManager.get().onDisplayUpdate(state);
            FillOverlayManager.get().onDisplayUpdate(state);
        }
    }

    @Override
    public void initialize(IClientAPI api) {
        ClaimsJourneyMapPlugin.api = api;
        ClaimOverlayManager claims = ClaimOverlayManager.get();
        FillOverlayManager fills = FillOverlayManager.get();
        SelectionController selection = SelectionController.get();
        claims.setApi(api);
        fills.setApi(api);
        selection.setApi(api);

        // side toolbar toggle buttons on the fullscreen map
        FullscreenEventRegistry.ADDON_BUTTON_DISPLAY_EVENT.subscribe(ClaimsMapClient.MOD_ID, this::addFullscreenButtons);

        // right-click menu + two-point selection for map fill
        FullscreenEventRegistry.FULLSCREEN_POPUP_MENU_EVENT.subscribe(ClaimsMapClient.MOD_ID, selection::onPopupMenu);
        FullscreenEventRegistry.FULLSCREEN_MAP_CLICK_EVENT.subscribe(ClaimsMapClient.MOD_ID, selection::onClick);
        FullscreenEventRegistry.FULLSCREEN_MAP_MOVE_EVENT.subscribe(ClaimsMapClient.MOD_ID, selection::onMove);
        FullscreenEventRegistry.FULLSCREEN_RENDER_EVENT.subscribe(ClaimsMapClient.MOD_ID, selection::onRender);

        // the visible map area is polled every tick (pollViews) so DISPLAY_UPDATE events are not needed

        ClientEventRegistry.MAPPING_EVENT.subscribe(ClaimsMapClient.MOD_ID, event -> {
            MappingEvent.Stage stage = event.getStage();
            if (stage != MappingEvent.Stage.MAPPING_STARTED && stage != MappingEvent.Stage.MAPPING_STOPPED) return;
            String worldId = event.getWorldId();
            Minecraft.getInstance().execute(() -> {
                claims.onMappingChanged();
                fills.onMappingChanged();
                if (stage == MappingEvent.Stage.MAPPING_STARTED) ActiveMap.onWorldStarted(worldId);
            });
        });

        ClaimFetcher.start();
        ClaimsMapClient.LOGGER.info("JourneyMap plugin initialized");
    }

    private void addFullscreenButtons(FullscreenDisplayEvent.AddonButtonDisplayEvent event) {
        IThemeButton claimsButton = event.getThemeButtonDisplay().addThemeToggleButton(
                "Claims: Shown", "Claims: Hidden", CLAIMS_ICON, ClaimsConfig.get().showClaims,
                b -> {
                    b.toggle();
                    ClaimsMapClient.setClaimsShown(Boolean.TRUE.equals(b.getToggled()));
                });
        ClaimOverlayManager.get().setButton(claimsButton);

        IThemeButton fillButton = event.getThemeButtonDisplay().addThemeToggleButton(
                "Map Fill: Shown", "Map Fill: Hidden", FILL_ICON, ClaimsConfig.get().showFills,
                b -> {
                    b.toggle();
                    ClaimsMapClient.setFillsShown(Boolean.TRUE.equals(b.getToggled()));
                });
        fillButton.setTooltip("Toggle areas filled in from squaremap tiles",
                "Right-click the map > Map Fill to fill an area");

        IThemeButton serverButton = event.getThemeButtonDisplay().addThemeButton(
                "Server: " + ActiveMap.displayName(), SERVER_ICON,
                b -> Minecraft.getInstance().setScreen(new ServerSelectScreen(Minecraft.getInstance().screen, false)));
        ClaimsConfig.MapProfile seen = ActiveMap.detected();
        serverButton.setTooltip("Web map for this world: " + ActiveMap.displayName(),
                seen != null ? "Detected from the tab list" : "Click to choose which server this is");
    }

    // JourneyMap id for the current world or null
    static String worldId() {
        try {
            return api == null ? null : api.getWorldId();
        } catch (Exception e) {
            return null;
        }
    }
}
