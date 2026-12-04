package dev.claimsmap.xaero;

import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.claimsmap.ClaimData;
import dev.claimsmap.ClaimShape;
import dev.claimsmap.ClaimsConfig;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.joml.Matrix4f;

import java.util.Arrays;
import java.util.List;

/**
 * Draws claims live on Xaero's fullscreen World Map, every frame, into Xaero's own overlay buffer (the one it
 * uses for the hovered-chunk highlight): after the terrain, before waypoints and players.
 * <p>
 * Claims used to be baked into Xaero's map textures as "highlights", but every change (toggling, a claims refresh)
 * made Xaero queue each region for a full reload, so the map updated about one region every few seconds. Drawn
 * live, toggling and refreshes show immediately and Xaero's region pipeline is never involved. Map fill (which
 * rarely changes) is still baked in; the minimap still uses highlights (it redraws continuously anyway).
 * <p>
 * Coordinates: Xaero's pose is in blocks with the origin at the floored camera position. Render thread only.
 * Contains no Xaero types.
 */
public final class XaeroClaimOverlay {
    /** Claims smaller than this many physical pixels are skipped when zoomed out. */
    private static final double MIN_PIXELS = 1.0;
    /** Outline thickness in physical pixels (at most one block when zoomed in). */
    private static final double LINE_PIXELS = 2.0;

    private static double[] crossings = new double[64];

    private XaeroClaimOverlay() {
    }

    /**
     * @param camX  floored camera block X (Xaero's pose origin)
     * @param scale physical pixels per block
     * @param halfW half the window width in physical pixels (for culling)
     */
    public static void draw(Matrix4f pose, VertexConsumer vc, ResourceKey<Level> dim, int camX, int camZ,
                            double cameraX, double cameraZ, double scale, double halfW, double halfH) {
        if (dim == null || scale <= 0) return;
        ClaimsConfig cfg = ClaimsConfig.get();
        if (cfg.showClaims && ClaimData.hasMap()) {
            int x1 = (int) Math.floor(cameraX - halfW / scale) - 2, x2 = (int) Math.ceil(cameraX + halfW / scale) + 2;
            int z1 = (int) Math.floor(cameraZ - halfH / scale) - 2, z2 = (int) Math.ceil(cameraZ + halfH / scale) + 2;
            drawBox(pose, vc, dim, camX, camZ, x1, z1, x2, z2, LINE_PIXELS / scale, MIN_PIXELS / scale);
        }
        XaeroMapScreen.drawSelection(pose, vc, camX, camZ, LINE_PIXELS / scale);
    }

    /**
     * Xaero's Minimap when it shows World Map imagery (the default with both mods): the pose is in blocks with
     * the origin at the player's block, the view is [x1, x2) x [z1, z2). {@code zoom} is the minimap zoom.
     */
    public static void drawMinimap(Matrix4f pose, VertexConsumer vc, ResourceKey<Level> dim, int playerX, int playerZ,
                                   int x1, int z1, int x2, int z2, double zoom) {
        if (dim == null || vc == null) return;
        ClaimsConfig cfg = ClaimsConfig.get();
        if (!cfg.showClaims || !cfg.showOnMinimap || !ClaimData.hasMap()) return;
        double perBlock = zoom > 0 ? zoom : 1;
        drawBox(pose, vc, dim, playerX, playerZ, x1, z1, x2, z2, 1.5 / perBlock, 0.75 / perBlock);
    }

    private static void drawBox(Matrix4f pose, VertexConsumer vc, ResourceKey<Level> dim, int originX, int originZ,
                                int x1, int z1, int x2, int z2, double line, double minBlocks) {
        ClaimData.index().forEachInBox(dim, x1, z1, x2, z2, s -> {
            int w = s.maxX() - s.minX(), h = s.maxZ() - s.minZ();
            if (Math.max(w, h) < minBlocks) return;
            drawShape(pose, vc, s, originX, originZ, line, x1, z1, x2, z2);
        });
    }

