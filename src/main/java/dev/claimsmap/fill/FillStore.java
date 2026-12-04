package dev.claimsmap.fill;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import dev.claimsmap.ActiveMap;
import dev.claimsmap.ClaimsMapClient;
import net.fabricmc.loader.api.FabricLoader;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * On-disk storage, rooted at {@code <game dir>/claimsmap/<map host>/}:
 * <pre>
 *   tiles/&lt;world&gt;/&lt;zoom&gt;/&lt;x&gt;_&lt;z&gt;.png   cached squaremap tiles (never re-downloaded)
 *   tiles/&lt;world&gt;/&lt;zoom&gt;/&lt;x&gt;_&lt;z&gt;.missing  marker for tiles the map doesn't have
 *   fills/areas.json                   list of filled areas
 *   fills/&lt;id&gt;/&lt;rx&gt;_&lt;rz&gt;.png           filled pixels for one 512x512 region (full res)
 *   fills/&lt;id&gt;/&lt;rx&gt;_&lt;rz&gt;_low.png       same, 128x128, used when zoomed out
 *   calibration/&lt;dimension&gt;.bin        learned squaremap -> JourneyMap colour statistics
 * </pre>
 */
public final class FillStore {
    public static final int REGION = 512;
    public static final int LOW = 128;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private FillStore() {
    }

    /** One filled area as stored in areas.json. */
    public static final class FillArea {
        public int id;
        public String dimension; // e.g. minecraft:overworld
        public int minX, minZ, maxX, maxZ; // inclusive block bounds of the selection
        public boolean override;
        public long created;
        public List<int[]> regions = new ArrayList<>(); // [rx, rz] regions that have an image

        public boolean contains(int x, int z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }

        public String size() {
            return (maxX - minX + 1) + "x" + (maxZ - minZ + 1);
        }
    }

    // ---------------------------------------------------------------- paths

    /** Storage root of the map active in the current world. */
    public static Path root() {
        return rootFor(ActiveMap.url());
    }

    /** Storage root for one web map: {@code <game dir>/claimsmap/<map host>}. */
    public static Path rootFor(String url) {
        String host = null;
        try {
            if (url != null) host = URI.create(url).getHost();
        } catch (Exception ignored) {
        }
        if (host == null || host.isBlank()) host = "none";
        return FabricLoader.getInstance().getGameDir().resolve("claimsmap").resolve(safe(host));
    }

    public static String safeName(String s) {
        return safe(s);
    }

    static Path tileFile(String base, String world, int zoom, int x, int z, String ext) {
        return rootFor(base).resolve("tiles").resolve(safe(world)).resolve(String.valueOf(zoom)).resolve(x + "_" + z + ext);
    }

    static Path fillsDir() {
        return root().resolve("fills");
    }

    public static Path areaImage(int id, int rx, int rz, boolean low) {
        return fillsDir().resolve(String.valueOf(id)).resolve(rx + "_" + rz + (low ? "_low" : "") + ".png");
    }

    static Path calibrationFile(String dimension) {
        return root().resolve("calibration").resolve(safe(dimension) + ".bin");
    }

    static String safe(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "_");
    }

    // ---------------------------------------------------------------- areas

    public static synchronized List<FillArea> loadAreas() {
        Path f = fillsDir().resolve("areas.json");
        if (!Files.exists(f)) return new ArrayList<>();
        try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            List<FillArea> list = GSON.fromJson(r, new TypeToken<List<FillArea>>() {
            }.getType());
            return list == null ? new ArrayList<>() : new ArrayList<>(list);
        } catch (Exception e) {
            ClaimsMapClient.LOGGER.warn("Failed to read {}", f, e);
            return new ArrayList<>();
        }
    }

    public static synchronized void saveAreas(List<FillArea> areas) {
        Path f = fillsDir().resolve("areas.json");
        try {
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling("areas.json.tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(areas, w);
            }
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            ClaimsMapClient.LOGGER.warn("Failed to save {}", f, e);
        }
    }

    public static void deleteAreaFiles(int id) {
        deleteTree(fillsDir().resolve(String.valueOf(id)));
    }

    public static void deleteAllFills() {
        deleteTree(fillsDir());
    }

    public static void deleteTileCache() {
        deleteTree(root().resolve("tiles"));
    }

    private static void deleteTree(Path dir) {
        if (!Files.exists(dir)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException e) {
            ClaimsMapClient.LOGGER.warn("Failed to delete {}", dir, e);
        }
    }

    // ---------------------------------------------------------------- images (ARGB int arrays)

    /** Reads a PNG as ARGB pixels, or null if missing/unreadable. Result is always w*h of the image. */
    public static int[] readArgb(Path file, int expectedSize) {
        if (!Files.exists(file)) return null;
        try {
            BufferedImage img = ImageIO.read(file.toFile());
            if (img == null) return null;
            int w = img.getWidth(), h = img.getHeight();
            int[] px = img.getRGB(0, 0, w, h, null, 0, w);
            if (w == expectedSize && h == expectedSize) return px;
            // Unexpected size: nearest-neighbour resample to the expected size.
            int[] out = new int[expectedSize * expectedSize];
            for (int y = 0; y < expectedSize; y++) {
                int sy = y * h / expectedSize;
                for (int x = 0; x < expectedSize; x++) out[y * expectedSize + x] = px[sy * w + x * w / expectedSize];
            }
            return out;
        } catch (Exception e) {
            ClaimsMapClient.LOGGER.warn("Failed to read image {}: {}", file, e.toString());
            return null;
        }
    }

    public static void writeArgb(Path file, int[] px, int size) throws IOException {
        Files.createDirectories(file.getParent());
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, size, size, px, 0, size);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        ImageIO.write(img, "png", tmp.toFile());
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }
}
