package dev.claimsmap.xaero;

public final class XaeroHighlightContext {
    private static final ThreadLocal<XaeroHighlightContext> CURRENT = ThreadLocal.withInitial(XaeroHighlightContext::new);

    public boolean discovered = true;
    public int[] ourColors;
    public boolean tooltipQuery;

    public static XaeroHighlightContext get() {
        return CURRENT.get();
    }
}
