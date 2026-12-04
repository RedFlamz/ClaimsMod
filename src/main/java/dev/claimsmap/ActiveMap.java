package dev.claimsmap;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public final class ActiveMap {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public static final String NONE = "";

    private static Map<String, String> assignments;
    private static String worldKey; // current world or null when not in one
    private static volatile ClaimsConfig.MapProfile current; // read by the fetcher thread
    private static boolean promptPending;
    private static ClaimsConfig.MapProfile detected;

    private static final int SCAN_TICKS = 300;
    private static final int SWITCH_DELAY = 30;
    private static long ticks;
    private static long scanFrom = -1, scanUntil = -1, nextScan;
    private static Object lastLevel;
    private static String lastTab = "";
    private static long levelSeenAt = -1;

    private ActiveMap() {
    }

    public static ClaimsConfig.MapProfile current() {
        return current;
    }

    public static String url() {
        ClaimsConfig.MapProfile p = current;
        return p == null ? null : p.url;
    }

    public static String displayName() {
        return current == null ? "None" : current.name;
    }

    public static boolean inWorld() {
        return worldKey != null;
    }

    public static ClaimsConfig.MapProfile detected() {
        return detected;
    }

    public static void onWorldStarted(String jmWorldId) {
        String key = serverAddress() + "|" + (jmWorldId == null || jmWorldId.isBlank() ? "default" : jmWorldId);
        if (key.equals(worldKey)) return; // e.g. dimension change in the same world
        worldKey = key;
        promptPending = false;
        String assigned = assignments().get(key);
        activate(assigned == null ? null : ClaimsConfig.get().profile(assigned));
        startScan(SWITCH_DELAY);
    }

    public static void onDisconnected() {
        worldKey = null;
        detected = null;
        promptPending = false;
        scanUntil = -1;
        lastLevel = null;
        lastTab = "";
        levelSeenAt = -1;
        activate(null);
    }

    public static void assign(ClaimsConfig.MapProfile profile) {
        promptPending = false;
        if (worldKey == null) return;
        remember(profile);
        activate(profile);
    }

    public static void askLater() {
        promptPending = false;
    }

    private static void remember(ClaimsConfig.MapProfile profile) {
        String value = profile == null ? NONE : profile.name;
        if (value.equals(assignments().get(worldKey))) return;
        assignments().put(worldKey, value);
        saveAssignments();
    }

    private static void startScan(int delay) {
        scanFrom = ticks + delay;
        scanUntil = scanFrom + SCAN_TICKS;
        nextScan = scanFrom;
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (worldKey != null && mc.level == null && mc.getConnection() == null) {
            onDisconnected();
            return;
        }
        if (mc.level == null || mc.player == null) return;
        ticks++;
        boolean autoDetect = ClaimsConfig.get().autoDetectServer;

        // new world object means we joined or switched server through the hub (or changed dimension)
        if (mc.level != lastLevel) {
            boolean firstLevel = lastLevel == null;
            lastLevel = mc.level;
            if (levelSeenAt < 0) levelSeenAt = ticks;
            if (!firstLevel) detected = null;
            startScan(firstLevel ? 0 : SWITCH_DELAY);
        }
        if (worldKey == null) {
            String id = MapIntegrations.worldId();
            if (id != null || !MapIntegrations.JOURNEYMAP || ticks - levelSeenAt > 60) onWorldStarted(id);
            if (worldKey == null) return;
        }

        // a changed tab header usually means the server changed (or finished sending its header)
        if (autoDetect && ticks % 10 == 0) {
            String tab = ServerDetector.tabHeaderFooter();
            if (!tab.equals(lastTab)) {
                lastTab = tab;
                if (ticks >= scanFrom) startScan(0);
            }
        }

        if (scanUntil >= 0 && ticks >= nextScan) {
            nextScan = ticks + 10;
            ClaimsConfig.MapProfile seen = autoDetect ? ServerDetector.detect() : null;
            if (seen != null) {
                scanUntil = -1;
                promptPending = false;
                boolean changed = detected == null || !detected.name.equalsIgnoreCase(seen.name);
                detected = seen;
                if (current == null || !current.name.equalsIgnoreCase(seen.name)) activate(seen);
                remember(seen);
                if (changed) ClaimsMapClient.LOGGER.info("Detected server: {}", seen.name);
            } else if (ticks > scanUntil) {
                scanUntil = -1;
                // nothing names a server so use the remembered choice or ask if there is none
                if (!assignments().containsKey(worldKey) && current == null && shouldPrompt()) promptPending = true;
            }
        }

        if (promptPending && mc.screen == null) {
            promptPending = false;
            mc.setScreen(new ServerSelectScreen(null, true));
        }
    }

    private static boolean shouldPrompt() {
        ServerData server = Minecraft.getInstance().getCurrentServer();
        if (server == null || server.ip == null) return false; // singleplayer
        String match = ClaimsConfig.get().promptServerMatch.trim().toLowerCase(Locale.ROOT);
        return match.isEmpty() || server.ip.toLowerCase(Locale.ROOT).contains(match);
    }

    private static void activate(ClaimsConfig.MapProfile profile) {
        String oldUrl = url();
        current = profile;
        String newUrl = url();
        if (oldUrl == null ? newUrl == null : oldUrl.equals(newUrl)) return;
        ClaimsMapClient.LOGGER.info("Active map: {}", profile == null ? "none" : profile.name + " (" + profile.url + ")");
        ClaimData.onMapChanged();
        if (newUrl != null) ClaimFetcher.onMapChanged();
    }

    public static void refreshFromConfig() {
        if (worldKey == null) return;
        detected = null;
        startScan(0); // re-detect with the new names
        String assigned = assignments().get(worldKey);
        activate(assigned == null ? null : ClaimsConfig.get().profile(assigned));
    }

    private static String serverAddress() {
        ServerData server = Minecraft.getInstance().getCurrentServer();
        if (server == null || server.ip == null) return "singleplayer";
        return server.ip.toLowerCase(Locale.ROOT).trim();
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("claimsmap-worlds.json");
    }

    private static Map<String, String> assignments() {
        if (assignments != null) return assignments;
        assignments = new HashMap<>();
        Path f = file();
        if (Files.exists(f)) {
            try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                Map<String, String> m = GSON.fromJson(r, new TypeToken<Map<String, String>>() {
                }.getType());
                if (m != null) assignments.putAll(m);
            } catch (Exception e) {
                ClaimsMapClient.LOGGER.warn("Failed to read {}", f, e);
            }
        }
        return assignments;
    }

    private static void saveAssignments() {
        Path f = file();
        try {
            Files.createDirectories(f.getParent());
            try (Writer w = Files.newBufferedWriter(f, StandardCharsets.UTF_8)) {
                GSON.toJson(assignments(), w);
            }
        } catch (Exception e) {
            ClaimsMapClient.LOGGER.warn("Failed to save {}", f, e);
        }
    }
}
