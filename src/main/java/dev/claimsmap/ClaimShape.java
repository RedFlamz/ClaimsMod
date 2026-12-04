package dev.claimsmap;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.List;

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
