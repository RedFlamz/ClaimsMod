package dev.claimsmap.xaero;

import dev.claimsmap.mixin.WorldMapHighlighterAccessor;
import xaero.common.minimap.highlight.AbstractHighlighter;
import xaero.common.mods.WorldMapHighlighter;

import java.util.List;

/** Code that touches both Xaero mods at once. Only loaded when the Minimap AND the World Map are installed. */
final class XaeroBothHooks {
    private XaeroBothHooks() {
    }

    static void removeWrappedWorldMapHighlighter(List<AbstractHighlighter> highlighters) {
        highlighters.removeIf(h -> h instanceof WorldMapHighlighter w
                && ((WorldMapHighlighterAccessor) w).claimsmap$getHighlighter() instanceof WorldMapClaimHighlighter);
    }
}
