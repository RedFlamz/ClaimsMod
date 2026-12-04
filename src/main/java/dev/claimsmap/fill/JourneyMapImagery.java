package dev.claimsmap.fill;

import dev.claimsmap.ClaimsMapClient;
import journeymap.api.v2.client.IClientAPI;
import journeymap.api.v2.client.display.Context;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** JourneyMap's own map imagery for the fill importer. JourneyMap only. */
public final class JourneyMapImagery implements FillImporter.Imagery {
    private static final int R = FillStore.REGION;
    private final IClientAPI api;

    public JourneyMapImagery(IClientAPI api) {
        this.api = api;
    }

    @Override
    public String name() {
        return "JourneyMap";
    }

    /** JourneyMap's current imagery (ARGB, 512x512, transparent where unexplored) for one region, or null. */
    @Override
    public int[] region(ResourceKey<Level> dim, int rx, int rz) {
        CompletableFuture<int[]> future = new CompletableFuture<>();
        Minecraft.getInstance().execute(() -> {
            try {
                api.requestMapTile(ClaimsMapClient.MOD_ID, dim, Context.MapType.Day,
                        new ChunkPos(rx * 32, rz * 32), new ChunkPos(rx * 32 + 31, rz * 32 + 31),
                        null, 0, false, img -> {
                            if (img == null) {
                                future.complete(null);
                                return;
                            }
                            try {
                                int w = img.getWidth(), h = img.getHeight();
                                int[] px = new int[R * R];
                                for (int z = 0; z < R; z++) {
                                    int sz = z * h / R;
                                    for (int x = 0; x < R; x++) px[z * R + x] = img.getPixel(x * w / R, sz);
                                }
                                future.complete(px);
                            } catch (Throwable t) {
                                future.complete(null);
                            } finally {
                                img.close();
                            }
                        });
            } catch (Throwable t) {
                ClaimsMapClient.LOGGER.warn("JourneyMap tile request failed: {}", t.toString());
                future.complete(null);
            }
        });
        try {
            return future.get(60, TimeUnit.SECONDS);
        } catch (Exception e) {
            ClaimsMapClient.LOGGER.warn("Timed out waiting for JourneyMap imagery of region {},{}", rx, rz);
            return null;
        }
    }
}
