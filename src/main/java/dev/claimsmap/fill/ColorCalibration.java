package dev.claimsmap.fill;

import dev.claimsmap.ClaimsMapClient;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Learns how squaremap's colours map to JourneyMap's colours from pixels where both maps have data, and
 * converts squaremap pixels so imported imagery blends in with JourneyMap's own rendering.
 * <p>
 * Colours are handled in a luma/chroma space (Y, Cb = B - Y, Cr = R - Y). Squaremap colours are grouped into
 * "materials" on a coarse Y x Cb x Cr grid (water, foliage, sand, stone ... end up in different cells). For
 * every material:
 * <ul>
 *   <li><b>brightness</b> is converted by quantile mapping: the squaremap brightness distribution of that
 *       material is mapped onto JourneyMap's distribution for the same pixels. This matches both brightness
 *       and contrast per material, without the flattening a least-squares fit causes (the two renderers shade
 *       terrain differently pixel by pixel, so per-pixel correlation is low);</li>
 *   <li><b>colour</b> is shifted so the material's mean chroma matches, with saturation matched globally.</li>
 * </ul>
 * Materials are blended trilinearly so there are no hard edges between them, and sparsely observed materials
 * fall back to the global mapping.
 */
public final class ColorCalibration {
    // Material grid: texture x brightness x Cb x Cr. Texture (local brightness variation) separates e.g. bumpy
    // tree canopy from flat grass, which squaremap draws in similar colours but JourneyMap does not.
    private static final int NT = 3, NY = 4, NC = 8;
    private static final double TEX_CELL = 10; // texture units (luma std over 3x3) per grid cell
    private static final int CLUSTERS = NT * NY * NC * NC;
    private static final int G = CLUSTERS; // index of the global "cluster"
    private static final int H = 256; // histogram buckets
    private static final double CONF_K = 1500; // samples for 50% trust in a material's own mapping
    private static final int MAGIC = 0x434d4334; // "CMC4"
    private static final double MIN_SLOPE = 0.35, MAX_SLOPE = 2.2;

    // Statistics (doubles so local + weighted global stats can be merged).
    private final double[] histS = new double[(CLUSTERS + 1) * H];
    private final double[] histJ = new double[(CLUSTERS + 1) * H];
    private final double[] n = new double[CLUSTERS + 1];
    // per cluster: sum CbS, CrS, CbJ, CrJ ; global also sums of squares for saturation
    private final double[] chroma = new double[(CLUSTERS + 1) * 4];
    private final double[] chromaSq = new double[4];

    // Fitted model.
    private float[] lutY; // [(CLUSTERS+1) * 256] output brightness for input brightness
    private float[] meanCh; // [(CLUSTERS+1) * 4] shrunk means: CbS, CrS, CbJ, CrJ
    private double gainCb = 1, gainCr = 1;
    private boolean fitted;

    public long samples() {
        return (long) n[G];
    }

    // ---------------------------------------------------------------- training

    /**
     * Add one pair of pixels (ARGB) where both maps have real data.
     *
     * @param tex local texture of the squaremap pixel, from {@link #texture}
     */
    public void add(int sq, float tex, int jm) {
        int sr = (sq >> 16) & 255, sg = (sq >> 8) & 255, sb = sq & 255;
        int jr = (jm >> 16) & 255, jg = (jm >> 8) & 255, jb = jm & 255;
        double ys = luma(sr, sg, sb), yj = luma(jr, jg, jb);
        double cbS = sb - ys, crS = sr - ys, cbJ = jb - yj, crJ = jr - yj;
        int c = nearestCluster(tex, ys, cbS, crS);
        int bs = clampByte(ys), bj = clampByte(yj);
        for (int idx : new int[]{c, G}) {
            histS[idx * H + bs]++;
            histJ[idx * H + bj]++;
            n[idx]++;
            chroma[idx * 4] += cbS;
            chroma[idx * 4 + 1] += crS;
            chroma[idx * 4 + 2] += cbJ;
            chroma[idx * 4 + 3] += crJ;
        }
        chromaSq[0] += cbS * cbS;
        chromaSq[1] += crS * crS;
        chromaSq[2] += cbJ * cbJ;
        chromaSq[3] += crJ * crJ;
        fitted = false;
    }

