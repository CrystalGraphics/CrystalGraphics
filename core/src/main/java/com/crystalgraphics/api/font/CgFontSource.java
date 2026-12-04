package com.crystalgraphics.api.font;

import com.crystalgraphics.text.font.CodePointCoverage;
import lombok.Getter;
import lombok.ToString;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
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
    private final IntFunction<CgFont> loader;
    /** Axis values a deferred face takes when it loads. */
    @Getter(lombok.AccessLevel.NONE)
    private final Map<String, Float> axes;

    public CgFontSource(CgFont font) {
        this(font, font != null ? font.getLogicalName() : null);
    }

    public CgFontSource(CgFont font, String sourceLabel) {
        this(font, sourceLabel, null);
    }

    private CgFontSource(CgFont font, String sourceLabel, @Nullable CodePointCoverage range) {
        if (font == null || font.isDisposed()) {
            throw new IllegalArgumentException("font must not be null or disposed");
        }
        if (!font.isSizeBound()) {
            throw new IllegalArgumentException("font source requires a size-bound font; call atSize(int) first");
        }
        this.font = font;
        this.key = font.getKey();
        this.metrics = font.getMetrics();
        this.sourceLabel = sourceLabel != null ? sourceLabel : font.getLogicalName();
        this.range = range;
        this.loader = null;
        this.axes = Map.of();
        this.coverageProbe = value -> (range == null || range.contains(value)) && font.canDisplayCodePoint(value);
    }

    private CgFontSource(CodePointCoverage range, String sourceLabel, IntFunction<CgFont> loader,
                         Map<String, Float> axes) {
        this.font = null;
        this.key = null;
        this.metrics = null;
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
        this.sourceLabel = sourceLabel != null ? sourceLabel : key.getFontPath();
        this.coverageProbe = coverageProbe;
        this.range = null;
        this.loader = null;
        this.axes = Map.of();
    }

    /** A face loaded the first time a code point in {@code range} is asked for, at the family's size. */
    public static CgFontSource deferred(CodePointCoverage range, String sourceLabel, IntFunction<CgFont> loader) {
        if (range == null || loader == null) throw new IllegalArgumentException("range and loader must not be null");
        return new CgFontSource(range, sourceLabel, loader, Map.of());
    }

    /** This loaded face for the code points of {@code range} only; itself for a null range. */
    public CgFontSource limitedTo(@Nullable CodePointCoverage range) {
        return range == null ? this : new CgFontSource(requireFont(), sourceLabel, range);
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

    /** False for a deferred face: its family asks it. */
    public boolean canDisplayCodePoint(int codePoint) {
        if (codePoint < 0 || codePoint > Character.MAX_CODE_POINT) {
            return false;
        }
        return coverageProbe.test(codePoint);
    }

    /** A deferred face's font at {@code targetPx} as a source of its own; null while its loader has none. */
    @Nullable
    CgFontSource load(int targetPx) {
        CgFont loaded = loader.apply(targetPx);
        if (loaded == null || loaded.isDisposed()) return null;
        return new CgFontSource(varied(loaded, axes), sourceLabel, range);
    }

    /** This face with {@code values} set on whichever axes it has; itself when it has none of them. */
    CgFontSource withAxes(Map<String, Float> values) {
        if (isDeferred()) {
            Map<String, Float> merged = new LinkedHashMap<>(axes);
            merged.putAll(values);
            return merged.equals(axes) ? this : new CgFontSource(range, sourceLabel, loader, Map.copyOf(merged));
        }
        CgFont instance = varied(requireFont(), values);
        return instance == font ? this : new CgFontSource(instance, sourceLabel, range);
    }

    /** This face at {@code targetPx}; a deferred one takes its size when it loads. */
    CgFontSource atSize(int targetPx) {
        return isDeferred() ? this : new CgFontSource(requireFont().atSize(targetPx), sourceLabel, range);
    }

    private static CgFont varied(CgFont font, Map<String, Float> values) {
        if (values.isEmpty()) return font;
        Map<String, CgFontVariation> merged = new LinkedHashMap<>();
        for (CgFontVariation each : font.getVariations()) merged.put(each.getTag(), each);
        boolean any = false;
        for (Map.Entry<String, Float> entry : values.entrySet()) {
            CgFontAxisInfo axis = font.axis(entry.getKey());
            if (axis == null) continue;
            float value = Math.max(axis.getMinValue(), Math.min(axis.getMaxValue(), entry.getValue()));
            merged.put(entry.getKey(), new CgFontVariation(entry.getKey(), value));
            any = true;
        }
        if (!any) return font;
        List<CgFontVariation> list = new ArrayList<>(merged.values());
        return font.withVariations(list);
    }
}
