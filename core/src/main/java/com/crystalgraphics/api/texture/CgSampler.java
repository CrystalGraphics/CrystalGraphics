package com.crystalgraphics.api.texture;

import com.crystalgraphics.platform.rhi.format.CgCompare;

import javax.annotation.Nullable;
import java.util.Objects;

/**
 * How a binding samples its texture, in place of the texture's own filter and wrap: Unreal's shared sampler source.
 * One image loaded once is sampled clamped by one draw and repeated by another, from one upload.
 *
 * <pre>{@code
 * static final CgTexture2D NOISE = CgTextures.of("mymod:textures/fx/noise.png");
 *
 * instance.sampler("_Mask", 0, NOISE, CgSampler.BILINEAR_CLAMP);    // a soft edge, clamped
 * instance.sampler("_Scroll", 1, NOISE, CgSampler.BILINEAR_WRAP);   // the same image, tiled
 * }</pre>
 *
 * <p>Your own, axis by axis, and a shadow map's comparison:</p>
 *
 * <pre>{@code
 * CgSampler strip = CgSampler.builder().filter(CgSampler.Filter.TRILINEAR)
 *         .address(CgSampler.Address.WRAP, CgSampler.Address.CLAMP)   // tiled along u, clamped across v
 *         .anisotropy(8).build();
 * CgSampler shadow = CgSampler.builder().compare(CgCompare.LESS_EQUAL).build();   // a sampler2DShadow's
 * }</pre>
 *
 * <ul>
 *   <li>A binding with no sampler samples as the texture's own does ({@code CgTexture.sampler()}): Unreal's "from the
 *       texture asset".</li>
 *   <li>On a texture with no mips, {@link Filter#BILINEAR} and {@link Filter#TRILINEAR} sample its base level: a
 *       sampler never makes a texture incomplete.</li>
 *   <li>Anisotropy is clamped to what the device has; 1 is none.</li>
 *   <li>A value: two equal samplers are one GL sampler object, made once for the session.</li>
 * </ul>
 */
public final class CgSampler {

    /** How texels are filtered: Unreal's {@code TextureFilter}. */
    public enum Filter {
        /** The nearest texel of the nearest level: pixel art. */
        NEAREST,
        /** Four texels blended, in the nearest level. */
        BILINEAR,
        /**
         * Each texel sharp, blended into the next over one screen pixel: pixel art at any scale, and while it scales.
         * Drawn at its own size or smaller it is {@link #BILINEAR}, so nothing jumps between the two. A canvas box's and
         * its pieces'; anything else samples it as {@link #BILINEAR}.
         */
        CRISP,
        /** Four texels blended in each of the two nearest levels, and the levels blended. */
        TRILINEAR
    }

    /** What a coordinate outside 0 to 1 reads: Unreal's {@code TextureAddress}. */
    public enum Address {
        /** The texture repeats. */
        WRAP,
        /** The edge texel stretches on. */
        CLAMP,
        /** The texture repeats, every other copy flipped. */
        MIRROR,
        /** Transparent black: nothing outside the texture. */
        BORDER
    }

    public static final CgSampler NEAREST_WRAP = builder().filter(Filter.NEAREST).address(Address.WRAP).build();
    public static final CgSampler NEAREST_CLAMP = builder().filter(Filter.NEAREST).address(Address.CLAMP).build();
    public static final CgSampler NEAREST_BORDER = builder().filter(Filter.NEAREST).address(Address.BORDER).build();
    public static final CgSampler NEAREST_MIRROR = builder().filter(Filter.NEAREST).address(Address.MIRROR).build();
    public static final CgSampler BILINEAR_WRAP = builder().filter(Filter.BILINEAR).address(Address.WRAP).build();
    public static final CgSampler BILINEAR_CLAMP = builder().filter(Filter.BILINEAR).address(Address.CLAMP).build();
    public static final CgSampler BILINEAR_BORDER = builder().filter(Filter.BILINEAR).address(Address.BORDER).build();
    public static final CgSampler BILINEAR_MIRROR = builder().filter(Filter.BILINEAR).address(Address.MIRROR).build();
    public static final CgSampler CRISP_WRAP = builder().filter(Filter.CRISP).address(Address.WRAP).build();
    public static final CgSampler CRISP_CLAMP = builder().filter(Filter.CRISP).address(Address.CLAMP).build();
    public static final CgSampler TRILINEAR_WRAP = builder().filter(Filter.TRILINEAR).address(Address.WRAP).build();
    public static final CgSampler TRILINEAR_CLAMP = builder().filter(Filter.TRILINEAR).address(Address.CLAMP).build();
    /** A shadow map's: bilinear, clamped, each texel compared less-or-equal (a {@code sampler2DShadow}). */
    public static final CgSampler SHADOW = builder().filter(Filter.BILINEAR).compare(CgCompare.LESS_EQUAL).build();

