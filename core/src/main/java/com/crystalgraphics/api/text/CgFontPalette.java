package com.crystalgraphics.api.text;

import javax.annotation.Nullable;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

/**
 * Which of a colour font's palettes its glyphs draw in, and colours put over it: CSS's {@code font-palette} with an
 * {@code @font-palette-values} rule.
 *
 * <pre>{@code
 * CgTextLayout.of(text, family).palette(CgFontPalette.DARK).build();
 *
 * CgFontPalette brand = CgFontPalette.base(2).override(0, 0xFFE91E63).override(3, 0x80FFFFFF);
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

    private CgFontPalette(int index, int wantedType, int[] overrides) {
        this.index = index;
        this.wantedType = wantedType;
        this.overrides = overrides;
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
        return new CgFontPalette(index, wantedType, pairs);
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
        int from = 2 + count + select(palettes) * each;
        int[] colours = Arrays.copyOfRange(palettes, from, from + each);
        for (int i = 0; i < overrides.length; i += 2) {
            if (overrides[i] >= 0 && overrides[i] < colours.length) colours[overrides[i]] = overrides[i + 1];
        }
        return colours;
    }

    /** Index and ARGB pairs, or null for none. */
    @Nullable
    public int[] overrides() {
        return overrides.length == 0 ? null : overrides.clone();
    }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof CgFontPalette p && index == p.index && wantedType == p.wantedType
                && Arrays.equals(overrides, p.overrides);
    }

    @Override
    public int hashCode() {
        return (index * 31 + wantedType) * 31 + Arrays.hashCode(overrides);
    }

    @Override
    public String toString() {
        return (index < 0 ? wantedType == 1 ? "light" : "dark" : "palette " + index)
                + (overrides.length == 0 ? "" : " +" + overrides.length / 2 + " overrides");
    }
}
