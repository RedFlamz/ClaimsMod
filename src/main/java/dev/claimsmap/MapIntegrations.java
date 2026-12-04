package dev.claimsmap;

import dev.claimsmap.fill.FillAreas;
import dev.claimsmap.fill.FillImporter;
import dev.claimsmap.xaero.XaeroIntegration;
import net.fabricmc.loader.api.FabricLoader;

import java.util.ArrayList;
import java.util.List;

public final class MapIntegrations {
    public static final boolean JOURNEYMAP = loaded("journeymap");
    public static final boolean XAERO_WORLDMAP = loaded("xaeroworldmap");
    // Better PvP is the Xaero Minimap with extras and uses the same classes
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

    // names of the installed map mods for the log
    public static String installed() {
        List<String> names = new ArrayList<>();
        if (JOURNEYMAP) names.add("JourneyMap");
        if (XAERO_WORLDMAP) names.add("Xaero's World Map");
        if (XAERO_MINIMAP) names.add("Xaero's Minimap");
        return names.isEmpty() ? "none" : String.join(", ", names);
    }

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

    static void onMapChanged() {
        if (JOURNEYMAP) ClaimsJourneyMapPlugin.onMapChanged();
        FillAreas.reload();
        if (XAERO) XaeroIntegration.refresh();
    }

    public static void onFillsChanged() {
        if (JOURNEYMAP) ClaimsJourneyMapPlugin.onFillsChanged();
        if (XAERO) XaeroIntegration.refresh();
    }

    public static boolean fillSupported() {
        return JOURNEYMAP || XAERO_WORLDMAP;
    }

    public static void onSettingsChanged(boolean minimapChanged) {
        if (JOURNEYMAP) ClaimsJourneyMapPlugin.onSettingsChanged(minimapChanged);
        if (XAERO) XaeroIntegration.refresh();
    }

    public static FillImporter.Imagery fillImagery() {
        return JOURNEYMAP ? ClaimsJourneyMapPlugin.imagery() : null;
    }

    static String worldId() {
        return JOURNEYMAP ? ClaimsJourneyMapPlugin.worldId() : null;
    }

    static String drawnSummary() {
        List<String> parts = new ArrayList<>();
        if (JOURNEYMAP) parts.add(ClaimsJourneyMapPlugin.drawnSummary());
        if (XAERO) parts.add("Xaero: drawn into map tiles" + (XAERO_WORLDMAP ? ", " + FillAreas.count() + " filled areas" : ""));
        return String.join(" | ", parts);
    }
}