    /** Add another calibration's statistics, scaled by {@code weight}. */
    public void merge(ColorCalibration o, double weight) {
        if (weight <= 0) return;
        for (int i = 0; i < histS.length; i++) {
            histS[i] += o.histS[i] * weight;
            histJ[i] += o.histJ[i] * weight;
        }
        for (int i = 0; i < n.length; i++) n[i] += o.n[i] * weight;
        for (int i = 0; i < chroma.length; i++) chroma[i] += o.chroma[i] * weight;
        for (int i = 0; i < 4; i++) chromaSq[i] += o.chromaSq[i] * weight;
        fitted = false;
    }

    public ColorCalibration copy() {
        ColorCalibration c = new ColorCalibration();
        c.merge(this, 1);
        return c;
    }

    // ---------------------------------------------------------------- fitting

    public void fit() {
        lutY = new float[(CLUSTERS + 1) * H];
        meanCh = new float[(CLUSTERS + 1) * 4];
        fitted = true;

        boolean haveGlobal = n[G] >= 500;
        // Global mapping (identity without data).
        float[] global = haveGlobal ? quantileLut(G) : identityLut();
        System.arraycopy(global, 0, lutY, G * H, H);
        for (int k = 0; k < 4; k++) meanCh[G * 4 + k] = haveGlobal ? (float) (chroma[G * 4 + k] / n[G]) : 0f;
        if (!haveGlobal) {
            // without data: identity chroma (CbJ == CbS)
            meanCh[G * 4 + 2] = meanCh[G * 4];
            meanCh[G * 4 + 3] = meanCh[G * 4 + 1];
        }
        gainCb = gainCr = 1;
        if (haveGlobal) {
            gainCb = clamp(stdRatio(0, 2), 0.6, 1.6);
            gainCr = clamp(stdRatio(1, 3), 0.6, 1.6);
        }

        for (int c = 0; c < CLUSTERS; c++) {
            double conf = n[c] / (n[c] + CONF_K);
            float[] own = n[c] >= 50 ? quantileLut(c) : null;
            for (int y = 0; y < H; y++) {
                double g = global[y];
                lutY[c * H + y] = (float) (own == null ? g : conf * own[y] + (1 - conf) * g);
            }
            for (int k = 0; k < 4; k++) {
                double gm = meanCh[G * 4 + k];
                double m = n[c] > 0 ? chroma[c * 4 + k] / n[c] : gm;
                meanCh[c * 4 + k] = (float) (conf * m + (1 - conf) * gm);
            }
        }
    }

    private double stdRatio(int s, int j) {
        double ms = chroma[G * 4 + s] / n[G], mj = chroma[G * 4 + j] / n[G];
        double vs = chromaSq[s] / n[G] - ms * ms, vj = chromaSq[j] / n[G] - mj * mj;
        return Math.sqrt(Math.max(1, vj) / Math.max(1, vs));
    }

    /** Brightness quantile mapping for one cluster: out(y) = CDF_J^-1(CDF_S(y)), lightly smoothed. */
    private float[] quantileLut(int c) {
        double[] hs = smooth(histS, c * H), hj = smooth(histJ, c * H);
        double ts = 0, tj = 0;
        for (int i = 0; i < H; i++) {
            ts += hs[i];
            tj += hj[i];
        }
        double[] cumJ = new double[H + 1];
        for (int i = 0; i < H; i++) cumJ[i + 1] = cumJ[i] + hj[i] / tj;
        float[] lut = new float[H];
        double cumS = 0;
        int j = 0;
        for (int y = 0; y < H; y++) {
            double q = (cumS + hs[y] / ts * 0.5); // mid-bucket quantile
            cumS += hs[y] / ts;
            while (j < H - 1 && cumJ[j + 1] < q) j++;
            double lo = cumJ[j], hi = cumJ[j + 1];
            double t = hi > lo ? (q - lo) / (hi - lo) : 0.5;
            lut[y] = (float) (j + clamp(t, 0, 1));
        }
        // Limit the slope (contrast gain) so a narrow squaremap brightness range isn't stretched into grain,
        // re-integrating around the material's median brightness so its overall tone is kept.
        int median = 0;
        double acc = 0;
        for (int y = 0; y < H; y++) {
            acc += hs[y] / ts;
            if (acc >= 0.5) {
                median = y;
                break;
            }
        }
        float[] out = new float[H];
        out[median] = lut[median];
        for (int y = median + 1; y < H; y++) out[y] = out[y - 1] + (float) clamp(lut[y] - lut[y - 1], MIN_SLOPE, MAX_SLOPE);
        for (int y = median - 1; y >= 0; y--) out[y] = out[y + 1] - (float) clamp(lut[y + 1] - lut[y], MIN_SLOPE, MAX_SLOPE);
        return out;
    }

