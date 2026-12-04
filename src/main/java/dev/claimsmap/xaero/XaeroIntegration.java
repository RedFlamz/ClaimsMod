package dev.claimsmap.xaero;

import dev.claimsmap.ClaimsMapClient;
import dev.claimsmap.MapIntegrations;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * Xaero's World Map / Minimap support. Claims are drawn through Xaero's "highlighter" system (the one Open Parties
 * and Claims uses): our highlighters are added to Xaero's registries by mixins when a map session starts, and Xaero
 * asks them for per-block colours while it builds map textures. When claims or settings change, Xaero's cached
 * highlight hashes are cleared so it re-asks.
 * <p>
 * World Map and Minimap classes are kept in separate hook classes so each is only loaded when that mod is present.
 */
public final class XaeroIntegration {
    private static boolean warned;

    private XaeroIntegration() {
    }

    /** Redraw one World Map region (its map fill pixels finished loading). Client thread. */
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

    /** Make Xaero's maps redraw claims (data, active map or settings changed). Client thread. */
    public static void refresh() {
        try {
            if (MapIntegrations.XAERO_WORLDMAP) XaeroWorldMapHooks.refresh();
            if (MapIntegrations.XAERO_MINIMAP) XaeroMinimapHooks.refresh();
        } catch (Throwable t) {
            // An incompatible Xaero version must not take the game down; claims just won't update until rejoin.
            if (!warned) {
                warned = true;
                ClaimsMapClient.LOGGER.warn("Couldn't refresh claims on Xaero's map: {}", t.toString());
            }
        }
    }
}
