package dev.claimsmap;

import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * The claims of the active web map, independent of which map mod draws them.
 * <p>
 * Written on the client thread only; {@link #index()} may be read from any thread (Xaero's map threads read it
 * while building map textures). The index itself is immutable and replaced as a whole.
 */
public final class ClaimData {
    private static volatile ClaimIndex index = ClaimIndex.EMPTY;
    private static long lastUpdated; // data last changed
    private static long lastChecked; // server last asked
    private static String lastError;

    private ClaimData() {
    }

    public static ClaimIndex index() {
        return index;
    }

    /** New claim data for {@code url}; ignored if the player switched to another map meanwhile. */
    static void setData(String url, ClaimIndex newIndex) {
        if (url == null || !url.equals(ActiveMap.url())) return;
        index = newIndex;
        lastUpdated = System.currentTimeMillis();
        lastChecked = lastUpdated;
        lastError = null;
        MapIntegrations.onClaimsChanged(newIndex);
    }

    /** A refresh found the data unchanged (HTTP 304): nothing to redraw. */
    static void setUnchanged(String url) {
        if (url == null || !url.equals(ActiveMap.url())) return;
        lastChecked = System.currentTimeMillis();
        lastError = null;
        MapIntegrations.onStatusChanged();
    }

    static void setFetchError(String error) {
        lastError = error;
        MapIntegrations.onStatusChanged();
    }

    /** The world's map changed (or the player left): drop everything from the previous map. */
    static void onMapChanged() {
        index = ClaimIndex.EMPTY;
        lastUpdated = 0;
        lastChecked = 0;
        lastError = null;
        MapIntegrations.onMapChanged();
    }

    /** Claims/fills are only drawn in worlds that have been assigned a web map. */
    public static boolean hasMap() {
        return ActiveMap.current() != null;
    }

    /** One-line human readable status, used by button tooltips and the settings screen. */
    public static String statusLine() {
        if (ActiveMap.current() == null) {
            return ActiveMap.inWorld() ? "No map selected for this world" : "Not in a world";
        }
        String prefix = ActiveMap.displayName() + ": ";
        if (ClaimFetcher.isFetching() && lastUpdated == 0) return prefix + "downloading claims...";
        if (lastUpdated == 0) {
            return prefix + (lastError != null ? "fetch failed: " + lastError : "waiting for first download...");
        }
        SimpleDateFormat fmt = new SimpleDateFormat("HH:mm");
        String s = prefix + index.size() + " claims, changed " + fmt.format(new Date(lastUpdated))
                + ", checked " + fmt.format(new Date(Math.max(lastChecked, lastUpdated)));
        if (lastError != null) s += " (last check failed: " + lastError + ")";
        return s;
    }
}
