package com.crystalgraphics.render.ui.effect;

/**
 * A picture's silhouette as a distance field, on the CPU: its alpha made into the same RGBA8 field a glyph's is
 * ({@code CgMsdfGenerator.toTexels}). The edge is where the picture is half covered; inside is above 0.5. The fields
 * that draw are built on the GPU ({@code CgPictureFieldKernels}); this is the exact reference they are checked against
 * ({@code CgPictureFieldKernels.check}), and the shape both take ({@link Size}).
 *
 * <pre>{@code
 * CgAlphaDistanceField f = CgAlphaDistanceField.of(alpha, 256, 256, 128, 16f, true);  // 128 texels across, range 16
 * atlas.allocateMsdf(key, f.texels(), f.width(), f.height(), ...);                    // the picture less f.pad()
 * CgAlphaDistanceField.of(alpha, 16, 16, 64, 48f, false);   // pixel art drawn at 4x: its pixels' square steps kept
 * }</pre>
 *
 * <ul>
 *   <li>{@code alpha} is row-major from the top, one byte a pixel, 0 to 255.</li>
 *   <li>The field is the picture scaled so its long side is {@code texels}, up or down: build it at the size the
 *       picture is drawn on screen and an error under a texel stays under a pixel. {@code range / 2} texels of padding
 *       go on every side, so an effect can reach that far past the edge.</li>
 *   <li>Each texel's coverage is the picture's as drawn: the exact mean of the pixels under it, or for a
 *       {@code smooth} picture drawn larger than its pixels, where its bilinear alpha crosses a half, from the alpha
 *       and its slope at the texel's centre. Enlarged, a one-pixel soft edge is a sharp edge across many texels, as
 *       the picture shows it, rather than a ramp as wide.</li>
 *   <li>A distance is in field texels.</li>
 * </ul>
 *
 * <p>Ported from Photocraft's {@code crates/compose/src/effects/distance.rs} (MIT, © 2026 ArtCraft Team and the
 * PhotoCraft contributors; see THIRD-PARTY.md): Felzenszwalb and Huttenlocher's exact Euclidean distance transform,
 * one dimension at a time ({@code dt1}, {@code edt_nearest}), taken from both sides as one signed field. Where an edge
 * lies inside its texel comes from Stefan Gustavson's antialiased transform ({@code edtaa3func.c}, MIT, © 2009-2012
 * Stefan Gustavson; see THIRD-PARTY.md): {@code edgedf} and {@code computegradient}.</p>
 */
public final class CgAlphaDistanceField {

    private static final float INF = 1e20f;

    private final byte[] texels;
    private final int width, height, pad;
    private final float range;

    private CgAlphaDistanceField(byte[] texels, int width, int height, int pad, float range) {
        this.texels = texels;
        this.width = width;
        this.height = height;
        this.pad = pad;
        this.range = range;
    }

    /**
     * {@code alpha}'s field, its long side {@code texels} across.
     *
     * @param texels the texels the picture's long side becomes
     * @param range  the field's range in texels: the edge is 0.5, and {@code range / 2} texels either side 0 and 1
     * @param smooth whether the picture is sampled bilinearly, as a smooth picture draws; nearest otherwise
     */
    public static CgAlphaDistanceField of(byte[] alpha, int w, int h, int texels, float range, boolean smooth) {
        if (alpha.length < w * h) throw new IllegalArgumentException("alpha is not " + w + "x" + h);
        Size size = Size.of(w, h, texels, range);
        int pad = size.pad(), iw = size.innerWidth(), ih = size.innerHeight(), fw = size.width(), fh = size.height();
        float kx = (float) w / iw, ky = (float) h / ih;
        boolean edge = smooth && kx < 1f && ky < 1f;

        // Coverage per texel, 0 in the padding
        float[] cover = new float[fw * fh];
        for (int ty = 0; ty < ih; ty++) {
            for (int tx = 0; tx < iw; tx++) {
                cover[(ty + pad) * fw + tx + pad] = edge ? halfAlpha(alpha, w, h, (tx + 0.5f) * kx, (ty + 0.5f) * ky, kx, ky)
                        : boxMean(alpha, w, h, tx * kx, ty * ky, (tx + 1) * kx, (ty + 1) * ky);
            }
        }
        float[] signed = signedDistance(cover, fw, fh);
        byte[] out = new byte[fw * fh * 4];
        for (int i = 0; i < signed.length; i++) {
            float v = signed[i] / range + 0.5f;
            byte b = (byte) Math.round((v < 0f ? 0f : v > 1f ? 1f : v) * 255f);
            out[i * 4] = out[i * 4 + 1] = out[i * 4 + 2] = out[i * 4 + 3] = b;
        }
        return new CgAlphaDistanceField(out, fw, fh, pad, range);
    }

