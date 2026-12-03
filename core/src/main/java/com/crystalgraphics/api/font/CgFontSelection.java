package com.crystalgraphics.api.font;

import java.util.List;

/**
 * CSS's font matching: which of a family's faces draws a requested weight and slant. Ported from Blink's
 * {@code FontSelectionAlgorithm} ({@code third_party/blink/renderer/platform/fonts/font_selection_algorithm.cc},
 * Copyright (C) 2017 Apple Inc., BSD-2-Clause; see THIRD-PARTY.md).
 *
 * <pre>{@code
 * int i = CgFontSelection.best(List.of(CgFontCapabilities.of(300, 0), CgFontCapabilities.of(700, 0)), 400, 0);
 * // 0: from 400, CSS looks heavier up to 500, then lighter, then heavier past 500 -- so 300 wins
 * }</pre>
 *
 * <ul>
 *   <li>Slope is compared before weight: an italic face at the wrong weight beats an upright one at the right weight.</li>
 *   <li>Blink compares width first; {@code font-stretch} is not supported here, so every face has the same width.</li>
 * </ul>
 */
public final class CgFontSelection {

    private static final float LOWER_WEIGHT_SEARCH = 400f;
    private static final float UPPER_WEIGHT_SEARCH = 500f;
    private static final float ITALIC_THRESHOLD = CgFontCapabilities.ITALIC_SLOPE;

    private CgFontSelection() {
    }

    /**
     * The index of the face in {@code faces} that best draws {@code weight} and {@code slope}, a null entry skipped; -1
     * when every entry is null. A tie goes to the earlier face.
     */
    public static int best(List<CgFontCapabilities> faces, float weight, float slope) {
        CgFontCapabilities bounds = null;
        for (CgFontCapabilities face : faces) {
            if (face != null) bounds = bounds == null ? face : bounds.union(face);
        }
        int best = -1;
        for (int i = 0; i < faces.size(); i++) {
            CgFontCapabilities face = faces.get(i);
            if (face == null) continue;
            if (best < 0 || isBetter(face, faces.get(best), weight, slope, bounds)) best = i;
        }
        return best;
    }

    private static boolean isBetter(CgFontCapabilities first, CgFontCapabilities second, float weight, float slope,
                                    CgFontCapabilities bounds) {
        float styleFirst = styleDistance(first, slope, bounds);
        float styleSecond = styleDistance(second, slope, bounds);
        if (styleFirst != styleSecond) return styleFirst < styleSecond;
        return weightDistance(first, weight, bounds) < weightDistance(second, weight, bounds);
    }

    /** How far {@code face}'s slants are from {@code slope}, by CSS's order: italic looks for more italic first. */
    static float styleDistance(CgFontCapabilities face, float slope, CgFontCapabilities bounds) {
        if (face.includesSlope(slope)) return 0f;
        if (slope >= ITALIC_THRESHOLD) {
            if (face.minSlope() > slope) return face.minSlope() - slope;
            return Math.max(slope, bounds.maxSlope()) - face.maxSlope();
        }
        if (slope >= 0f) {
            if (face.maxSlope() >= 0f && face.maxSlope() < slope) return slope - face.maxSlope();
            if (face.minSlope() > slope) return face.minSlope();
            return Math.max(slope, bounds.maxSlope()) - face.maxSlope();
        }
        if (slope > -ITALIC_THRESHOLD) {
            if (face.minSlope() > slope && face.minSlope() <= 0f) return face.minSlope() - slope;
            if (face.maxSlope() < slope) return -face.maxSlope();
            return face.minSlope() - Math.min(slope, bounds.minSlope());
        }
        if (face.maxSlope() < slope) return slope - face.maxSlope();
        return face.minSlope() - Math.min(slope, bounds.minSlope());
    }

    /** How far {@code face}'s weights are from {@code weight}, by CSS's order for a weight below, in or above 400-500. */
    static float weightDistance(CgFontCapabilities face, float weight, CgFontCapabilities bounds) {
        if (weight >= face.minWeight() && weight <= face.maxWeight()) return 0f;
        if (weight >= LOWER_WEIGHT_SEARCH && weight <= UPPER_WEIGHT_SEARCH) {
            if (face.minWeight() > weight && face.minWeight() <= UPPER_WEIGHT_SEARCH) return face.minWeight() - weight;
            if (face.maxWeight() < weight) return UPPER_WEIGHT_SEARCH - face.maxWeight();
            return face.minWeight() - Math.min(weight, bounds.minWeight());
        }
        if (weight < LOWER_WEIGHT_SEARCH) {
            if (face.maxWeight() < weight) return weight - face.maxWeight();
            return face.minWeight() - Math.min(weight, bounds.minWeight());
        }
        if (face.minWeight() > weight) return face.minWeight() - weight;
        return Math.max(weight, bounds.maxWeight()) - face.maxWeight();
    }
}
