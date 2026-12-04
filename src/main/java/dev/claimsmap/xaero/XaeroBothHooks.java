package dev.claimsmap.xaero;

import dev.claimsmap.mixin.WorldMapHighlighterAccessor;
import xaero.common.minimap.highlight.AbstractHighlighter;
import xaero.common.mods.WorldMapHighlighter;

import java.util.List;

final class XaeroBothHooks {
    private XaeroBothHooks() {
    }

    static void removeWrappedWorldMapHighlighter(List<AbstractHighlighter> highlighters) {
        highlighters.removeIf(h -> h instanceof WorldMapHighlighter w
                && ((WorldMapHighlighterAccessor) w).claimsmap$getHighlighter() instanceof WorldMapClaimHighlighter);
    }
}