    /** {@code alpha} at a pixel, clamped to the picture's edge, 0 to 1. */
    private static float at(byte[] alpha, int w, int h, int x, int y) {
        x = x < 0 ? 0 : Math.min(x, w - 1);
        y = y < 0 ? 0 : Math.min(y, h - 1);
        return (alpha[y * w + x] & 0xFF) / 255f;
    }

    /** The mean of {@code alpha} over a rect in pixels, each pixel weighted by how much of it the rect covers. */
    private static float boxMean(byte[] alpha, int w, int h, float x0, float y0, float x1, float y1) {
        float sum = 0f;
        for (int y = (int) y0; y < Math.min(h, (int) Math.ceil(y1)); y++) {
            float wy = Math.min(y1, y + 1) - Math.max(y0, y);
            for (int x = (int) x0; x < Math.min(w, (int) Math.ceil(x1)); x++) {
                sum += (alpha[y * w + x] & 0xFF) / 255f * wy * (Math.min(x1, x + 1) - Math.max(x0, x));
            }
        }
        return sum / ((x1 - x0) * (y1 - y0));
    }

    /**
     * How much of a texel centred at {@code (px, py)} in pixels, {@code kx} by {@code ky} pixels, lies where the
     * picture's bilinear alpha is over a half: its signed distance to that line in texels, from the alpha and its slope
     * at the centre, plus a half.
     */
    private static float halfAlpha(byte[] alpha, int w, int h, float px, float py, float kx, float ky) {
        float fx = px - 0.5f, fy = py - 0.5f;
        int x0 = (int) Math.floor(fx), y0 = (int) Math.floor(fy);
        float u = fx - x0, v = fy - y0;
        float a00 = at(alpha, w, h, x0, y0), a10 = at(alpha, w, h, x0 + 1, y0);
        float a01 = at(alpha, w, h, x0, y0 + 1), a11 = at(alpha, w, h, x0 + 1, y0 + 1);
        float a = (a00 * (1f - u) + a10 * u) * (1f - v) + (a01 * (1f - u) + a11 * u) * v;
        // The slope per texel: per pixel, times the pixels a texel spans
        float gx = ((a10 - a00) * (1f - v) + (a11 - a01) * v) * kx, gy = ((a01 - a00) * (1f - u) + (a11 - a10) * u) * ky;
        float g = Math.max((float) Math.sqrt(gx * gx + gy * gy), 1e-4f);
        float c = 0.5f + (a - 0.5f) / g;
        return c < 0f ? 0f : c > 1f ? 1f : c;
    }

    /**
     * A field's shape for a {@code w} by {@code h} picture whose long side becomes {@code texels}: what {@link #of}
     * builds, and what a field built on the GPU ({@code CgPictureFieldKernels}) takes.
     *
     * <pre>{@code
     * CgAlphaDistanceField.Size s = CgAlphaDistanceField.Size.of(256, 128, 96, 48f);   // 96 x 48, padded to 144 x 96
     * CgAlphaDistanceField.Size.of(16, 16, 64, 48f);                                   // 16 pixels up to 64 texels
     * }</pre>
     *
     * @param width  texels across, padding included
     * @param height texels down, padding included
     * @param pad    texels of padding on each side
     */
    public record Size(int width, int height, int pad) {

