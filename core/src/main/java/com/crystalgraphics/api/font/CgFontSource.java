package com.crystalgraphics.api.font;

import com.crystalgraphics.api.text.CgFontFeature;
import com.crystalgraphics.text.font.CodePointCoverage;
import lombok.Getter;
import lombok.ToString;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;

/**
 * One face of a family's fallback chain: a font, a font for some code points only, or one loaded when it is first
 * needed. The last two are CSS's {@code unicode-range} faces.
 *
 * <pre>{@code
 * CodePointCoverage cyrillic = new CodePointCoverage.Builder().add(0x400, 0x45F).build();
 * CgFontFamily family = CgFontFamily.ordered(List.of(
 *         CgFontSource.deferred(cyrillic, "Quest cyrillic", px -> loadCyrillic(px)),   // loaded for Cyrillic text only
 *         new CgFontSource(latin).limitedTo(latinRange),
 *         new CgFontSource(fallback)));
 * }</pre>
 *
 * <ul>
 *   <li>A deferred source has no font, key or metrics of its own: it counts for nothing until a character in its range
 *       is asked of the family, and never for a line's height.</li>
 *   <li>Its loader may answer null, for a font still on its way or one that failed; it is asked again the next time.
 *       It is called on whichever thread lays text out.</li>
 *   <li>Tests may give a coverage probe in place of a font; rendering needs a live one.</li>
 * </ul>
 */
@Getter
@ToString
public final class CgFontSource {

    private final CgFont font;
    private final CgFontKey key;
    private final CgFontMetrics metrics;
    private final String sourceLabel;
    private final IntPredicate coverageProbe;
    /** The code points this face is for; null for all of them. */
    @Nullable
    private final CodePointCoverage range;
    @Getter(lombok.AccessLevel.NONE)
    @ToString.Exclude
    @Nullable
    private final Loader loader;
    /** A line's ascent, descent and gap in pixels where the face's declaration replaces the font's own; NaN keeps it. */
    @Getter(lombok.AccessLevel.NONE)
    @ToString.Exclude
    @Nullable
    private final float[] lineOverride;
    /** Ranges a declaration limits axes to, by tag: {@code font-stretch} on the {@code wdth} axis. Empty for none. */
    @Getter(lombok.AccessLevel.NONE)
    @ToString.Exclude
    private final Map<String, float[]> axisLimits;
    /** OpenType features this face is shaped with unless the text says otherwise: {@code @font-face}'s descriptors. */
    @Getter(lombok.AccessLevel.NONE)
    @ToString.Exclude
    private final List<CgFontFeature> defaultFeatures;
    /** Axis values a deferred face takes when it loads. */
    @Getter(lombok.AccessLevel.NONE)
    private final Map<String, Float> axes;

    public CgFontSource(CgFont font) {
        this(font, font != null ? font.getLogicalName() : null);
    }

    public CgFontSource(CgFont font, String sourceLabel) {
        this(font, sourceLabel, null, null, Map.of(), List.of());
    }

    private CgFontSource(CgFont font, String sourceLabel, @Nullable CodePointCoverage range,
                         @Nullable float[] lineOverride, Map<String, float[]> axisLimits,
                         List<CgFontFeature> defaultFeatures) {
        if (font == null || font.isDisposed()) {
            throw new IllegalArgumentException("font must not be null or disposed");
        }
        if (!font.isSizeBound()) {
            throw new IllegalArgumentException("font source requires a size-bound font; call atSize(int) first");
        }
        this.font = font;
        this.key = font.getKey();
        this.lineOverride = lineOverride;
        this.axisLimits = axisLimits;
        this.defaultFeatures = defaultFeatures;
        this.metrics = overridden(font.getMetrics(), lineOverride);
        this.sourceLabel = sourceLabel != null ? sourceLabel : font.getLogicalName();
        this.range = range;
        this.loader = null;
        this.axes = Map.of();
        this.coverageProbe = value -> (range == null || range.contains(value)) && font.canDisplayCodePoint(value);
    }

