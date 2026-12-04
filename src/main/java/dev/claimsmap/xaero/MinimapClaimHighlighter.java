package dev.claimsmap.xaero;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import xaero.common.minimap.highlight.AbstractHighlighter;
import xaero.hud.minimap.info.render.compile.InfoDisplayCompiler;

/**
 * Draws claims on Xaero's Minimap. Registered into every new minimap session by
 * {@code MinimapHighlighterRegistryMixin}. Only loaded when Xaero's Minimap is installed.
 */
public final class MinimapClaimHighlighter extends AbstractHighlighter {
    public MinimapClaimHighlighter() {
        super(false); // the minimap only shows explored terrain around the player anyway
    }

    @Override
    public boolean regionHasHighlights(ResourceKey<Level> dim, int rx, int rz) {
        return XaeroClaimRenderer.regionHasHighlights(dim, rx, rz, true);
    }

    @Override
    public boolean chunkIsHighlit(ResourceKey<Level> dim, int cx, int cz) {
        return XaeroClaimRenderer.chunkHasHighlights(dim, cx, cz, true);
    }

    @Override
    public int[] getChunkHighlitColor(ResourceKey<Level> dim, int cx, int cz) {
        return XaeroClaimRenderer.chunkColors(dim, cx, cz, true, true, resultStore) ? resultStore : null;
    }

    @Override
    public void addBlockHighlightTooltips(InfoDisplayCompiler compiler, ResourceKey<Level> dim, int x, int z, int width) {
        Component c = XaeroClaimRenderer.tooltip(dim, x, z, true);
        if (c != null) compiler.addLine(c);
    }
}