        public static Size of(int w, int h, int texels, float range) {
            if (w <= 0 || h <= 0 || texels <= 0) {
                throw new IllegalArgumentException("a " + w + "x" + h + " picture at " + texels + " texels");
            }
            int iw = w >= h ? texels : Math.max(1, Math.round((float) texels * w / h));
            int ih = h >= w ? texels : Math.max(1, Math.round((float) texels * h / w));
            int pad = (int) Math.ceil(range / 2f);
            return new Size(iw + 2 * pad, ih + 2 * pad, pad);
        }

        /** Texels across the picture itself. */
        public int innerWidth() {
            return width - 2 * pad;
        }

        /** Texels down the picture itself. */
        public int innerHeight() {
            return height - 2 * pad;
        }
    }

    /**
     * The signed distance from each texel's centre to the edge, in texels, positive inside. Each edge texel knows where
     * its edge passes: its normal is the coverage gradient (Gustavson's {@code computegradient}) and its offset from the
     * texel's centre comes from its coverage ({@code edgedf}). A texel's distance is to the nearest edge texel's edge:
     * across it, the distance to its line, exact on any straight edge however it is turned; along it, only what lies
     * past the edge texel's own half texel, so a corner's distance is to the corner. The nearest edge texel is the
     * nearest with any coverage outside and the nearest not fully covered inside.
     */
    static float[] signedDistance(float[] cover, int w, int h) {
        int n = w * h;
        boolean[] any = new boolean[n], notFull = new boolean[n];
        for (int i = 0; i < n; i++) {
            any[i] = cover[i] > INSIDE_EPS;
            notFull[i] = cover[i] < FULL;
        }
        float[] dAny = new float[n], dNotFull = new float[n];
        int[] nearAny = new int[n], nearNotFull = new int[n];
        edtNearest(any, w, h, dAny, nearAny);
        edtNearest(notFull, w, h, dNotFull, nearNotFull);
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            int x = i % w, y = i / w;
            boolean inside = cover[i] > 0.5f;
            int q = inside ? nearNotFull[i] : nearAny[i];
            float d = toEdge(cover, w, h, q, x - q % w, y - q / w, inside);
            out[i] = inside ? d : -d;
        }
        return out;
    }

    /**
     * How far a texel {@code (dx, dy)} from edge texel {@code q} is from the edge passing through {@code q}, on the
     * side {@code inside} says. With no gradient to face (a texel alone, or at the field's border), the coverage
     * offset along the way to {@code q}, as an edge square to it would lie.
     */
    static float toEdge(float[] cover, int w, int h, int q, int dx, int dy, boolean inside) {
        float a = Math.min(1f, cover[q]);
        int x = q % w, y = q / w;
        float gx = 0f, gy = 0f;
        if (x >= 1 && y >= 1 && x < w - 1 && y < h - 1) {
            gx = -cover[q - w - 1] - SQRT2 * cover[q - 1] - cover[q + w - 1]
                    + cover[q - w + 1] + SQRT2 * cover[q + 1] + cover[q + w + 1];
            gy = -cover[q - w - 1] - SQRT2 * cover[q - w] - cover[q - w + 1]
                    + cover[q + w - 1] + SQRT2 * cover[q + w] + cover[q + w + 1];
        }
        float g = (float) Math.sqrt(gx * gx + gy * gy);
        if (g == 0f) {
            float di = (float) Math.sqrt(dx * dx + dy * dy);
            return di + 0.5f - (inside ? 1f - a : a);
        }
        float ux = gx / g, uy = gy / g;   // into the shape: coverage rises
        // Across: q's centre lies -edgeOffset inside its edge, and the texel dx, dy further along the normal
        float across = -edgeOffset(gx, gy, a) + dx * ux + dy * uy;
        float along = Math.max(0f, Math.abs(dy * ux - dx * uy) - 0.5f);
        return (float) Math.sqrt(across * across + along * along);
    }

    private static final float SQRT2 = 1.4142136f;

    /**
     * Where a straight edge lies in a texel it covers {@code a} of, facing {@code (gx, gy)}: its distance from the
     * texel's centre, positive away from the covered side. Gustavson's {@code edgedf}: linear for an edge along an
     * axis, the corner's square root for a diagonal one.
     */
    static float edgeOffset(float gx, float gy, float a) {
        if (gx == 0f || gy == 0f) return 0.5f - a;
        float length = (float) Math.sqrt(gx * gx + gy * gy);
        gx = Math.abs(gx / length);
        gy = Math.abs(gy / length);
        if (gx < gy) {
            float t = gx;
            gx = gy;
            gy = t;
        }
        float a1 = 0.5f * gy / gx;
        if (a < a1) return 0.5f * (gx + gy) - (float) Math.sqrt(2f * gx * gy * a);
        if (a < 1f - a1) return (0.5f - a) * gx;
        return -0.5f * (gx + gy) + (float) Math.sqrt(2f * gx * gy * (1f - a));
    }

    /** Coverage above which a texel belongs to the shape: half an 8-bit step, as Photocraft's {@code INSIDE_EPS}. */
    private static final float INSIDE_EPS = 0.5f / 255f;
    /** Coverage that counts as full: a drawn shape lands a few 8-bit steps under 255 inside. */
    private static final float FULL = 1f - 8f / 255f;

    /** Exact Euclidean distance from every texel to the nearest one where {@code seed} is true (0 on those). */
    static float[] edt(boolean[] seed, int w, int h) {
        float[] d = new float[w * h];
        edtNearest(seed, w, h, d, new int[w * h]);
        return d;
    }

    /**
     * {@link #edt} into {@code out}, and the index of each texel's nearest seed into {@code nearest}: columns, then
     * rows, each the one-dimensional transform (Photocraft's {@code edt_nearest}).
     */
    static void edtNearest(boolean[] seed, int w, int h, float[] out, int[] nearest) {
        int n = Math.max(w, h);
        float[] f = new float[n], d = new float[n], z = new float[n + 1];
        int[] v = new int[n], near = new int[n];
        float[] columns = new float[w * h];
        int[] columnNear = new int[w * h];
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) f[y] = seed[y * w + x] ? 0f : INF;
            dt1(f, h, d, v, z, near);
            for (int y = 0; y < h; y++) {
                columns[y * w + x] = d[y];
                columnNear[y * w + x] = near[y];
            }
        }
        for (int y = 0; y < h; y++) {
            System.arraycopy(columns, y * w, f, 0, w);
            dt1(f, w, d, v, z, near);
            for (int x = 0; x < w; x++) {
                out[y * w + x] = (float) Math.sqrt(d[x]);
                int px = near[x];
                nearest[y * w + x] = columnNear[y * w + px] * w + px;
            }
        }
    }

    /** The squared distance transform of {@code f[0, n)} into {@code out}: the lower envelope of parabolas. */
    private static void dt1(float[] f, int n, float[] out, int[] v, float[] z, int[] near) {
        int k = 0;
        v[0] = 0;
        z[0] = Float.NEGATIVE_INFINITY;
        z[1] = Float.POSITIVE_INFINITY;
        for (int q = 1; q < n; q++) {
            while (true) {
                int p = v[k];
                float s = ((f[q] + (float) q * q) - (f[p] + (float) p * p)) / (2f * q - 2f * p);
                if (s <= z[k] && k > 0) {
                    k--;
                    continue;
                }
                if (s <= z[k]) {
                    v[0] = q;
                    z[0] = Float.NEGATIVE_INFINITY;
                    z[1] = Float.POSITIVE_INFINITY;
                    break;
                }
                k++;
                v[k] = q;
                z[k] = s;
                z[k + 1] = Float.POSITIVE_INFINITY;
                break;
            }
        }
        k = 0;
        for (int q = 0; q < n; q++) {
            while (z[k + 1] < q) k++;
            int p = v[k];
            float dq = q - p;
            out[q] = dq * dq + f[p];
            near[q] = p;
        }
    }

    /** The field as RGBA8, row-major from the top: every channel the same distance. */
    public byte[] texels() {
        return texels;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    /** Texels of padding on each side: the picture spans {@code [pad, width - pad)} by {@code [pad, height - pad)}. */
    public int pad() {
        return pad;
    }

    /** The range in texels: what a glyph's {@code pxRange} is. */
    public float range() {
        return range;
    }
}
