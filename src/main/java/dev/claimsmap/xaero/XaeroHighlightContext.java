package dev.claimsmap.xaero;

/**
 * What Xaero's World Map knows about the chunk it is applying highlights to, but doesn't pass to highlighters.
 * Set by {@code WorldMapHighlightApplyMixin} around {@code DimensionHighlighterHandler.applyChunkHighlightColors},
 * which calls our highlighter synchronously on the same thread.
 */
public final class XaeroHighlightContext {
    private static final ThreadLocal<XaeroHighlightContext> CURRENT = ThreadLocal.withInitial(XaeroHighlightContext::new);

    /** Whether Xaero has explored the chunk (true when unknown, e.g. for calls from elsewhere). */
    public boolean discovered = true;
    /** The colours our highlighter returned for this chunk, or null if it drew nothing. */
    public int[] ourColors;
    /**
     * True while Xaero looks up a hover tooltip. Claims are drawn live on the World Map (not as highlights), so
     * our highlighter only reports them as present during tooltip lookups - otherwise Xaero would bake them in.
     */
    public boolean tooltipQuery;

    public static XaeroHighlightContext get() {
        return CURRENT.get();
    }
}
