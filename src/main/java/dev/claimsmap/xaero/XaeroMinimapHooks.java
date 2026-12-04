package dev.claimsmap.xaero;

import dev.claimsmap.MapIntegrations;
import xaero.common.XaeroMinimapSession;
import xaero.common.minimap.MinimapProcessor;
import xaero.common.minimap.highlight.AbstractHighlighter;
import xaero.common.minimap.highlight.DimensionHighlighterHandler;
import xaero.common.minimap.write.MinimapWriter;

import java.util.List;

public final class XaeroMinimapHooks {
    private XaeroMinimapHooks() {
    }

    public static void onRegistryEnd(List<AbstractHighlighter> highlighters) {
        if (MapIntegrations.XAERO_WORLDMAP) XaeroBothHooks.removeWrappedWorldMapHighlighter(highlighters);
        for (AbstractHighlighter h : highlighters) if (h instanceof MinimapClaimHighlighter) return;
        highlighters.add(new MinimapClaimHighlighter());
    }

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
