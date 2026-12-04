package dev.claimsmap.xaero;

import xaero.map.MapProcessor;
import xaero.map.WorldMapSession;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import xaero.map.world.MapDimension;
import xaero.map.world.MapWorld;

/** Calls into Xaero's World Map. Only loaded when it is installed. */
final class XaeroWorldMapHooks {
    private XaeroWorldMapHooks() {
    }

    /**
     * Drop the World Map's cached highlight hashes: regions whose claims changed get a new hash and are redrawn.
     * This also tells the minimap (when both are installed) to refresh its highlights.
     */
    static void refresh() {
        MapWorld world = world();
        if (world != null) world.clearAllCachedHighlightHashes();
    }

    /** Redraw the highlights of one region. */
    static void refreshRegion(ResourceKey<Level> dim, int rx, int rz) {
        MapWorld world = world();
        if (world == null) return;
        MapDimension d = world.getDimension(dim);
        if (d != null && d.getHighlightHandler() != null) d.getHighlightHandler().clearCachedHash(rx, rz);
    }

    private static MapWorld world() {
        WorldMapSession session = WorldMapSession.getCurrentSession();
        if (session == null) return null;
        MapProcessor processor = session.getMapProcessor();
        return processor == null ? null : processor.getMapWorld();
    }
}
