package com.crystalgraphics.api.font;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A family's faces, each with the weights and slants it draws, which a styled span's weight and slant are matched
 * against: CSS's font matching, as a browser chooses among a family's installed faces or its {@code @font-face} rules.
 *
 * <pre>{@code
 * CgFontFamilyGroup one = CgFontFamilyGroup.ofRegular(family);                 // one file; a variable one draws its weights
 * CgFontFamilyGroup four = CgFontFamilyGroup.of(Map.of(CgFontStyle.REGULAR, regular, CgFontStyle.BOLD, bold));
 * CgFontFamilyGroup declared = CgFontFamilyGroup.of(List.of(                   // what @font-face rules declare
 *         CgFontFamilyGroup.Face.of(CgFontCapabilities.of(300, 0), light),
 *         CgFontFamilyGroup.Face.lazy(CgFontCapabilities.of(700, 0), () -> loadBold())));
 * CgFontFamilyGroup.Resolved face = declared.resolve(600f, false, 0f);         // the 700 face: CSS looks heavier from 600
 * }</pre>
 *
 * <ul>
 *   <li>A lazy face is loaded the first time it is chosen, from any thread; a {@code null} answer removes it, and the
 *       next best face answers.</li>
 *   <li>What the chosen face cannot draw is synthesised by the layout engine, by Blink's rules
 *       ({@link #resolve(float, boolean, float)}).</li>
 *   <li>At least one face must load: a group whose every face is absent throws when resolved.</li>
 * </ul>
 */
public final class CgFontFamilyGroup {

    /** CSS's weight from which a face lighter than it is drawn with synthetic bold. */
    public static final float BOLD_THRESHOLD = 600f;

    /** Chromium's fake italic: the skew a synthetic {@code italic} leans by, about 14 degrees. */
    public static final float SYNTHETIC_ITALIC_SKEW = 0.25f;

    /**
     * One face: what it can draw, whether it is an italic design, and the family that draws it.
     *
     * @param capabilities its weights and slants; for a variable face, the range its axes are set within
     * @param italic       an italic design, as {@code font-style: italic} declares one: it answers {@code italic}, and
     *                     an {@code oblique} only when the family has no other face. An oblique face, or one file that
     *                     draws both through an {@code ital} axis, is not
     * @param source       the family, built when the face is first chosen; may answer {@code null} for a face that
     *                     turns out not to exist
     */
    public record Face(CgFontCapabilities capabilities, boolean italic, Supplier<CgFontFamily> source) {

        public Face {
            if (capabilities == null || source == null) {
                throw new IllegalArgumentException("capabilities and source must not be null");
            }
        }

        /** A face already loaded, italic when it leans {@link CgFontCapabilities#ITALIC_SLOPE} or more. */
        public static Face of(CgFontCapabilities capabilities, CgFontFamily family) {
            return of(capabilities, capabilities.minSlope() >= CgFontCapabilities.ITALIC_SLOPE, family);
        }

        /** A face already loaded. */
        public static Face of(CgFontCapabilities capabilities, boolean italic, CgFontFamily family) {
            if (family == null) throw new IllegalArgumentException("family must not be null");
            return new Face(capabilities, italic, () -> family);
        }

        /** A face loaded when first chosen, italic when it leans {@link CgFontCapabilities#ITALIC_SLOPE} or more. */
        public static Face lazy(CgFontCapabilities capabilities, Supplier<CgFontFamily> source) {
            return new Face(capabilities, capabilities.minSlope() >= CgFontCapabilities.ITALIC_SLOPE, source);
        }

        /** A face loaded when first chosen. */
        public static Face lazy(CgFontCapabilities capabilities, boolean italic, Supplier<CgFontFamily> source) {
            return new Face(capabilities, italic, source);
        }
    }

    private final List<Face> faces;
    /** Each face's family once loaded, or {@link #MISSING} for one whose source answered null. */
    private final AtomicReferenceArray<Object> loaded;
    private static final Object MISSING = new Object();

    private CgFontSettings settings = CgFontSettings.NONE;
    private Map<String, Float> extraAxes = Map.of();
    private boolean synthesizeWeight = true, synthesizeStyle = true;

    /**
     * These faces shaping with {@code settings}, with {@code axes} set after the weight and slant a span asks for, and
     * faking only the bold and the slant allowed here. The faces and what has loaded are shared with this group.
     *
     * <pre>{@code
     * group.with(settings, Map.of("wdth", 75f), true, false);   // condensed, never a fake italic
     * }</pre>
     */
    public CgFontFamilyGroup with(CgFontSettings settings, Map<String, Float> axes, boolean synthesizeWeight,
                                  boolean synthesizeStyle) {
        CgFontFamilyGroup made = new CgFontFamilyGroup(this);
        made.settings = settings;
        made.extraAxes = Map.copyOf(axes);
        made.synthesizeWeight = synthesizeWeight;
        made.synthesizeStyle = synthesizeStyle;
        return made;
    }

    /**
     * One family for text drawn without spans: the face a weight and a slant choose, carrying what it has to fake.
     *
     * <pre>{@code
     * CgFontFamily bold = group.face(700f, false, 0f);   // a real bold face, or the regular one emboldened
     * }</pre>
     */
    public CgFontFamily face(float weight, boolean italic, float oblique) {
        Resolved face = resolve(weight, italic, oblique);
        if (!face.syntheticBold() && face.syntheticSkew() == 0f) return face.family();
        return face.family().withSettings(face.family().settings().toBuilder()
                .syntheticBold(face.syntheticBold()).syntheticSkew(face.syntheticSkew()).build());
    }

    /** What answers where no face of this group loads, or null. */
    @Nullable
    private Supplier<CgFontFamily> otherwise;

    /**
     * This group, answering with {@code family} where none of its faces loads, as CSS goes on down a font stack.
     * Without one, shaping with such a group throws.
     *
     * <pre>{@code
     * CgFontFamilyGroup declared = CgFontFamilyGroup.of(faces).otherwise(() -> systemFamily);
     * }</pre>
     */
    public CgFontFamilyGroup otherwise(Supplier<CgFontFamily> family) {
        CgFontFamilyGroup made = new CgFontFamilyGroup(this);
        made.settings = settings;
        made.extraAxes = extraAxes;
        made.synthesizeWeight = synthesizeWeight;
        made.synthesizeStyle = synthesizeStyle;
        made.otherwise = family;
        return made;
    }

    private CgFontFamilyGroup(CgFontFamilyGroup from) {
        this.faces = from.faces;
        this.loaded = from.loaded;
        this.otherwise = from.otherwise;
    }

    private CgFontFamilyGroup(List<Face> faces) {
        if (faces == null || faces.isEmpty()) throw new IllegalArgumentException("a group needs at least one face");
        this.faces = List.copyOf(faces);
        this.loaded = new AtomicReferenceArray<>(this.faces.size());
    }

    /** A group of {@code faces}; on a tie between two, the earlier answers. */
    public static CgFontFamilyGroup of(List<Face> faces) {
        return new CgFontFamilyGroup(faces);
    }

    /** One family, which draws what its file can: every weight of a variable one, synthesis for the rest. */
    public static CgFontFamilyGroup ofRegular(CgFontFamily regular) {
        if (regular == null) throw new IllegalArgumentException("regular must not be null");
        return of(List.of(Face.of(CgFontCapabilities.of(regular.getPrimaryFont()), isItalicDesign(regular), regular)));
    }

    /** A family per style, each face drawing what its file says; must hold {@link CgFontStyle#REGULAR}. */
    public static CgFontFamilyGroup of(Map<CgFontStyle, CgFontFamily> byStyle) {
        if (byStyle == null || byStyle.get(CgFontStyle.REGULAR) == null) {
            throw new IllegalArgumentException("byStyle must contain at least CgFontStyle.REGULAR");
        }
        List<Face> faces = new ArrayList<>();
        for (CgFontStyle style : CgFontStyle.values()) {
            CgFontFamily family = byStyle.get(style);
            if (family != null) faces.add(Face.of(faceCapabilities(style, family), isItalicDesign(family), family));
        }
        return of(faces);
    }

    /**
     * {@code regular} now, and each other style from {@code styled} the first time it is chosen, so a bold face is
     * loaded only once something is bold. {@code styled} returns {@code null} for a style the family has no face for.
     */
    public static CgFontFamilyGroup lazy(CgFontFamily regular, Function<CgFontStyle, CgFontFamily> styled) {
        if (regular == null || styled == null) throw new IllegalArgumentException("regular and styled must not be null");
        List<Face> faces = new ArrayList<>();
        faces.add(Face.of(CgFontCapabilities.of(regular.getPrimaryFont()), isItalicDesign(regular), regular));
        for (CgFontStyle style : CgFontStyle.values()) {
            boolean italic = style == CgFontStyle.ITALIC || style == CgFontStyle.BOLD_ITALIC;
            if (style != CgFontStyle.REGULAR) faces.add(Face.lazy(CgFontCapabilities.of(style), italic, () -> styled.apply(style)));
        }
        return of(faces);
    }

    /** Every face, loaded or not, in the order given. */
    public List<Face> faces() {
        return faces;
    }

    /** The families loaded so far, by the style each face's capabilities name. */
    public Map<CgFontStyle, CgFontFamily> loadedByStyle() {
        Map<CgFontStyle, CgFontFamily> out = new EnumMap<>(CgFontStyle.class);
        for (int i = 0; i < faces.size(); i++) {
            Object family = loaded.get(i);
            if (family instanceof CgFontFamily) out.putIfAbsent(styleOf(faces.get(i).capabilities()), (CgFontFamily) family);
        }
        return Collections.unmodifiableMap(out);
    }

    /** The family of the face that best draws {@code style}'s weight and slant, with nothing set on its axes. */
    public CgFontFamily resolve(CgFontStyle style) {
        CgFontCapabilities wanted = CgFontCapabilities.of(style);
        int found = choose(wanted.minWeight(), wanted.minSlope(), false);
        return found < 0 ? otherwise.get() : (CgFontFamily) loaded.get(found);
    }

    /**
     * The family for a CSS weight and style, and what the layout engine must synthesise because its face cannot draw
     * it. The face is chosen by CSS's font matching ({@link CgFontSelection}); a variable one gets {@code wght} set to
     * the weight and {@code slnt} to the slant (OpenType's slant is CSS's angle negated), each within its range.
     *
     * <pre>{@code
     * CgFontFamilyGroup.Resolved r = group.resolve(550f, false, 0f);       // a variable face at 550
     * CgFontFamilyGroup.Resolved leaning = group.resolve(400f, false, 20f); // oblique 20deg: slnt, or a 20-degree shear
     * }</pre>
     *
     * <ul>
     *   <li>Synthetic bold, as Blink: a weight of {@link #BOLD_THRESHOLD} or more on a face whose heaviest weight is
     *       below it.</li>
     *   <li>Synthetic italic, as Blink: {@code italic} on a face that cannot lean {@link CgFontCapabilities#ITALIC_SLOPE}
     *       leans by {@link #SYNTHETIC_ITALIC_SKEW}.</li>
     *   <li>An {@code oblique} angle is exact, unlike Blink: it chooses among the faces that are not italic designs, so
     *       an upright one with no {@code slnt} to give it leans by that angle's tangent, at any angle. An italic face
     *       answers it only when the family has nothing else. Blink takes the italic face from 14 degrees, and fakes
     *       nothing below.</li>
     *   <li>The weight is rounded to a whole number: each value is a face of its own on a variable font.</li>
     * </ul>
     *
     * @param weight  CSS's {@code font-weight}, 1 to 1000
     * @param italic  {@code font-style: italic}
     * @param oblique {@code font-style: oblique}'s angle in degrees, positive leaning right; ignored when italic. A face with no slant of its own is skewed from
     *                14 degrees only; a smaller angle draws it upright
     */
    public Resolved resolve(float weight, boolean italic, float oblique) {
        float slope = italic ? CgFontCapabilities.ITALIC_SLOPE : oblique;
        int index = choose(weight, slope, !italic && oblique != 0f);
        if (index < 0) return new Resolved(otherwise.get().withSettings(settings), false, 0f);
        CgFontCapabilities caps = faces.get(index).capabilities();
        CgFontFamily family = (CgFontFamily) loaded.get(index);
        CgFont primary = family.getPrimaryFont();
        CgFontAxisInfo wght = primary.axis("wght"), slnt = primary.axis("slnt"), ital = primary.axis("ital");

        Map<String, Float> axes = new HashMap<>();
        if (wght != null) axes.put("wght", (float) Math.round(caps.clampWeight(weight)));
        float skew = 0f;
        if (italic) {
            if (ital != null) axes.put("ital", 1f);
            else if (slnt != null) axes.put("slnt", -CgFontCapabilities.ITALIC_SLOPE);
            if (caps.maxSlope() < CgFontCapabilities.ITALIC_SLOPE) skew = SYNTHETIC_ITALIC_SKEW;
        } else if (oblique != 0f) {
            boolean axisLeans = slnt != null && (oblique > 0f ? slnt.getMinValue() < 0f : slnt.getMaxValue() > 0f);
            boolean upright = ital != null || !caps.includesSlope(oblique) && caps.includesSlope(0f);
            if (axisLeans) {
                axes.put("slnt", -oblique);
            } else if (upright && Math.abs(oblique) >= CgFontCapabilities.ITALIC_SLOPE) {
                // Blink fakes no slant under 14 degrees
                skew = (float) Math.tan(Math.toRadians(Math.max(-90f, Math.min(90f, oblique))));
            }
        }
        boolean syntheticBold = weight >= BOLD_THRESHOLD && caps.maxWeight() < BOLD_THRESHOLD;
        CgFontFamily made = family.withAxes(axes).withAxes(extraAxes).withSettings(settings);
        return new Resolved(made, syntheticBold && synthesizeWeight, synthesizeStyle ? skew : 0f);
    }

    /**
     * What {@link #resolve(float, boolean, float)} found: the family to shape with, and the bold and slant its face does
     * not have, which the layout engine puts on the run.
     *
     * @param syntheticSkew the slant to fake, as a skew (rightward positive); 0 for none
     */
    public record Resolved(CgFontFamily family, boolean syntheticBold, float syntheticSkew) {
    }

    /** The index of the best face that loads, loading it if needed; for an oblique, a face that is no italic design. */
    private int choose(float weight, float slope, boolean oblique) {
        if (oblique) {
            int upright = chooseAmong(weight, slope, true);
            if (upright >= 0) return upright;
        }
        int any = chooseAmong(weight, slope, false);
        if (any < 0 && otherwise == null) throw new IllegalStateException("no face of this group loads");
        return any;
    }

    private int chooseAmong(float weight, float slope, boolean skipItalic) {
        List<CgFontCapabilities> candidates = new ArrayList<>(faces.size());
        for (int i = 0; i < faces.size(); i++) {
            boolean out = loaded.get(i) == MISSING || skipItalic && faces.get(i).italic();
            candidates.add(out ? null : faces.get(i).capabilities());
        }
        while (true) {
            int best = CgFontSelection.best(candidates, weight, slope);
            if (best < 0 || load(best) != null) return best;
            candidates.set(best, null);
        }
    }

    private CgFontFamily load(int index) {
        Object known = loaded.get(index);
        if (known == MISSING) return null;
        if (known != null) return (CgFontFamily) known;
        CgFontFamily family = faces.get(index).source().get();
        loaded.compareAndSet(index, null, family != null ? family : MISSING);
        known = loaded.get(index);
        return known == MISSING ? null : (CgFontFamily) known;
    }

    /** A file whose style is italic; one with an {@code ital} axis draws upright too, so it is not. */
    private static boolean isItalicDesign(CgFontFamily family) {
        CgFont font = family.getPrimaryFont();
        CgFontStyle style = font.getStyle();
        return (style == CgFontStyle.ITALIC || style == CgFontStyle.BOLD_ITALIC) && font.axis("ital") == null;
    }

    /** A style's face, with its file's axes when it has them. */
    private static CgFontCapabilities faceCapabilities(CgFontStyle style, CgFontFamily family) {
        CgFontCapabilities file = CgFontCapabilities.of(family.getPrimaryFont());
        CgFontCapabilities named = CgFontCapabilities.of(style);
        return file.minWeight() == file.maxWeight() && file.minSlope() == file.maxSlope() ? named : file;
    }

    private static CgFontStyle styleOf(CgFontCapabilities caps) {
        boolean bold = caps.maxWeight() >= BOLD_THRESHOLD && caps.minWeight() >= BOLD_THRESHOLD;
        boolean italic = caps.minSlope() >= CgFontCapabilities.ITALIC_SLOPE;
        return bold ? (italic ? CgFontStyle.BOLD_ITALIC : CgFontStyle.BOLD) : (italic ? CgFontStyle.ITALIC : CgFontStyle.REGULAR);
    }
}
