package com.crystalgraphics.api.text;

import com.crystalgraphics.api.paint.CgColor;

import javax.annotation.Nullable;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Which of a colour font's palettes its glyphs draw in, and colours put over it: CSS's {@code font-palette} with an
 * {@code @font-palette-values} rule.
 *
 * <pre>{@code
 * CgTextLayout.of(text, family).palette(CgFontPalette.DARK).build();
 *
 * CgFontPalette brand = CgFontPalette.base(2).override(0, 0xFFE91E63).override(3, 0x80FFFFFF);
 * CgFontPalette dusk = CgFontPalette.mix(CgFontPalette.LIGHT, CgFontPalette.DARK, "oklab", 0.3f, 0.7f);
 * }</pre>
 *
 * <ul>
 *   <li>{@link #LIGHT} and {@link #DARK} take the font's first palette it marks for such a background, else its first.</li>
 *   <li>An index past the font's palettes takes the first; an override past a palette's colours does nothing.</li>
 *   <li>A font with no palettes, and pictures stored as images, are unchanged.</li>
 * </ul>
 */
public final class CgFontPalette {

    /** The font's first palette. */
    public static final CgFontPalette NORMAL = new CgFontPalette(0, 0, new int[0]);
    public static final CgFontPalette LIGHT = new CgFontPalette(-1, 1, new int[0]);
    public static final CgFontPalette DARK = new CgFontPalette(-1, 2, new int[0]);

    /** CPAL's palette types. */
    private final int wantedType;
    private final int index;
    /** Colour index and ARGB in turn, by index. */
    private final int[] overrides;
    /** A mix's two palettes, or null. */
    private final CgFontPalette first, second;
    private final String space;
    private final float firstShare, secondShare;

    private CgFontPalette(int index, int wantedType, int[] overrides) {
        this(index, wantedType, overrides, null, null, "", 0f, 0f);
    }

    private CgFontPalette(int index, int wantedType, int[] overrides, CgFontPalette first, CgFontPalette second,
                          String space, float firstShare, float secondShare) {
        this.index = index;
        this.wantedType = wantedType;
        this.overrides = overrides;
        this.first = first;
        this.second = second;
        this.space = space;
        this.firstShare = firstShare;
        this.secondShare = secondShare;
    }

    /**
     * Two palettes mixed colour by colour, as CSS's {@code palette-mix()} and {@code color-mix()} mix.
     *
     * <pre>{@code
     * CgFontPalette.mix(CgFontPalette.LIGHT, CgFontPalette.DARK, "oklab", 0.5f, 0.5f);
     * CgFontPalette.mix(brand, CgFontPalette.NORMAL, "oklch longer hue", 0.25f, 0.75f);
     * }</pre>
     *
     * <ul>
     *   <li>{@code space} is what follows {@code in} in {@code color-mix()}.</li>
     *   <li>Shares are 0 to 1. A sum under 1 fades the result by it, and two zeros make it clear.</li>
     *   <li>{@link #override} on the result replaces colours of the mix.</li>
     * </ul>
     *
     * @throws IllegalArgumentException for a space that can't be mixed in or a share outside 0 to 1
     */
    public static CgFontPalette mix(CgFontPalette first, CgFontPalette second, String space, float firstShare,
                                    float secondShare) {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        if (!(firstShare >= 0 && firstShare <= 1 && secondShare >= 0 && secondShare <= 1)) {
            throw new IllegalArgumentException("a share is 0 to 1: " + firstShare + ", " + secondShare);
        }
        String in = space.trim().toLowerCase(Locale.ROOT);
        CgColor.cssArgb("color-mix(in " + in + ", red, red)"); // refuses a bad space here, not at drawing
        return new CgFontPalette(0, 0, new int[0], first, second, in, firstShare, secondShare);
    }

    public static CgFontPalette base(int index) {
        if (index < 0) throw new IllegalArgumentException("a palette index is not negative: " + index);
        return index == 0 ? NORMAL : new CgFontPalette(index, 0, new int[0]);
    }

    /** This palette with colour {@code colorIndex} replaced. */
    public CgFontPalette override(int colorIndex, int argb) {
        Map<Integer, Integer> all = new TreeMap<>();
        for (int i = 0; i < overrides.length; i += 2) all.put(overrides[i], overrides[i + 1]);
        all.put(colorIndex, argb);
        int[] pairs = new int[all.size() * 2];
        int at = 0;
        for (Map.Entry<Integer, Integer> e : all.entrySet()) {
            pairs[at++] = e.getKey();
            pairs[at++] = e.getValue();
        }
        return new CgFontPalette(index, wantedType, pairs, first, second, space, firstShare, secondShare);
    }

    /**
     * The palette of a font this picks: {@code palettes} is its count, the colours in each, a type per palette and then
     * every palette's ARGB colours, as {@code HBFont.palettes()} answers.
     */
    public int select(int[] palettes) {
        int count = palettes.length < 2 ? 0 : palettes[0];
        if (count == 0) return 0;
        if (index >= 0) return index < count ? index : 0;
        for (int i = 0; i < count; i++) {
            if ((palettes[2 + i] & wantedType) != 0) return i;
        }
        return 0;
    }

    /** The colours of the palette selected, overrides in place; empty for a font with none. */
    public int[] colours(int[] palettes) {
        if (palettes.length < 2 || palettes[0] == 0) return new int[0];
        int count = palettes[0], each = palettes[1];
        int[] colours;
        if (first == null) {
            int from = 2 + count + select(palettes) * each;
            colours = Arrays.copyOfRange(palettes, from, from + each);
        } else {
            colours = first.colours(palettes);
            int[] others = second.colours(palettes);
            for (int i = 0; i < colours.length; i++) colours[i] = mixed(colours[i], others[i]);
        }
        for (int i = 0; i < overrides.length; i += 2) {
            if (overrides[i] >= 0 && overrides[i] < colours.length) colours[overrides[i]] = overrides[i + 1];
        }
        return colours;
    }

    private int mixed(int a, int b) {
        return CgColor.cssArgb("color-mix(in " + space + ", " + css(a) + " " + firstShare * 100 + "%, "
                + css(b) + " " + secondShare * 100 + "%)");
    }

    private static String css(int argb) {
        return String.format(Locale.ROOT, "#%06x%02x", argb & 0xFFFFFF, argb >>> 24);
    }

    /** Index and ARGB pairs, or null for none. A mix's own colours are {@link #colours}. */
    @Nullable
    public int[] overrides() {
        return overrides.length == 0 ? null : overrides.clone();
    }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof CgFontPalette p && index == p.index && wantedType == p.wantedType
                && Arrays.equals(overrides, p.overrides)
                && Objects.equals(first, p.first) && Objects.equals(second, p.second) && space.equals(p.space)
                && firstShare == p.firstShare && secondShare == p.secondShare;
    }

    @Override
    public int hashCode() {
        return Objects.hash(index, wantedType, Arrays.hashCode(overrides), first, second, space, firstShare, secondShare);
    }

    @Override
    public String toString() {
        return (first != null ? "mix(" + first + " " + firstShare + ", " + second + " " + secondShare + " in " + space + ")"
                : index < 0 ? wantedType == 1 ? "light" : "dark" : "palette " + index)
                + (overrides.length == 0 ? "" : " +" + overrides.length / 2 + " overrides");
    }
}