    private static void drawShape(Matrix4f pose, VertexConsumer vc, ClaimShape s, int camX, int camZ, double line,
                                  int vx1, int vz1, int vx2, int vz2) {
        int w = s.maxX() - s.minX(), h = s.maxZ() - s.minZ();
        boolean rect = isRectangle(s);
        // A few pixels on screen: one quad in the outline colour reads the same and is 5x cheaper (zoomed out).
        if (rect && Math.max(w, h) < line * 2 && s.strokeOpacity() > 0) {
            quad(pose, vc, s.minX() - camX, s.minZ() - camZ, s.maxX() - camX, s.maxZ() - camZ,
                    s.strokeColor(), Math.max(s.fillOpacity(), s.strokeOpacity() * 0.7f));
            return;
        }
        float t = (float) Math.min(Math.min(1.0, line * Math.max(1f, s.strokeWidth())), Math.min(w, h) / 2.0);
        // Interior.
        if (s.fillOpacity() > 0) {
            if (rect) {
                quad(pose, vc, s.minX() - camX, s.minZ() - camZ, s.maxX() - camX, s.maxZ() - camZ, s.fillColor(), s.fillOpacity());
            } else {
                fillPolygon(pose, vc, s, camX, camZ, Math.max(vz1, s.minZ()), Math.min(vz2, s.maxZ()));
            }
        }
        // Outline.
        if (s.strokeOpacity() > 0 && t > 0) {
            int c = s.strokeColor();
            float a = s.strokeOpacity();
            if (rect) { // inside the box, like the web map's 1-block ring
                float x1 = s.minX() - camX, z1 = s.minZ() - camZ, x2 = s.maxX() - camX, z2 = s.maxZ() - camZ;
                quad(pose, vc, x1, z1, x2, z1 + t, c, a);
                quad(pose, vc, x1, z2 - t, x2, z2, c, a);
                quad(pose, vc, x1, z1 + t, x1 + t, z2 - t, c, a);
                quad(pose, vc, x2 - t, z1 + t, x2, z2 - t, c, a);
            } else {
                outline(pose, vc, s.outline(), camX, camZ, t, c, a);
                for (List<int[]> hole : s.holes()) outline(pose, vc, hole, camX, camZ, t, c, a);
            }
        }
    }

    /** Scanline fill of a polygon (even-odd over outline and holes), one block row at a time. */
    private static void fillPolygon(Matrix4f pose, VertexConsumer vc, ClaimShape s, int camX, int camZ, int zFrom, int zTo) {
        int c = s.fillColor();
        float a = s.fillOpacity();
        for (int z = zFrom; z < zTo; z++) {
            double zc = z + 0.5;
            int n = 0;
            n = crossings(s.outline(), zc, n);
            for (List<int[]> hole : s.holes()) n = crossings(hole, zc, n);
            if (n < 2) continue;
            Arrays.sort(crossings, 0, n);
            for (int i = 0; i + 1 < n; i += 2) {
                quad(pose, vc, (float) (crossings[i] - camX), z - camZ, (float) (crossings[i + 1] - camX), z + 1 - camZ, c, a);
            }
        }
    }

    private static int crossings(List<int[]> ring, double z, int n) {
        for (int i = 0, j = ring.size() - 1; i < ring.size(); j = i++) {
            int[] p = ring.get(i), q = ring.get(j);
            if ((p[1] > z) != (q[1] > z)) {
                if (n == crossings.length) crossings = Arrays.copyOf(crossings, n * 2);
                crossings[n++] = (double) (q[0] - p[0]) * (z - p[1]) / (q[1] - p[1]) + p[0];
            }
        }
        return n;
    }

    /** Each edge of the ring as a thin quad of thickness t, centred on the edge. */
    private static void outline(Matrix4f pose, VertexConsumer vc, List<int[]> ring, int camX, int camZ, float t, int color, float a) {
        float r = ((color >> 16) & 255) / 255f, g = ((color >> 8) & 255) / 255f, b = (color & 255) / 255f;
        for (int i = 0, j = ring.size() - 1; i < ring.size(); j = i++) {
            float ax = ring.get(j)[0] - camX, az = ring.get(j)[1] - camZ;
            float bx = ring.get(i)[0] - camX, bz = ring.get(i)[1] - camZ;
            float dx = bx - ax, dz = bz - az;
            float len = (float) Math.sqrt(dx * dx + dz * dz);
            if (len == 0) continue;
            float nx = -dz / len * t / 2, nz = dx / len * t / 2;
            vc.addVertex(pose, ax - nx, az - nz, 0).setColor(r, g, b, a);
            vc.addVertex(pose, ax + nx, az + nz, 0).setColor(r, g, b, a);
            vc.addVertex(pose, bx + nx, bz + nz, 0).setColor(r, g, b, a);
            vc.addVertex(pose, bx - nx, bz - nz, 0).setColor(r, g, b, a);
        }
    }

    /** Axis-aligned quad, same vertex order as Xaero's MapRenderHelper.fillIntoExistingBuffer. */
    static void quad(Matrix4f pose, VertexConsumer vc, float x1, float z1, float x2, float z2, int color, float a) {
        if (x2 <= x1 || z2 <= z1) return;
        float r = ((color >> 16) & 255) / 255f, g = ((color >> 8) & 255) / 255f, b = (color & 255) / 255f;
        vc.addVertex(pose, x1, z2, 0).setColor(r, g, b, a);
        vc.addVertex(pose, x2, z2, 0).setColor(r, g, b, a);
        vc.addVertex(pose, x2, z1, 0).setColor(r, g, b, a);
        vc.addVertex(pose, x1, z1, 0).setColor(r, g, b, a);
    }

    private static boolean isRectangle(ClaimShape s) {
        if (!s.holes().isEmpty() || s.outline().size() != 4) return false;
        for (int[] p : s.outline()) {
            if ((p[0] != s.minX() && p[0] != s.maxX()) || (p[1] != s.minZ() && p[1] != s.maxZ())) return false;
        }
        return true;
    }
}