    private static double[] smooth(double[] h, int off) {
        double[] out = new double[H];
        for (int i = 0; i < H; i++) {
            double s = 0, w = 0;
            for (int d = -3; d <= 3; d++) {
                int k = i + d;
                if (k < 0 || k >= H) continue;
                double wk = 4 - Math.abs(d);
                s += h[off + k] * wk;
                w += wk;
            }
            out[i] = s / w + 1e-6;
        }
        return out;
    }

    private static float[] identityLut() {
        float[] l = new float[H];
        for (int i = 0; i < H; i++) l[i] = i;
        return l;
    }

    // ---------------------------------------------------------------- applying

    /** Convert a squaremap ARGB pixel (with its local texture) to JourneyMap-like colours (alpha preserved). */
    public int apply(int argb, float tex) {
        if (!fitted) fit();
        int r = (argb >> 16) & 255, g = (argb >> 8) & 255, b = argb & 255;
        double y = luma(r, g, b), cb = b - y, cr = r - y;

        // continuous grid coordinates of the material grid (cell centres at i + 0.5)
        double ft = tex / TEX_CELL - 0.5;
        double fy = y / 256.0 * NY - 0.5, fb = (cb + 128) / 256.0 * NC - 0.5, fr = (cr + 128) / 256.0 * NC - 0.5;
        int t0 = (int) Math.floor(ft), y0 = (int) Math.floor(fy), b0 = (int) Math.floor(fb), r0 = (int) Math.floor(fr);
        double tt = ft - t0, ty = fy - y0, tb = fb - b0, tr = fr - r0;

        double outY = 0, outCb = 0, outCr = 0;
        for (int dt = 0; dt <= 1; dt++) {
            double wt = dt == 0 ? 1 - tt : tt;
            if (wt <= 0) continue;
            int it = clampIdx(t0 + dt, NT);
            for (int dy = 0; dy <= 1; dy++) {
                double wy = dy == 0 ? 1 - ty : ty;
                if (wy <= 0) continue;
                int iy = clampIdx(y0 + dy, NY);
                for (int db = 0; db <= 1; db++) {
                    double wb = db == 0 ? 1 - tb : tb;
                    if (wb <= 0) continue;
                    int ib = clampIdx(b0 + db, NC);
                    for (int dr = 0; dr <= 1; dr++) {
                        double wr = dr == 0 ? 1 - tr : tr;
                        if (wr <= 0) continue;
                        int ir = clampIdx(r0 + dr, NC);
                        double w = wt * wy * wb * wr;
                        int c = ((it * NY + iy) * NC + ib) * NC + ir;
                        outY += w * lookup(c, y);
                        outCb += w * (meanCh[c * 4 + 2] + gainCb * (cb - meanCh[c * 4]));
                        outCr += w * (meanCh[c * 4 + 3] + gainCr * (cr - meanCh[c * 4 + 1]));
                    }
                }
            }
        }
        double R = outY + outCr, B = outY + outCb;
        double Gc = (outY - 0.299 * R - 0.114 * B) / 0.587;
        return (argb & 0xFF000000) | (clampByte(R) << 16) | (clampByte(Gc) << 8) | clampByte(B);
    }

    private double lookup(int c, double y) {
        int i = (int) Math.floor(y);
        if (i >= H - 1) return lutY[c * H + H - 1];
        if (i < 0) return lutY[c * H];
        double t = y - i;
        return lutY[c * H + i] * (1 - t) + lutY[c * H + i + 1] * t;
    }