    private CgFontSource(CodePointCoverage range, String sourceLabel, Loader loader,
                         Map<String, Float> axes) {
        this.font = null;
        this.key = null;
        this.metrics = null;
        this.lineOverride = null;
        this.axisLimits = Map.of();
        this.defaultFeatures = List.of();
        this.sourceLabel = sourceLabel;
        this.range = range;
        this.loader = loader;
        this.axes = axes;
        this.coverageProbe = value -> false;
    }

    /**
     * Package-private synthetic source constructor used by pure-Java tests.
     */
    CgFontSource(CgFontKey key,
                 CgFontMetrics metrics,
                 String sourceLabel,
                 IntPredicate coverageProbe) {
        if (key == null) {
            throw new IllegalArgumentException("key must not be null");
        }
        if (metrics == null) {
            throw new IllegalArgumentException("metrics must not be null");
        }
        if (coverageProbe == null) {
            throw new IllegalArgumentException("coverageProbe must not be null");
        }
        this.font = null;
        this.key = key;
        this.metrics = metrics;
        this.lineOverride = null;
        this.axisLimits = Map.of();
        this.defaultFeatures = List.of();
        this.sourceLabel = sourceLabel != null ? sourceLabel : key.getFontPath();
        this.coverageProbe = coverageProbe;
        this.range = null;
        this.loader = null;
        this.axes = Map.of();
    }

    /** A face loaded the first time a code point in {@code range} is asked for, at the family's size. */
    public static CgFontSource deferred(CodePointCoverage range, String sourceLabel, Loader loader) {
        if (range == null || loader == null) throw new IllegalArgumentException("range and loader must not be null");
        return new CgFontSource(range, sourceLabel, loader, Map.of());
    }

    /** This loaded face for the code points of {@code range} only; itself for a null range. */
    public CgFontSource limitedTo(@Nullable CodePointCoverage range) {
        return range == null ? this : new CgFontSource(requireFont(), sourceLabel, range, lineOverride, axisLimits, defaultFeatures);
    }

    public boolean isDeferred() {
        return loader != null;
    }

    public boolean hasLoadedFont() {
        return font != null && !font.isDisposed();
    }

    public CgFont requireFont() {
        if (!hasLoadedFont()) {
            throw new IllegalStateException("Font source has no live CgFont handle: " + (key != null ? key : sourceLabel));
        }
        return font;
    }

    /**
     * This face with its line's ascent, descent and gap replaced, as CSS's {@code ascent-override},
     * {@code descent-override} and {@code line-gap-override} do: pixels, NaN to keep the font's own. A line is as tall
     * as the three together. Kept by {@link #limitedTo}, {@link #withAxes} and {@link #atSize}, whose pixel values the
     * caller then gives again. A deferred face takes no part in a line's height, so it is itself.
     */
    public CgFontSource withLineMetrics(float ascent, float descent, float lineGap) {
        if (isDeferred() || Float.isNaN(ascent) && Float.isNaN(descent) && Float.isNaN(lineGap)) return this;
        return new CgFontSource(requireFont(), sourceLabel, range, new float[] {ascent, descent, lineGap}, axisLimits, defaultFeatures);
    }

    private static CgFontMetrics overridden(CgFontMetrics own, @Nullable float[] by) {
        if (by == null) return own;
        float ascent = Float.isNaN(by[0]) ? own.getAscender() : by[0];
        float descent = Float.isNaN(by[1]) ? own.getDescender() : by[1];
        float gap = Float.isNaN(by[2]) ? own.getLineGap() : by[2];
        return new CgFontMetrics(ascent, descent, gap, ascent + descent + gap, own.getXHeight(), own.getCapHeight(),
                own.getUnderlineOffset(), own.getUnderlineThickness(), own.getStrikeoutOffset(), own.getStrikeoutThickness());
    }

    /**
     * This face shaped with {@code features} unless the text asks for others: {@code @font-face}'s
     * {@code font-feature-settings} and {@code font-variant}. A deferred face is itself.
     */
    public CgFontSource withDefaultFeatures(List<CgFontFeature> features) {
        if (isDeferred() || features.isEmpty()) return this;
        return new CgFontSource(requireFont(), sourceLabel, range, lineOverride, axisLimits, List.copyOf(features));
    }

