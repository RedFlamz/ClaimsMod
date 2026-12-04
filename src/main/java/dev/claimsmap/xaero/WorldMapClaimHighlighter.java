package dev.claimsmap.xaero;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import xaero.map.highlight.AbstractHighlighter;

import java.util.List;

/**
 * Draws claims and map fill on Xaero's World Map. Registered into every new World Map session by
 * {@code WorldMapHighlighterRegistryMixin}. Only loaded when Xaero's World Map is installed.
 */
public final class WorldMapClaimHighlighter extends AbstractHighlighter {
    public WorldMapClaimHighlighter() {
        super(true); // also draw over unexplored parts of the map (claims there, and map fill)
    }

    @Override
    public int calculateRegionHash(ResourceKey<Level> dim, int rx, int rz) {
        return XaeroClaimRenderer.regionHash(dim, rx, rz, false);
    }

    @Override
    public boolean regionHasHighlights(ResourceKey<Level> dim, int rx, int rz) {
        return XaeroClaimRenderer.regionHasHighlights(dim, rx, rz, false);
    }

    @Override
    public boolean chunkIsHighlit(ResourceKey<Level> dim, int cx, int cz) {
        return XaeroClaimRenderer.chunkHasHighlights(dim, cx, cz, false);
    }

    @Override
    public int[] getChunkHighlitColor(ResourceKey<Level> dim, int cx, int cz) {
        XaeroHighlightContext ctx = XaeroHighlightContext.get();
        boolean drawn = XaeroClaimRenderer.chunkColors(dim, cx, cz, false, ctx.discovered, resultStore);
        ctx.ourColors = drawn ? resultStore : null;
        return drawn ? resultStore : null;
    }

    @Override
    public Component getBlockHighlightSubtleTooltip(ResourceKey<Level> dim, int x, int z) {
        return XaeroClaimRenderer.tooltip(dim, x, z, false);
    }

    @Override
    public Component getBlockHighlightBluntTooltip(ResourceKey<Level> dim, int x, int z) {
        return XaeroClaimRenderer.tooltip(dim, x, z, false);
    }

    @Override
    public void addMinimapBlockHighlightTooltips(List<Component> list, ResourceKey<Level> dim, int x, int z, int width) {
        // Only used if the minimap wraps World Map highlighters; we register our own minimap highlighter instead.
        Component c = XaeroClaimRenderer.tooltip(dim, x, z, true);
        if (c != null) list.add(c);
    }
}
