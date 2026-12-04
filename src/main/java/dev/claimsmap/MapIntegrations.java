package dev.claimsmap;

import dev.claimsmap.fill.FillAreas;
import dev.claimsmap.fill.FillImporter;
import dev.claimsmap.xaero.XaeroIntegration;
import net.fabricmc.loader.api.FabricLoader;

import java.util.ArrayList;
import java.util.List;

/**
 * Routes events to whichever map mods are installed. Map Claims works with JourneyMap, Xaero's World Map and/or
 * Xaero's Minimap; each integration lives in classes that are only loaded when its mod is present, so a missing
 * map mod never causes {@code NoClassDefFoundError}. Never reference a JourneyMap or Xaero class from shared code
 * except through a check of the flags below.
 */
public final class MapIntegrations {
    public static final boolean JOURNEYMAP = loaded("journeymap");
    public static final boolean XAERO_WORLDMAP = loaded("xaeroworldmap");
    /** Xaero's Better PvP is the Minimap with extra features and uses the same classes. */
    public static final boolean XAERO_MINIMAP = loaded("xaerominimap") || loaded("xaerobetterpvp");
    public static final boolean XAERO = XAERO_WORLDMAP || XAERO_MINIMAP;

    private MapIntegrations() {
    }

    private static boolean loaded(String id) {
        return FabricLoader.getInstance().isModLoaded(id);
    }

    public static boolean any() {
        return JOURNEYMAP || XAERO;
    }

    /** e.g. "JourneyMap, Xaero's World Map" - for logs. */
    public static String installed() {
        List<String> names = new ArrayList<>();
        if (JOURNEYMAP) names.add("JourneyMap");
        if (XAERO_WORLDMAP) names.add("Xaero's World Map");
        if (XAERO_MINIMAP) names.add("Xaero's Minimap");
        return names.isEmpty() ? "none" : String.join(", ", names);
    }

    // ---------------------------------------------------------------- events (client thread)

    static void tick() {
        if (JOURNEYMAP) ClaimsJourneyMapPlugin.tick();
    }

    static void onClaimsChanged(ClaimIndex index) {
        if (JOURNEYMAP) ClaimsJourneyMapPlugin.onClaimsChanged(index);
        if (XAERO) XaeroIntegration.refresh();
    }

    static void onStatusChanged() {
        if (JOURNEYMAP) ClaimsJourneyMapPlugin.onStatusChanged();
    }

    /** The active web map changed (other server, or left the world). */
    static void onMapChanged() {
        if (JOURNEYMAP) ClaimsJourneyMapPlugin.onMapChanged();
        FillAreas.reload(); // fills are stored per map host; also redraws via onFillsChanged
        if (XAERO) XaeroIntegration.refresh();
    }

    /** Filled areas were added/deleted (or reloaded for another map). */
    public static void onFillsChanged() {
        if (JOURNEYMAP) ClaimsJourneyMapPlugin.onFillsChanged();
        if (XAERO) XaeroIntegration.refresh();
    }

    /** Map fill can be imported/shown on JourneyMap and Xaero's World Map (not Xaero's Minimap alone). */
    public static boolean fillSupported() {
        return JOURNEYMAP || XAERO_WORLDMAP;
    }

    /** Settings changed in the config screen or via a key binding. */
    public static void onSettingsChanged(boolean minimapChanged) {
        if (JOURNEYMAP) ClaimsJourneyMapPlugin.onSettingsChanged(minimapChanged);
        if (XAERO) XaeroIntegration.refresh();
    }

    /** Local map imagery for colour-matching fills: JourneyMap's if installed, else null (Xaero has none). */
    public static FillImporter.Imagery fillImagery() {
        return JOURNEYMAP ? ClaimsJourneyMapPlugin.imagery() : null;
    }

    /** JourneyMap's id for the current world (tells servers behind one hub address apart), or null. */
    static String worldId() {
        return JOURNEYMAP ? ClaimsJourneyMapPlugin.worldId() : null;
    }

    /** Short "what is drawn" text for the settings screen. */
    static String drawnSummary() {
        List<String> parts = new ArrayList<>();
        if (JOURNEYMAP) parts.add(ClaimsJourneyMapPlugin.drawnSummary());
        if (XAERO) parts.add("Xaero: drawn into map tiles" + (XAERO_WORLDMAP ? ", " + FillAreas.count() + " filled areas" : ""));
        return String.join(" | ", parts);
    }
}