    /** The features this face is shaped with before the text's own; none for most. */
    public List<CgFontFeature> defaultFeatures() {
        return defaultFeatures;
    }

    /** This face with {@code values} on the axes it has, as a declaration of the face sets them: the text's own override. */
    public CgFontSource withAxisDefaults(Map<String, Float> values) {
        return withAxes(values);
    }

    /** False for a deferred face: its family asks it. */
    public boolean canDisplayCodePoint(int codePoint) {
        if (codePoint < 0 || codePoint > Character.MAX_CODE_POINT) {
            return false;
        }
        return coverageProbe.test(codePoint);
    }

    /** A deferred face's font at {@code targetPx} as a source of its own; null while its loader has none. */
    @Nullable
    CgFontSource load(float targetPx) {
        CgFont loaded = loader.load(targetPx);
        if (loaded == null || loaded.isDisposed()) return null;
        return new CgFontSource(varied(loaded, axes, Map.of()), sourceLabel, range, null, Map.of(), List.of());
    }

    /** This face with {@code values} set on whichever axes it has; itself when it has none of them. */
    CgFontSource withAxes(Map<String, Float> values) {
        if (isDeferred()) {
            Map<String, Float> merged = new LinkedHashMap<>(axes);
            merged.putAll(values);
            return merged.equals(axes) ? this : new CgFontSource(range, sourceLabel, loader, Map.copyOf(merged));
        }
        CgFont instance = varied(requireFont(), values, axisLimits);
        return instance == font ? this : new CgFontSource(instance, sourceLabel, range, lineOverride, axisLimits, defaultFeatures);
    }

    /** This face at {@code targetPx}; a deferred one takes its size when it loads. */
    CgFontSource atSize(float targetPx) {
        return isDeferred() ? this : new CgFontSource(requireFont().atSize(targetPx), sourceLabel, range, lineOverride, axisLimits, defaultFeatures);
    }

    /**
     * This face with {@code tag}'s axis held to {@code min..max} however it is asked: a {@code @font-face}'s
     * {@code font-stretch} range on {@code wdth}. A face with no such axis, or a deferred one, is itself.
     */
    public CgFontSource withAxisLimit(String tag, float min, float max) {
        if (isDeferred()) return this;
        Map<String, float[]> merged = new LinkedHashMap<>(axisLimits);
        merged.put(tag, new float[] {min, max});
        return new CgFontSource(requireFont(), sourceLabel, range, lineOverride, Map.copyOf(merged), defaultFeatures);
    }

    private static CgFont varied(CgFont font, Map<String, Float> values, Map<String, float[]> limits) {
        // A limited axis is held to its range when nothing asks for it, too: the face's default may lie outside it
        if (!limits.isEmpty() && !values.isEmpty()) {
            Map<String, Float> withLimited = new LinkedHashMap<>(values);
            for (String tag : limits.keySet()) {
                CgFontAxisInfo axis = font.axis(tag);
                if (axis != null) withLimited.putIfAbsent(tag, axis.getDefaultValue());
            }
            values = withLimited;
        }
        if (values.isEmpty()) return font;
        Map<String, CgFontVariation> merged = new LinkedHashMap<>();
        for (CgFontVariation each : font.getVariations()) merged.put(each.getTag(), each);
        boolean any = false;
        for (Map.Entry<String, Float> entry : values.entrySet()) {
            CgFontAxisInfo axis = font.axis(entry.getKey());
            if (axis == null) continue;
            float low = axis.getMinValue(), high = axis.getMaxValue();
            float[] limit = limits.get(entry.getKey());
            if (limit != null) {
                low = Math.max(low, limit[0]);
                high = Math.min(high, limit[1]);
            }
            float value = high < low ? low : Math.max(low, Math.min(high, entry.getValue()));
            merged.put(entry.getKey(), new CgFontVariation(entry.getKey(), value));
            any = true;
        }
        if (!any) return font;
        List<CgFontVariation> list = new ArrayList<>(merged.values());
        return font.withVariations(list);
    }

    /** Makes a {@linkplain #deferred deferred} source's font at a size, which need not be whole; null while there is none. */
    @FunctionalInterface
    public interface Loader {
        CgFont load(float px);
    }
}
