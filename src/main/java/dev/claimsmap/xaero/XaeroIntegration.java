package dev.claimsmap.xaero;

import dev.claimsmap.ClaimsMapClient;
import dev.claimsmap.MapIntegrations;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

public final class XaeroIntegration {
    private static boolean warned;

    private XaeroIntegration() {
    }

    static void refreshRegion(ResourceKey<Level> dim, int rx, int rz) {
        try {
            if (MapIntegrations.XAERO_WORLDMAP) XaeroWorldMapHooks.refreshRegion(dim, rx, rz);
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                ClaimsMapClient.LOGGER.warn("Couldn't refresh a region on Xaero's map: {}", t.toString());
            }
        }
    }

    public static void refresh() {
        try {
            if (MapIntegrations.XAERO_WORLDMAP) XaeroWorldMapHooks.refresh();
            if (MapIntegrations.XAERO_MINIMAP) XaeroMinimapHooks.refresh();
        } catch (Throwable t) {
            // an incompatible Xaero version must not crash the game (claims just stop updating until rejoin)
            if (!warned) {
                warned = true;
                ClaimsMapClient.LOGGER.warn("Couldn't refresh claims on Xaero's map: {}", t.toString());
            }
        }
    }
}
