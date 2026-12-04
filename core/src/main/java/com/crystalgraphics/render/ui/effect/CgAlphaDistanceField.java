package com.crystalgraphics.render.ui.effect;

/**
 * A picture's silhouette as a distance field, on the CPU: its alpha made into the same RGBA8 field a glyph's is
 * ({@code CgMsdfGenerator.toTexels}). The edge is where the picture is half covered; inside is above 0.5. The fields
 * that draw are built on the GPU ({@code CgPictureFieldKernels}); this is the exact reference they are checked against
 * ({@code CgPictureFieldKernels.check}), and the shape both take ({@link Size}).
 *
 * <pre>{@code
 * CgAlphaDistanceField f = CgAlphaDistanceField.of(alpha, 256, 256, 128, 16f);  // at most 128 texels, a range of 16
 * atlas.allocateMsdf(key, f.texels(), f.width(), f.height(), ...);              // the picture spans f.inner()
 * }</pre>
 *
 * <ul>
 *   <li>{@code alpha} is row-major from the top, one byte a pixel, 0 to 255.</li>
 *   <li>The field is the picture shrunk so its long side is at most {@code maxTexels} (each texel the average of the
 *       pixels it covers), with {@code range / 2} texels of padding on every side, so an effect can reach that far
 *       past the edge.</li>
 *   <li>A distance is in field texels; {@link #scale()} pixels of the picture make one.</li>
 * </ul>
 *
 * <p>Ported from Photocraft's {@code crates/compose/src/effects/distance.rs} (MIT, © 2026 ArtCraft Team and the
 * PhotoCraft contributors; see THIRD-PARTY.md): Felzenszwalb and Huttenlocher's exact Euclidean distance transform,
 * one dimension at a time ({@code dt1}, {@code edt_nearest}), and the outside distance seeded by the nearest texel's
 * coverage ({@code dist_outside}), taken from both sides as one signed field.</p>
 */
public final class CgAlphaDistanceField {

    private static final float INF = 1e20f;

    private final byte[] texels;
    private final int width, height, pad, scale;
    private final float range;

    private CgAlphaDistanceField(byte[] texels, int width, int height, int pad, int scale, float range) {
        this.texels = texels;
        this.width = width;
        this.height = height;
        this.pad = pad;
        this.scale = scale;
        this.range = range;
    }

    /**
     * {@code alpha}'s field.
     *
     * @param maxTexels the most texels the picture's long side becomes
     * @param range     the field's range in texels: the edge is 0.5, and {@code range / 2} texels either side 0 and 1
     */
    public static CgAlphaDistanceField of(byte[] alpha, int w, int h, int maxTexels, float range) {
        if (alpha.length < w * h) throw new IllegalArgumentException("alpha is not " + w + "x" + h);
        Size size = Size.of(w, h, maxTexels, range);
        int scale = size.scale(), pad = size.pad();
        int iw = size.innerWidth(), ih = size.innerHeight();
        int fw = size.width(), fh = size.height();

        // Coverage per texel: the average of the picture's pixels it covers, 0 in the padding
        float[] cover = new float[fw * fh];
        for (int ty = 0; ty < ih; ty++) {
            for (int tx = 0; tx < iw; tx++) {
                int sum = 0, n = 0;
                for (int y = ty * scale; y < Math.min(h, (ty + 1) * scale); y++) {
                    for (int x = tx * scale; x < Math.min(w, (tx + 1) * scale); x++) {
                        sum += alpha[y * w + x] & 0xFF;
                        n++;
                    }
                }
                cover[(ty + pad) * fw + tx + pad] = sum / (255f * Math.max(1, n));
            }
        }
        float[] signed = signedDistance(cover, fw, fh);
        byte[] texels = new byte[fw * fh * 4];
        for (int i = 0; i < signed.length; i++) {
            float v = signed[i] / range + 0.5f;
            byte b = (byte) Math.round((v < 0f ? 0f : v > 1f ? 1f : v) * 255f);
            texels[i * 4] = texels[i * 4 + 1] = texels[i * 4 + 2] = texels[i * 4 + 3] = b;
        }
        return new CgAlphaDistanceField(texels, fw, fh, pad, scale, range);
    }

    /**
     * A field's shape for a {@code w} by {@code h} picture: what {@link #of} builds, and what a field built on the GPU
     * ({@code CgPictureFieldKernels}) takes.
     *
     * <pre>{@code
     * CgAlphaDistanceField.Size s = CgAlphaDistanceField.Size.of(256, 128, 96, 48f);   // scale 3: 86 x 43, padded to 134 x 91
     * }</pre>
     *
     * @param width  texels across, padding included
     * @param height texels down, padding included
     * @param pad    texels of padding on each side
     * @param scale  picture pixels a texel takes, each way
     */
    public record Size(int width, int height, int pad, int scale) {

        public static Size of(int w, int h, int maxTexels, float range) {
            if (w <= 0 || h <= 0 || maxTexels <= 0) {
                throw new IllegalArgumentException("a " + w + "x" + h + " picture at most " + maxTexels + " texels");
            }
            int scale = Math.max(1, (Math.max(w, h) + maxTexels - 1) / maxTexels);
            int pad = (int) Math.ceil(range / 2f);
            return new Size((w + scale - 1) / scale + 2 * pad, (h + scale - 1) / scale + 2 * pad, pad, scale);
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
     * The signed distance from each texel's centre to the edge, in texels, positive inside: Photocraft's
     * {@code dist_outside} from both sides. Outside, the distance to the nearest texel with any coverage less half a
     * texel, plus the coverage that texel lacks, which places the edge inside it; inside, the same on {@code 1 - a}.
     */
    static float[] signedDistance(float[] cover, int w, int h) {
        int n = w * h;
        boolean[] any = new boolean[n], notFull = new boolean[n];
        for (int i = 0; i < n; i++) {
            any[i] = cover[i] > INSIDE_EPS;
            notFull[i] = cover[i] < 1f - INSIDE_EPS;
        }
        float[] dAny = new float[n], dNotFull = new float[n];
        int[] nearAny = new int[n], nearNotFull = new int[n];
        edtNearest(any, w, h, dAny, nearAny);
        edtNearest(notFull, w, h, dNotFull, nearNotFull);
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            if (cover[i] > 0.5f) {
                out[i] = dNotFull[i] - 0.5f + Math.min(1f, cover[nearNotFull[i]]);
            } else {
                out[i] = -(dAny[i] - 0.5f + (1f - Math.min(1f, cover[nearAny[i]])));
            }
        }
        return out;
    }

    /** Coverage above which a texel belongs to the shape: half an 8-bit step, as Photocraft's {@code INSIDE_EPS}. */
    private static final float INSIDE_EPS = 0.5f / 255f;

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

    /** Picture pixels per texel. */
    public int scale() {
        return scale;
    }

    /** The range in texels: what a glyph's {@code pxRange} is. */
    public float range() {
        return range;
    }
}
