package com.crystalgraphics.api.font;

import java.util.AbstractMap;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * A set of {@link CgFontFamily} instances keyed by {@link CgFontStyle} — the family a
 * bold or italic {@code CgStyleSpan} resolves against, instead of always shaping through
 * whichever single family a plain {@code layout(...)} call was given.
 *
 * <pre>{@code
 * CgFontFamilyGroup fixed = new CgFontFamilyGroup(Map.of(
 *         CgFontStyle.REGULAR, regular,
 *         CgFontStyle.BOLD, bold));
 *
 * // bold and italic built the first time a span asks; null means "this family has no such face"
 * CgFontFamilyGroup lazy = CgFontFamilyGroup.lazy(regular, style -> installedFamily(style));
 * }</pre>
 *
 * <p>A style with no family of its own resolves to {@link CgFontStyle#REGULAR}, and the layout
 * engine synthesises the missing bold or italic (see {@code CgShapedRun#syntheticBold()}).</p>
 *
 * @param byStyle families by style; must contain at least {@link CgFontStyle#REGULAR}. For a
 *                {@link #lazy} group, the styles built so far
 */
public record CgFontFamilyGroup(Map<CgFontStyle, CgFontFamily> byStyle) {

    public CgFontFamilyGroup {
        if (byStyle == null || !byStyle.containsKey(CgFontStyle.REGULAR)) {
            throw new IllegalArgumentException("byStyle must contain at least CgFontStyle.REGULAR");
        }
        byStyle = byStyle instanceof LazyStyles ? byStyle : Map.copyOf(byStyle);
    }

    /** A group with only a regular face — every style resolves to it. */
    public static CgFontFamilyGroup ofRegular(CgFontFamily regular) {
        return new CgFontFamilyGroup(Map.of(CgFontStyle.REGULAR, regular));
    }

    /**
     * {@code regular} now, and each other style from {@code styled} the first time it is resolved,
     * so a bold face is loaded only once something is bold. {@code styled} returns {@code null} for
     * a style the family has no face for; either answer is remembered.
     */
    public static CgFontFamilyGroup lazy(CgFontFamily regular, Function<CgFontStyle, CgFontFamily> styled) {
        if (regular == null || styled == null) {
            throw new IllegalArgumentException("regular and styled must not be null");
        }
        return new CgFontFamilyGroup(new LazyStyles(regular, styled));
    }

    /**
     * Resolves the family for {@code requested}, falling back to
     * {@link CgFontStyle#REGULAR} if no exact match exists.
     */
    public CgFontFamily resolve(CgFontStyle requested) {
        CgFontFamily exact = byStyle.get(requested);
        return exact != null ? exact : byStyle.get(CgFontStyle.REGULAR);
    }

    /** CSS's weight from which a family with only regular and bold faces draws the bold one. */
    public static final float BOLD_THRESHOLD = 600f;

    /** Chromium's fake italic: the skew a synthetic {@code italic} leans by, about 14 degrees. */
    public static final float SYNTHETIC_ITALIC_SKEW = 0.25f;

    /**
     * The family for a CSS weight and style, and what the layout engine must synthesise because the face cannot do it:
     * Blink's rules. A weight of {@link #BOLD_THRESHOLD} or more takes the bold face, else the regular; {@code italic}
     * the italic face. A variable face gets {@code wght} set to the weight and {@code slnt} to the slant (OpenType's
     * slant is CSS's angle negated), each clamped to its range, so its weight changes smoothly.
     *
     * <pre>{@code
     * CgFontFamilyGroup.Resolved r = group.resolve(550f, false, 0f);     // a variable face at 550; a static one, regular
     * CgFontFamilyGroup.Resolved leaning = group.resolve(400f, false, 20f); // oblique 20deg: slnt, or a 20-degree shear
     * }</pre>
     *
     * <ul>
     *   <li>Synthetic bold: a weight of 600 or more on a face that is not bold and has no weights above normal.</li>
     *   <li>Synthetic slant: {@code italic} on a face with no italic, no {@code ital} and no rightward {@code slnt}
     *       leans by {@link #SYNTHETIC_ITALIC_SKEW}; an {@code oblique} angle with no {@code slnt} to give it leans by
     *       that angle's tangent, at any angle.</li>
     *   <li>The weight is rounded to a whole number: each value is a face of its own on a variable font.</li>
     * </ul>
     *
     * @param weight  CSS's {@code font-weight}, 1 to 1000
     * @param italic  {@code font-style: italic}
     * @param oblique {@code font-style: oblique}'s angle in degrees, positive leaning right; ignored when italic
     */
    public Resolved resolve(float weight, boolean italic, float oblique) {
        boolean bold = weight >= BOLD_THRESHOLD;
        CgFontStyle requested = bold ? (italic ? CgFontStyle.BOLD_ITALIC : CgFontStyle.BOLD)
                : (italic ? CgFontStyle.ITALIC : CgFontStyle.REGULAR);
        CgFontFamily family = resolve(requested);
        CgFont primary = family.getPrimaryFont();
        CgFontStyle actual = primary.getStyle();
        CgFontAxisInfo wght = primary.axis("wght"), slnt = primary.axis("slnt"), ital = primary.axis("ital");

        Map<String, Float> axes = new HashMap<>();
        if (wght != null) axes.put("wght", (float) Math.round(weight));
        float skew = 0f;
        if (italic) {
            if (ital != null) axes.put("ital", 1f);
            else if (slnt != null) axes.put("slnt", -14f);
            boolean faceLeans = actual == CgFontStyle.ITALIC || actual == CgFontStyle.BOLD_ITALIC
                    || ital != null || (slnt != null && slnt.getMinValue() < 0f);
            if (!faceLeans) skew = SYNTHETIC_ITALIC_SKEW;
        } else if (oblique != 0f) {
            boolean faceLeans = slnt != null && (oblique > 0f ? slnt.getMinValue() < 0f : slnt.getMaxValue() > 0f);
            if (faceLeans) axes.put("slnt", -oblique);
            else skew = (float) Math.tan(Math.toRadians(Math.max(-90f, Math.min(90f, oblique))));
        }
        boolean faceIsBold = actual == CgFontStyle.BOLD || actual == CgFontStyle.BOLD_ITALIC
                || (wght != null && wght.getMaxValue() > 400f);
        return new Resolved(family.withAxes(axes), bold && !faceIsBold, skew);
    }

    /**
     * What {@link #resolve(float, boolean, float)} found: the family to shape with, and the bold and slant its face does
     * not have, which the layout engine puts on the run.
     *
     * @param syntheticSkew the slant to fake, as a skew (rightward positive); 0 for none
     */
    public record Resolved(CgFontFamily family, boolean syntheticBold, float syntheticSkew) {
    }

    /** Regular up front; every other style built on its first {@code get}, from any thread. */
    private static final class LazyStyles extends AbstractMap<CgFontStyle, CgFontFamily> {

        private final Map<CgFontStyle, CgFontFamily> built = new ConcurrentHashMap<>();
        private final Set<CgFontStyle> absent = ConcurrentHashMap.newKeySet();
        private final Function<CgFontStyle, CgFontFamily> styled;

        LazyStyles(CgFontFamily regular, Function<CgFontStyle, CgFontFamily> styled) {
            this.styled = styled;
            built.put(CgFontStyle.REGULAR, regular);
        }

        @Override
        public CgFontFamily get(Object key) {
            if (!(key instanceof CgFontStyle)) {
                return null;
            }
            CgFontStyle style = (CgFontStyle) key;
            CgFontFamily known = built.get(style);
            if (known != null || absent.contains(style)) {
                return known;
            }
            CgFontFamily family = styled.apply(style);
            if (family == null) {
                absent.add(style);
                return null;
            }
            CgFontFamily raced = built.putIfAbsent(style, family);
            return raced != null ? raced : family;
        }

        @Override
        public boolean containsKey(Object key) {
            return get(key) != null;
        }

        @Override
        public Set<Entry<CgFontStyle, CgFontFamily>> entrySet() {
            return Collections.unmodifiableMap(built).entrySet();
        }
    }
}
