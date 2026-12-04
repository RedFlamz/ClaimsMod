package dev.claimsmap.xaero;

import dev.claimsmap.MapIntegrations;
import xaero.common.XaeroMinimapSession;
import xaero.common.minimap.MinimapProcessor;
import xaero.common.minimap.highlight.AbstractHighlighter;
import xaero.common.minimap.highlight.DimensionHighlighterHandler;
import xaero.common.minimap.write.MinimapWriter;

import java.util.List;

/** Calls into Xaero's Minimap. Only loaded when it is installed. */
public final class XaeroMinimapHooks {
    private XaeroMinimapHooks() {
    }

    /**
     * Called by the registry mixin just before a new minimap session seals its highlighter list.
     * <p>
     * When the World Map is installed, the minimap wraps every World Map highlighter - including ours - so claims
     * would follow the World Map's settings. That wrapper is removed and our own minimap highlighter added instead,
     * so the "On minimap" setting works.
     */
    public static void onRegistryEnd(List<AbstractHighlighter> highlighters) {
        if (MapIntegrations.XAERO_WORLDMAP) XaeroBothHooks.removeWrappedWorldMapHighlighter(highlighters);
        for (AbstractHighlighter h : highlighters) if (h instanceof MinimapClaimHighlighter) return;
        highlighters.add(new MinimapClaimHighlighter());
    }

    /** Ask the minimap to re-apply highlights for the current dimension. */
    static void refresh() {
        XaeroMinimapSession session = XaeroMinimapSession.getCurrentSession();
        if (session == null) return;
        MinimapProcessor processor = session.getMinimapProcessor();
        if (processor == null) return;
        MinimapWriter writer = processor.getMinimapWriter();
        if (writer == null) return;
        DimensionHighlighterHandler handler = writer.getDimensionHighlightHandler();
        if (handler != null) handler.requestRefresh();
    }
}
