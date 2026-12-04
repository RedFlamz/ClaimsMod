package dev.claimsmap;

import java.text.SimpleDateFormat;
import java.util.Date;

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

    static void setData(String url, ClaimIndex newIndex) {
        if (url == null || !url.equals(ActiveMap.url())) return;
        index = newIndex;
        lastUpdated = System.currentTimeMillis();
        lastChecked = lastUpdated;
        lastError = null;
        MapIntegrations.onClaimsChanged(newIndex);
    }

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

    static void onMapChanged() {
        index = ClaimIndex.EMPTY;
        lastUpdated = 0;
        lastChecked = 0;
        lastError = null;
        MapIntegrations.onMapChanged();
    }

    public static boolean hasMap() {
        return ActiveMap.current() != null;
    }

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