    // ---------------------------------------------------------------- helpers

    private static int nearestCluster(double tex, double y, double cb, double cr) {
        int it = clampIdx((int) (tex / TEX_CELL), NT);
        int iy = clampIdx((int) (y / 256.0 * NY), NY);
        int ib = clampIdx((int) ((cb + 128) / 256.0 * NC), NC);
        int ir = clampIdx((int) ((cr + 128) / 256.0 * NC), NC);
        return ((it * NY + iy) * NC + ib) * NC + ir;
    }

    /**
     * Local texture of a squaremap image: standard deviation of brightness over each pixel's 3x3 neighbourhood
     * (pixels without data are ignored). Flat terrain (grass, water) ~0-5, tree canopy and rough terrain higher.
     */
    public static float[] texture(int[] px, int size) {
        float[] lum = new float[px.length];
        boolean[] ok = new boolean[px.length];
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            ok[i] = (p >>> 24) > 0 && (p & 0xFFFFFF) != 0;
            lum[i] = (float) luma((p >> 16) & 255, (p >> 8) & 255, p & 255);
        }
        float[] out = new float[px.length];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int i = y * size + x;
                if (!ok[i]) continue;
                double s = 0, ss = 0;
                int c = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= size) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= size) continue;
                        int j = yy * size + xx;
                        if (!ok[j]) continue;
                        s += lum[j];
                        ss += lum[j] * lum[j];
                        c++;
                    }
                }
                out[i] = c > 1 ? (float) Math.sqrt(Math.max(0, ss / c - (s / c) * (s / c))) : 0f;
            }
        }
        return out;
    }

    private static double luma(double r, double g, double b) {
        return 0.299 * r + 0.587 * g + 0.114 * b;
    }

    private static int clampIdx(int i, int n) {
        return Math.max(0, Math.min(n - 1, i));
    }

    private static double clamp(double d, double lo, double hi) {
        return Math.max(lo, Math.min(hi, d));
    }

    private static int clampByte(double d) {
        return (int) Math.max(0, Math.min(255, Math.round(d)));
    }

    // ---------------------------------------------------------------- persistence

    public static ColorCalibration load(String dimension) {
        ColorCalibration cal = new ColorCalibration();
        Path f = FillStore.calibrationFile(dimension);
        if (!Files.exists(f)) return cal;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(f))))) {
            if (in.readInt() != MAGIC) return cal; // older format: start fresh
            for (int k = 0; k < 4; k++) cal.chromaSq[k] = in.readDouble();
            for (int c = 0; c <= CLUSTERS; c++) {
                double cnt = in.readDouble();
                cal.n[c] = cnt;
                if (cnt == 0) continue;
                for (int k = 0; k < 4; k++) cal.chroma[c * 4 + k] = in.readDouble();
                for (int i = 0; i < H; i++) cal.histS[c * H + i] = in.readDouble();
                for (int i = 0; i < H; i++) cal.histJ[c * H + i] = in.readDouble();
            }
        } catch (IOException e) {
            ClaimsMapClient.LOGGER.warn("Failed to read colour calibration {}: {}", f, e.toString());
            return new ColorCalibration();
        }
        return cal;
    }

    public void save(String dimension) {
        Path f = FillStore.calibrationFile(dimension);
        try {
            Files.createDirectories(f.getParent());
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(f))))) {
                out.writeInt(MAGIC);
                for (int k = 0; k < 4; k++) out.writeDouble(chromaSq[k]);
                for (int c = 0; c <= CLUSTERS; c++) {
                    out.writeDouble(n[c]);
                    if (n[c] == 0) continue;
                    for (int k = 0; k < 4; k++) out.writeDouble(chroma[c * 4 + k]);
                    for (int i = 0; i < H; i++) out.writeDouble(histS[c * H + i]);
                    for (int i = 0; i < H; i++) out.writeDouble(histJ[c * H + i]);
                }
            }
        } catch (IOException e) {
            ClaimsMapClient.LOGGER.warn("Failed to save colour calibration {}: {}", f, e.toString());
        }
    }
}
