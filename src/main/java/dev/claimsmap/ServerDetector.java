package dev.claimsmap;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;

import java.lang.reflect.Field;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Works out which server the player is on from what the server shows on screen. Sources, in order:
 * <ol>
 *   <li>the tab list (player list) header and footer - Blossomcraft shows the server name there;</li>
 *   <li>the player's own tab list name (e.g. "[Lotus] Steve");</li>
 *   <li>the sidebar scoreboard title.</li>
 * </ol>
 * Other players' tab entries are deliberately ignored: on a proxy network they can be tagged with other servers.
 * Text is normalised (colour codes removed, small caps / fullwidth / accented letters folded to a-z) and matched
 * as whole words against the configured map names.
 */
final class ServerDetector {
    // Unicode "small caps" letters commonly used by servers, in a..z order ('x' has none: plain x).
    private static final String SMALL_CAPS = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘǫʀꜱᴛᴜᴠᴡxʏᴢ";
    private static final String[] HINTS = {"server", "world", "connected", "you are on", "playing on", "realm"};

    private static Field headerField, footerField;
    private static boolean fieldsResolved;

    private ServerDetector() {
    }

    /** The map named by the server's UI, or null if none (or ambiguous). */
    static ClaimsConfig.MapProfile detect() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return null;

        String tab = tabHeaderFooter();
        ClaimsConfig.MapProfile p = match(normalize(tab));
        if (p != null) return p;

        ClientPacketListener conn = mc.getConnection();
        if (conn != null) {
            PlayerInfo self = conn.getPlayerInfo(mc.player.getUUID());
            if (self != null && self.getTabListDisplayName() != null) {
                p = match(normalize(self.getTabListDisplayName().getString()));
                if (p != null) return p;
            }
        }

        Objective obj = mc.level.getScoreboard().getDisplayObjective(DisplaySlot.SIDEBAR);
        if (obj != null) return match(normalize(obj.getDisplayName().getString()));
        return null;
    }

    /** Plain text of the tab list header + footer ("" if none). Cheap; also used to notice changes. */
    static String tabHeaderFooter() {
        PlayerTabOverlay tab = Minecraft.getInstance().gui.getTabList();
        resolveFields();
        StringBuilder b = new StringBuilder();
        for (Field f : new Field[]{headerField, footerField}) {
            if (f == null) continue;
            try {
                Object c = f.get(tab);
                if (c instanceof Component comp) b.append(comp.getString()).append('\n');
            } catch (IllegalAccessException ignored) {
            }
        }
        return b.toString();
    }

    /** Minecraft 26.1 is not obfuscated, so the private fields can be found by name (with a type-based fallback). */
    private static void resolveFields() {
        if (fieldsResolved) return;
        fieldsResolved = true;
        try {
            headerField = PlayerTabOverlay.class.getDeclaredField("header");
            footerField = PlayerTabOverlay.class.getDeclaredField("footer");
        } catch (NoSuchFieldException e) {
            List<Field> comps = new ArrayList<>();
            for (Field f : PlayerTabOverlay.class.getDeclaredFields()) {
                if (Component.class.isAssignableFrom(f.getType())) comps.add(f);
            }
            if (!comps.isEmpty()) headerField = comps.get(0);
            if (comps.size() > 1) footerField = comps.get(1);
        }
        for (Field f : new Field[]{headerField, footerField}) {
            if (f != null) f.setAccessible(true);
        }
        if (headerField == null) ClaimsMapClient.LOGGER.warn("Could not find the tab list header; server detection limited");
    }

    /** Whole-word match against the map names. Several names (e.g. a server list) -> pick the one next to a hint. */
    static ClaimsConfig.MapProfile match(String text) {
        if (text.isEmpty()) return null;
        List<ClaimsConfig.MapProfile> hits = new ArrayList<>();
        List<Integer> positions = new ArrayList<>();
        for (ClaimsConfig.MapProfile p : ClaimsConfig.get().maps) {
            int pos = wordIndex(text, normalize(p.name));
            if (pos >= 0) {
                hits.add(p);
                positions.add(pos);
            }
        }
        if (hits.size() == 1) return hits.get(0);
        if (hits.isEmpty()) return null;
        // Several names (e.g. a list of all servers): take the one that directly follows a hint such as
        // "Server:" or "You are on" (within 25 characters after it).
        ClaimsConfig.MapProfile best = null;
        int bestDist = Integer.MAX_VALUE;
        for (String hint : HINTS) {
            for (int h = text.indexOf(hint); h >= 0; h = text.indexOf(hint, h + 1)) {
                int after = h + hint.length();
                String window = text.substring(after, Math.min(text.length(), after + 25));
                for (ClaimsConfig.MapProfile p : hits) {
                    int d = wordIndex(window, normalize(p.name));
                    if (d >= 0 && d < bestDist) {
                        bestDist = d;
                        best = p;
                    }
                }
            }
        }
        return best;
    }

    /** Index of {@code word} in {@code text} not surrounded by other letters, or -1. */
    private static int wordIndex(String text, String word) {
        if (word.isEmpty()) return -1;
        for (int i = text.indexOf(word); i >= 0; i = text.indexOf(word, i + 1)) {
            boolean startOk = i == 0 || !Character.isLetter(text.charAt(i - 1));
            int end = i + word.length();
            boolean endOk = end >= text.length() || !Character.isLetter(text.charAt(end));
            if (startOk && endOk) return i;
        }
        return -1;
    }

    /** Lower-case ASCII-ish form: strips legacy § codes, folds small caps / fullwidth / accented letters. */
    static String normalize(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '§' && i + 1 < s.length()) { // legacy formatting code
                i++;
                continue;
            }
            int sc = SMALL_CAPS.indexOf(c);
            if (sc >= 0) {
                b.append((char) ('a' + sc));
                continue;
            }
            if (c >= 'Ａ' && c <= 'Ｚ') c = (char) (c - 'Ａ' + 'a'); // fullwidth A-Z
            else if (c >= 'ａ' && c <= 'ｚ') c = (char) (c - 'ａ' + 'a'); // fullwidth a-z
            b.append(c);
        }
        String folded = Normalizer.normalize(b.toString(), Normalizer.Form.NFKD).replaceAll("\\p{M}", "");
        return folded.toLowerCase(Locale.ROOT);
    }
}