    private final Filter filter;
    private final Address u, v, w;
    private final int anisotropy;
    @Nullable
    private final CgCompare compare;

    private CgSampler(Filter filter, Address u, Address v, Address w, int anisotropy, @Nullable CgCompare compare) {
        this.filter = filter;
        this.u = u;
        this.v = v;
        this.w = w;
        this.anisotropy = anisotropy;
        this.compare = compare;
    }

    public static Builder builder() {
        return new Builder();
    }

    public Filter filter() {
        return filter;
    }

    /** What a coordinate outside 0 to 1 reads along u (s). */
    public Address u() {
        return u;
    }

    /** Along v (t). */
    public Address v() {
        return v;
    }

    /** Along w (r): a volume's depth, an array's is never wrapped. */
    public Address w() {
        return w;
    }

    /** The most texels sampled along a slanted footprint: 1 for none, clamped to the device's own most. */
    public int anisotropy() {
        return anisotropy;
    }

    /** A depth texture's comparison, a shadow map's; null for an ordinary sampler. */
    @Nullable
    public CgCompare compare() {
        return compare;
    }

    /** A copy to change: another address, more anisotropy. */
    public Builder derive() {
        return builder().filter(filter).address(u, v, w).anisotropy(anisotropy).compare(compare);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CgSampler)) return false;
        CgSampler s = (CgSampler) o;
        return filter == s.filter && u == s.u && v == s.v && w == s.w && anisotropy == s.anisotropy && compare == s.compare;
    }

    @Override
    public int hashCode() {
        return Objects.hash(filter, u, v, w, anisotropy, compare);
    }

    @Override
    public String toString() {
        return "CgSampler{" + filter + " " + u + "/" + v + "/" + w + (anisotropy > 1 ? " x" + anisotropy : "")
                + (compare != null ? " " + compare : "") + "}";
    }

    /** Builds a {@link CgSampler}: bilinear and clamped on every axis unless set. */
    public static final class Builder {
        private Filter filter = Filter.BILINEAR;
        private Address u = Address.CLAMP, v = Address.CLAMP, w = Address.CLAMP;
        private int anisotropy = 1;
        @Nullable
        private CgCompare compare;

        private Builder() {}

        public Builder filter(Filter filter) {
            this.filter = Objects.requireNonNull(filter, "filter");
            return this;
        }

        /** The same address on every axis. */
        public Builder address(Address all) {
            return address(all, all, all);
        }

        /** Along u and v; w takes v's. */
        public Builder address(Address u, Address v) {
            return address(u, v, v);
        }

        public Builder address(Address u, Address v, Address w) {
            this.u = Objects.requireNonNull(u, "u");
            this.v = Objects.requireNonNull(v, "v");
            this.w = Objects.requireNonNull(w, "w");
            return this;
        }

        /** Up to {@code n} texels along a slanted footprint, 1 to 16; clamped to the device's own most when drawn. */
        public Builder anisotropy(int n) {
            if (n < 1 || n > 16) throw new IllegalArgumentException("anisotropy " + n + ", 1 to 16");
            this.anisotropy = n;
            return this;
        }

        /** Compares against a depth texture's texels, a shadow map's; null for none. */
        public Builder compare(@Nullable CgCompare compare) {
            this.compare = compare;
            return this;
        }

        public CgSampler build() {
            return new CgSampler(filter, u, v, w, anisotropy, compare);
        }
    }
}
