package dev.claimsmap;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * One drawable area parsed from squaremap's markers.json.
 *
 * @param key          stable identifier (used as overlay id so unchanged claims aren't re-created on refresh)
 * @param outline      polygon vertices as {x, z} pairs in block-edge coordinates
 * @param holes        optional inner rings
 * @param title        hover text (popup/tooltip with HTML stripped)
 */
public record ClaimShape(
        String key,
        ResourceKey<Level> dimension,
        List<int[]> outline,
        List<List<int[]>> holes,
        int minX, int minZ, int maxX, int maxZ,
        int strokeColor, float strokeOpacity, float strokeWidth,
        int fillColor, float fillOpacity,
        String title,
        String layer
) {
}
