package com.crystalgraphics.api.paint.effect;

import javax.annotation.Nullable;
import com.crystalgraphics.api.material.CgBlendMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * What a shape is painted as: its fill, strokes, shadows and glows, a stack bottom to top. The shape is anything with a
 * distance field: a glyph, or a picture's silhouette. A text style holds one ({@code CgTextStyle.effect()}); a canvas
 * draws one around a picture ({@code CgCanvas.pictureEffects}). Photoshop's layer style, in Photocraft's effects: each
 * step is named for what it does. A value: built once, kept, shared.
 *
 * <pre>{@code
 * static final CgEffect TITLE = CgEffect.of(
 *         CgEffect.dropShadow("shadow").offset(0f, 2f).blur(2f).paint(0x80000000),
 *         CgEffect.stroke("outline").width(2f).paint(0xFF000000),
 *         CgEffect.fill("fill").paint(0xFFFFFFFF));
 *
 * static final CgEffect GLOWING = CgEffect.of(
 *         CgEffect.outerGlow("glow").blur(5f).spread(2f).paint(0xFF30C0FF).blend(CgBlendMode.ADDITIVE),
 *         CgEffect.fill("picture"),                                        // the shape itself
 *         CgEffect.innerShadow("inner").offset(3f, 3f).blur(2f).paint(0xC0000000));
 *
 * CgEffect more = TITLE.then(CgEffect.of(CgEffect.innerGlow("sheen").blur(1f).paint(0x60FFFFFF)));  // on top
 * }</pre>
 *
 * <p>A material paints any step, and reads the shape's distance field where it draws ({@code CgUiInput.distance},
 * Unreal's Font Signed Distance node). A {@code stencil} step leaves the shape to the material, as Unreal's
 * {@code bMaterialIsStencil}: the quad is filled by the material, whose alpha is the coverage, so it can push the edge
 * in or out, a fill that burns, a stroke that flickers, a glow that throws flames.</p>
 *
 * <pre>{@code
 * CgEffect fire = CgEffect.of(
 *         CgEffect.outerGlow("flames").spread(6f).paint(CgEffectPaint.material(flames)).stencil(true),
 *         CgEffect.fill("fill"));
 * }</pre>
 *
 * <ul>
 *   <li>Lengths are the shape's units: Slate's for text (pixels at the style's size, scaling with it), the picture's
 *       local units for a picture.</li>
 *   <li>A stroke under a fill is the shape grown by its width, the fill covering its inside; over a fill it is the ring
 *       alone, as CSS's stroke painted over its fill.</li>
 *   <li>A glow has no offset; a shadow may. An inner shadow or glow is cast inside the shape, clipped to it.</li>
 *   <li>Every step takes any paint. A glow painted over {@code Space.DISTANCE} grades outward from the shape.</li>
 *   <li>No steps draws one white fill, Slate's default, where text draws it.</li>
 * </ul>
 */
public final class CgEffect {

    /** What a step draws of the shape. */
    public enum Kind {
        /** The shape itself; on a picture, the first is the picture and any other paints its silhouette. */
        FILL,
        /** The shape grown, shrunk or ringed by a width. */
        STROKE,
        /** The shape cast aside by an offset, blurred and spread, under it. */
        DROP_SHADOW,
        /** A shadow cast inside the shape from its edge, clipped to it. */
        INNER_SHADOW,
        /** Light round the shape: a drop shadow with no offset. */
        OUTER_GLOW,
        /** Light inside the shape from its edge: an inner shadow with no offset. */
        INNER_GLOW,
        /** A bevel's lit side ({@link CgBevel}). */
        BEVEL_HIGHLIGHT,
        /** A bevel's side away from the light. */
        BEVEL_SHADOW,
        /**
         * Photoshop's Satin: where two blurred copies of the shape, shifted apart by the offset, differ, inside the
         * shape. Folds of light that follow its outline.
         */
        SATIN;

        /** Whether it is a shadow or a glow: the shape offset, grown and blurred. */
        public boolean isShadow() {
            return this == DROP_SHADOW || this == INNER_SHADOW || this == OUTER_GLOW || this == INNER_GLOW;
        }

        public boolean isBevel() {
            return this == BEVEL_HIGHLIGHT || this == BEVEL_SHADOW;
        }

        /** Whether it is cast inside the shape. */
        public boolean isInner() {
            return this == INNER_SHADOW || this == INNER_GLOW;
        }

        /** As a file writes it: {@code drop_shadow}. */
        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** How a stroke turns a corner: {@code bMiteredCorners}. */
    public enum Join { ROUND, MITRE }

    /** Where a stroke sits on the shape's edge. */
    public enum Align { OUTSIDE, CENTRE, INSIDE }

    /** No steps. */
    public static final CgEffect NONE = new CgEffect(List.of());

    /** The light a new effect has: Photoshop's, from the upper left, 30 degrees up. */
    public static final float LIGHT_ANGLE = 120f, LIGHT_ALTITUDE = 30f;

    private final List<Step> steps;
    private final float reach, fieldReach;
    private final float lightAngle, lightAltitude;

    private CgEffect(List<Step> steps) {
        this(steps, LIGHT_ANGLE, LIGHT_ALTITUDE);
    }

    private CgEffect(List<Step> steps, float lightAngle, float lightAltitude) {
        this.steps = lit(steps, lightAngle, lightAltitude);
        this.reach = reachOf(this.steps);
        this.fieldReach = Math.max(reach, depthOf(this.steps));
        this.lightAngle = lightAngle;
        this.lightAltitude = lightAltitude;
    }

    // Each step that follows the light, offset away from it
    private static List<Step> lit(List<Step> steps, float angle, float altitude) {
        List<Step> out = null;
        double radians = Math.toRadians(angle);
        for (int i = 0; i < steps.size(); i++) {
            Step s = steps.get(i);
            if (s.kind().isBevel() && !s.ownLight() && (s.lightAngle() != angle || s.lightAltitude() != altitude)) {
                if (out == null) out = new ArrayList<>(steps);
                out.set(i, s.litBy(angle, altitude));
                continue;
            }
            if (Float.isNaN(s.distance())) continue;
            float x = (float) (-Math.cos(radians) * s.distance()), y = (float) (Math.sin(radians) * s.distance());
            if (x == s.offsetX() && y == s.offsetY()) continue;
            if (out == null) out = new ArrayList<>(steps);
            out.set(i, s.movedTo(x, y));
        }
        return out == null ? steps : Collections.unmodifiableList(out);
    }

    /**
     * This effect under a light from {@code angle} degrees, counterclockwise from the right, {@code altitude} degrees
     * up: Photoshop's Global Light. Every step given a {@linkplain Step.Builder#distance distance} turns with it.
     *
     * <pre>{@code
     * CgEffect lifted = CgEffect.of(CgEffect.dropShadow("cast").distance(6f).blur(3f), CgEffect.fill("fill"));
     * lifted.light(90f, 30f);     // lit from straight above: the shadow falls straight down
     * }</pre>
     */
    public CgEffect light(float angle, float altitude) {
        if (angle == lightAngle && altitude == lightAltitude) return this;
        return new CgEffect(steps, angle, altitude);
    }

    public float lightAngle() {
        return lightAngle;
    }

    public float lightAltitude() {
        return lightAltitude;
    }

    private static float reachOf(List<Step> steps) {
        float stroke = 0f;
        for (Step l : steps) if (l.kind() == Kind.STROKE) stroke = Math.max(stroke, grows(l));
        float reach = 0f;
        for (Step l : steps) {
            float r = switch (l.kind()) {
                case FILL, INNER_SHADOW, INNER_GLOW -> 0f;   // an inner shadow or glow stays inside the shape
                case BEVEL_HIGHLIGHT, BEVEL_SHADOW -> l.bevel().outward();
                case SATIN -> 0f;
                case STROKE -> grows(l);
                // A Gaussian is drawn to three sigma.
                case DROP_SHADOW, OUTER_GLOW -> Math.max(Math.abs(l.offsetX()), Math.abs(l.offsetY())) + l.spread()
                        + (l.outlined() ? stroke : 0f) + 3f * l.blur();
            };
            reach = Math.max(reach, r);
        }
        return reach;
    }

    // How far inside the edge a step reads the shape's distance
    private static float depthOf(List<Step> steps) {
        float stroke = 0f;
        for (Step l : steps) if (l.kind() == Kind.STROKE) stroke = Math.max(stroke, l.width() - grows(l));
        float depth = 0f;
        for (Step l : steps) {
            float d = switch (l.kind()) {
                case STROKE -> l.width() - grows(l);
                case BEVEL_HIGHLIGHT, BEVEL_SHADOW -> l.bevel().soften() + switch (l.bevel().style()) {
                    case INNER, STROKE -> l.bevel().size();
                    case EMBOSS, PILLOW -> l.bevel().size() / 2f;
                    case OUTER -> 0f;
                };
                case SATIN -> 3f * l.blur();
                case INNER_SHADOW, INNER_GLOW -> l.spread() + (l.outlined() ? stroke : 0f)
                        // A blurred cell finds the edge and blurs for itself; drawn from the field, the blur reads it
                        + (l.needsField() || l.stencil() || readsDistance(l.paint()) ? 3f * l.blur() : 0f);
                case FILL, DROP_SHADOW, OUTER_GLOW -> readsDistance(l.paint()) ? l.spread() : 0f;
            };
            depth = Math.max(depth, d);
        }
        return depth;
    }

    private static boolean readsDistance(CgEffectPaint paint) {
        return paint.kind() == CgEffectPaint.Kind.MATERIAL
                || paint.kind() == CgEffectPaint.Kind.GRADIENT && paint.space() == CgEffectPaint.Space.DISTANCE;
    }

    private static float grows(Step stroke) {
        return switch (stroke.align()) {
            case OUTSIDE -> stroke.width();
            case CENTRE -> stroke.width() / 2f;
            case INSIDE -> 0f;
        };
    }

    /** The steps given, bottom to top. */
    public static CgEffect of(Step.Builder... steps) {
        List<Step> out = new ArrayList<>(steps.length);
        for (Step.Builder s : steps) out.add(s.build());
        return of(out);
    }

    /** The steps given, bottom to top. */
    public static CgEffect of(List<Step> steps) {
        return steps.isEmpty() ? NONE : new CgEffect(Collections.unmodifiableList(new ArrayList<>(steps)));
    }

    /** The shape itself, in its paint. */
    public static Step.Builder fill(String id) {
        return new Step.Builder(id, Kind.FILL);
    }

    /** The shape's edge, {@link Step.Builder#width} wide. */
    public static Step.Builder stroke(String id) {
        return new Step.Builder(id, Kind.STROKE);
    }

    /** The shape cast aside under it: {@link Step.Builder#offset}, blurred and spread. */
    public static Step.Builder dropShadow(String id) {
        return new Step.Builder(id, Kind.DROP_SHADOW);
    }

    /** A shadow cast inside the shape from its edge. */
    public static Step.Builder innerShadow(String id) {
        return new Step.Builder(id, Kind.INNER_SHADOW);
    }

    /** Light round the shape. */
    public static Step.Builder outerGlow(String id) {
        return new Step.Builder(id, Kind.OUTER_GLOW);
    }

    /** Light inside the shape from its edge. */
    public static Step.Builder innerGlow(String id) {
        return new Step.Builder(id, Kind.INNER_GLOW);
    }

    /** This, then {@code over}'s steps on top of it. */
    /**
     * {@code bevel} as the two steps that draw it: a white highlight screened and a black shadow multiplied, each at
     * 75%, Photoshop's defaults. Put it over a fill.
     *
     * <pre>{@code
     * CgEffect raised = CgEffect.of(CgEffect.fill("fill").paint(0xFF3060C0)).then(CgEffect.bevel(CgBevel.inner(5f)));
     * }</pre>
     */
    public static CgEffect bevel(CgBevel bevel) {
        return of(bevelHighlight("bevel-highlight").bevel(bevel).paint(0xFFFFFFFF).opacity(0.75f).blend(CgBlendMode.SCREEN),
                bevelShadow("bevel-shadow").bevel(bevel).paint(0xFF000000).opacity(0.75f).blend(CgBlendMode.MULTIPLY));
    }

    /**
     * Satin: give it an {@linkplain Step.Builder#offset offset} between the two copies, a {@linkplain Step.Builder#blur
     * blur}, a paint and a blend. {@code invert} draws everywhere else instead.
     *
     * <pre>{@code
     * CgEffect.satin("silk").offset(10f, -4f).blur(5f).paint(0xFF000000).opacity(0.5f).blend(CgBlendMode.MULTIPLY);
     * }</pre>
     */
    public static Step.Builder satin(String id) {
        return new Step.Builder(id, Kind.SATIN);
    }

    /** A bevel's lit side with a colour, blend and opacity of its own; give it {@link Step.Builder#bevel}. */
    public static Step.Builder bevelHighlight(String id) {
        return new Step.Builder(id, Kind.BEVEL_HIGHLIGHT);
    }

    /** A bevel's side away from the light. */
    public static Step.Builder bevelShadow(String id) {
        return new Step.Builder(id, Kind.BEVEL_SHADOW);
    }

    public CgEffect then(CgEffect over) {
        if (over.steps.isEmpty()) return this;
        if (steps.isEmpty()) return over;
        List<Step> out = new ArrayList<>(steps);
        out.addAll(over.steps);
        return new CgEffect(Collections.unmodifiableList(out), lightAngle, lightAltitude);
    }

    /** Its steps, bottom to top. */
    public List<Step> steps() {
        return steps;
    }

    /**
     * How far its ink can reach past the shape, on any side, in its units: its widest outward stroke, and its outer
     * shadows' and glows' offset, spread and three of their blur. What a layer holding it grows by, so nothing is cut.
     *
     * <pre>{@code
     * float pad = effect.reach();   // a 3-wide stroke under a 4-sigma glow spread 2: 14
     * }</pre>
     *
     * <ul>
     *   <li>A stencil material may draw past it, up to where its shape's field reaches.</li>
     * </ul>
     */
    public float reach() {
        return reach;
    }

    /**
     * How far from the shape's edge, inward or out, a picture's distance field has to hold true distances for this
     * effect: {@link #reach()}, or more where it works inward, as a wide inner bevel does.
     *
     * <pre>{@code
     * CgPictureField field = CgPictureFields.of(icon, canvas.deviceSize(w, h), canvas.deviceLength(effect.fieldReach()));
     * }</pre>
     */
    public float fieldReach() {
        return fieldReach;
    }

    public boolean isEmpty() {
        return steps.isEmpty();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CgEffect e && lightAngle == e.lightAngle && lightAltitude == e.lightAltitude
                && steps.equals(e.steps);
    }

    @Override
    public int hashCode() {
        return steps.hashCode();
    }

    @Override
    public String toString() {
        return steps.toString();
    }

    /** One step: its kind, its paint, and what its kind takes. */
    public static final class Step {

        private final String id;
        private final Kind kind;
        private final CgEffectPaint paint;
        private final float opacity;
        private final CgBlendMode blend;
        private final float width;
        private final Join join;
        private final Align align;
        private final float offsetX, offsetY;
        private final boolean outlined;
        private final float spread;
        private final float blur;
        private final boolean stencil;
        @Nullable
        private final CgContour contour;
        private final boolean contourSmooth;
        private final float noise;
        private final float distance;
        @Nullable
        private final CgBevel bevel;
        // A bevel's light, the effect's, which the draw shades it by
        private final float lightAngle, lightAltitude;
        private final boolean ownLight;
        private int hash;
        private final boolean invert;
        private final float range, jitter;
        private final boolean precise, fromCentre, knockout;

        /** The share of the falloff the contour and paint span, 1 all of it: Photoshop's Range. */
        public float range() {
            return range;
        }

        /** How far each pixel's place in a distance gradient is scattered, 0 to 1. */
        public float jitter() {
            return jitter;
        }

        /** Whether the falloff is straight from the shape's distance rather than a blur: Photoshop's Precise. */
        public boolean precise() {
            return precise;
        }

        /** Whether an inner glow shines from the middle outward rather than from the edge in. */
        public boolean fromCentre() {
            return fromCentre;
        }

        /** Whether the shape erases the shadow beneath itself, which shows where the shape is see-through. */
        public boolean knockout() {
            return knockout;
        }

        /** Whether it must be drawn from the field: what a blurred cell has no distance or shape for. */
        public boolean needsField() {
            // An inner cell is stored cut by the shape, so what turns nothing into light would fill its quad
            return precise || knockout || kind.isInner() && (fromCentre || contour != null);
        }

        /** Whether a satin is drawn where its copies agree instead. */
        public boolean invert() {
            return invert;
        }

        private Step litBy(float angle, float altitude) {
            Builder b = copy();
            b.lightAngle = angle;
            b.lightAltitude = altitude;
            return new Step(b);
        }

        private Step movedTo(float x, float y) {
            Builder b = copy();
            b.offsetX = x;
            b.offsetY = y;
            return new Step(b);
        }

        private Builder copy() {
            Builder b = new Builder(id, kind);
            b.paint = paint;
            b.opacity = opacity;
            b.blend = blend;
            b.width = width;
            b.join = join;
            b.align = align;
            b.offsetX = offsetX;
            b.offsetY = offsetY;
            b.outlined = outlined;
            b.spread = spread;
            b.blur = blur;
            b.stencil = stencil;
            b.contour = contour;
            b.contourSmooth = contourSmooth;
            b.noise = noise;
            b.distance = distance;
            b.bevel = bevel;
            b.lightAngle = lightAngle;
            b.lightAltitude = lightAltitude;
            b.ownLight = ownLight;
            b.invert = invert;
            b.range = range;
            b.jitter = jitter;
            b.precise = precise;
            b.fromCentre = fromCentre;
            b.knockout = knockout;
            return b;
        }

        private Step(Builder b) {
            this.id = b.id;
            this.kind = b.kind;
            this.paint = b.paint;
            this.opacity = b.opacity;
            this.blend = b.blend;
            this.width = b.width;
            this.join = b.join;
            this.align = b.align;
            this.offsetX = b.offsetX;
            this.offsetY = b.offsetY;
            this.outlined = b.outlined;
            this.spread = b.spread;
            this.blur = b.blur;
            this.stencil = b.stencil;
            this.contour = b.contour;
            this.contourSmooth = b.contourSmooth;
            this.noise = b.noise;
            this.distance = b.distance;
            this.bevel = b.bevel;
            this.lightAngle = b.lightAngle;
            this.lightAltitude = b.lightAltitude;
            this.ownLight = b.ownLight;
            this.invert = b.invert;
            this.range = b.range;
            this.jitter = b.jitter;
            this.precise = b.precise;
            this.fromCentre = b.fromCentre;
            this.knockout = b.knockout;
        }

        public String id() {
            return id;
        }

        public Kind kind() {
            return kind;
        }

        /** Whether it is a shadow or a glow: {@link Kind#isShadow}. */
        public boolean isShadow() {
            return kind.isShadow();
        }

        /** Whether it is cast inside the shape: {@link Kind#isInner}. */
        public boolean inset() {
            return kind.isInner();
        }

        public CgEffectPaint paint() {
            return paint;
        }

        /** 0 to 1, times the paint's alpha. */
        public float opacity() {
            return opacity;
        }

        public CgBlendMode blend() {
            return blend;
        }

        /** A stroke's width. */
        public float width() {
            return width;
        }

        public Join join() {
            return join;
        }

        public Align align() {
            return align;
        }

        /** A shadow's offset, y down; 0 for a glow. */
        public float offsetX() {
            return offsetX;
        }

        public float offsetY() {
            return offsetY;
        }

        /** Whether a shadow or glow casts the stack's first stroke's shape: {@code bApplyOutlineToDropShadows}. */
        public boolean outlined() {
            return outlined;
        }

        /** How far a shadow's or glow's shape grows. */
        public float spread() {
            return spread;
        }

        /** A shadow's or glow's Gaussian sigma; 0 is hard. */
        public float blur() {
            return blur;
        }

        /**
         * Whether its material decides its shape: the quad is filled by the material, whose alpha is the coverage,
         * rather than the material times the step's own coverage (Unreal's {@code bMaterialIsStencil}). The material
         * reads the shape's distance ({@code CgUiInput.distance}) to draw an edge of its own.
         */
        public boolean stencil() {
            return stencil;
        }

        /** What a bevel step raises, or null on any other kind. */
        @Nullable
        public CgBevel bevel() {
            return bevel;
        }

        public float lightAngle() {
            return lightAngle;
        }

        public float lightAltitude() {
            return lightAltitude;
        }

        /** Whether a bevel keeps a light of its own rather than the effect's. */
        public boolean ownLight() {
            return ownLight;
        }

        /** The curve the falloff is reshaped by, or null for as it is. */
        @Nullable
        public CgContour contour() {
            return contour;
        }

        /** Whether the contour's sharp turns are antialiased: Photoshop's Anti-aliased. */
        public boolean contourSmooth() {
            return contourSmooth;
        }

        /** How much speckle breaks up the falloff, 0 to 1. */
        public float noise() {
            return noise;
        }

        /** How far the step is cast away from the effect's light, or NaN where its offset is its own. */
        public float distance() {
            return distance;
        }

        /** As its file writes it: what differs from the defaults, in the declaration's order. */
        public Map<String, Object> toTree() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("kind", kind.id());
            if (!paint.equals(CgEffectPaint.WHITE)) m.put("paint", paint.toTree());
            if (opacity != 1f) m.put("opacity", (double) opacity);
            if (blend != CgBlendMode.ALPHA) m.put("blend", blend.name().toLowerCase(Locale.ROOT));
            if (kind == Kind.STROKE) {
                m.put("width", (double) width);
                if (join != Join.ROUND) m.put("join", join.name().toLowerCase(Locale.ROOT));
                if (align != Align.OUTSIDE) m.put("align", align.name().toLowerCase(Locale.ROOT));
            }
            if (invert) m.put("invert", true);
            if (range != 1f) m.put("range", (double) range);
            if (jitter != 0f) m.put("jitter", (double) jitter);
            if (precise) m.put("precise", true);
            if (fromCentre) m.put("from_centre", true);
            if (knockout) m.put("knockout", true);
            if (kind.isShadow() || kind == Kind.SATIN) {
                if (Float.isNaN(distance) && (offsetX != 0f || offsetY != 0f)) m.put("offset", List.of((double) offsetX, (double) offsetY));
                if (outlined) m.put("outlined", true);
                if (spread != 0f) m.put("spread", (double) spread);
                if (blur != 0f) m.put("blur", (double) blur);
            }
            if (bevel != null) {
                m.put("style", bevel.style().id());
                if (!bevel.smooth()) m.put("chisel", true);
                if (bevel.depth() != 1f) m.put("depth", (double) bevel.depth());
                m.put("size", (double) bevel.size());
                if (!bevel.up()) m.put("down", true);
                if (bevel.soften() != 0f) m.put("soften", (double) bevel.soften());
                if (bevel.gloss() != null) m.put("gloss", bevel.gloss().text());
                if (bevel.profile() != null) m.put("profile", bevel.profile().text());
            }
            if (ownLight) m.put("light", List.of((double) lightAngle, (double) lightAltitude));
            if (contour != null) {
                m.put("contour", contour.text());
                if (contourSmooth) m.put("anti_aliased", true);
            }
            if (noise != 0f) m.put("noise", (double) noise);
            if (!Float.isNaN(distance)) m.put("distance", (double) distance);
            if (stencil) m.put("stencil", true);
            return m;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Step l && id.equals(l.id) && kind == l.kind && paint.equals(l.paint)
                    && opacity == l.opacity && blend == l.blend && width == l.width && join == l.join
                    && align == l.align && offsetX == l.offsetX && offsetY == l.offsetY && outlined == l.outlined
                    && spread == l.spread && blur == l.blur && stencil == l.stencil && Objects.equals(contour, l.contour)
                    && contourSmooth == l.contourSmooth && noise == l.noise
                    && Float.floatToIntBits(distance) == Float.floatToIntBits(l.distance)
                    && Objects.equals(bevel, l.bevel) && lightAngle == l.lightAngle && lightAltitude == l.lightAltitude
                    && ownLight == l.ownLight && invert == l.invert && range == l.range && jitter == l.jitter
                    && precise == l.precise && fromCentre == l.fromCentre && knockout == l.knockout;
        }

        @Override
        public int hashCode() {
            // Kept, and without Objects.hash, which boxes each number: effects are hashed as styles are rebuilt
            int h = hash;
            if (h == 0) {
                h = Objects.hashCode(id);
                h = 31 * h + kind.hashCode();
                h = 31 * h + Objects.hashCode(paint);
                h = 31 * h + Float.hashCode(opacity);
                h = 31 * h + Objects.hashCode(blend);
                h = 31 * h + Float.hashCode(width);
                h = 31 * h + Objects.hashCode(join);
                h = 31 * h + Objects.hashCode(align);
                h = 31 * h + Float.hashCode(offsetX);
                h = 31 * h + Float.hashCode(offsetY);
                h = 31 * h + Float.hashCode(spread);
                h = 31 * h + Float.hashCode(blur);
                h = 31 * h + Objects.hashCode(contour);
                h = 31 * h + Float.hashCode(noise);
                h = 31 * h + Float.hashCode(distance);
                h = 31 * h + Objects.hashCode(bevel);
                h = 31 * h + Float.hashCode(lightAngle);
                h = 31 * h + Float.hashCode(lightAltitude);
                h = 31 * h + Float.hashCode(range);
                h = 31 * h + Float.hashCode(jitter);
                h = 31 * h + (outlined ? 1 : 0) + (stencil ? 2 : 0) + (contourSmooth ? 4 : 0) + (invert ? 8 : 0)
                        + (precise ? 16 : 0) + (fromCentre ? 32 : 0) + (knockout ? 64 : 0);
                hash = h;
            }
            return h;
        }

        @Override
        public String toString() {
            return kind.id() + " " + id + " " + paint;
        }

        /** Builds a step; every field but its id and kind has Slate's default. */
        public static final class Builder {
            private final String id;
            private final Kind kind;
            private CgEffectPaint paint = CgEffectPaint.WHITE;
            private float opacity = 1f;
            private CgBlendMode blend = CgBlendMode.ALPHA;
            private float width;
            private Join join = Join.ROUND;
            private Align align = Align.OUTSIDE;
            private float offsetX, offsetY;
            private boolean outlined;
            private float spread;
            private float blur;
            private boolean stencil;
            private CgContour contour;
            private boolean contourSmooth;
            private float noise;
            private float distance = Float.NaN;
            private CgBevel bevel;
            private float lightAngle = CgEffect.LIGHT_ANGLE, lightAltitude = CgEffect.LIGHT_ALTITUDE;
            private boolean ownLight;
            private boolean invert;
            private float range = 1f, jitter;
            private boolean precise, fromCentre, knockout;

            private Builder(String id, Kind kind) {
                this.id = Objects.requireNonNull(id, "id");
                this.kind = kind;
            }

            public Builder paint(CgEffectPaint paint) {
                this.paint = Objects.requireNonNull(paint, "paint");
                return this;
            }

            /** A colour paint, {@code 0xAARRGGBB}. */
            public Builder paint(int argb) {
                return paint(CgEffectPaint.colour(argb));
            }

            public Builder opacity(float opacity) {
                this.opacity = opacity;
                return this;
            }

            /**
             * How the step lands on what is beneath it, the steps under it included: {@link CgBlendMode#ALPHA} over (the
             * default), {@code ADDITIVE} added, {@code SCREEN}, or any mode that {@link CgBlendMode#readsBehind reads
             * what is behind}.
             *
             * <pre>{@code
             * CgEffect.stroke("tint").width(3f).paint(0xFFB04080).blend(CgBlendMode.MULTIPLY)
             * }</pre>
             *
             * @throws IllegalArgumentException for a mode that is no way to paint a step, such as a mask
             */
            public Builder blend(CgBlendMode blend) {
                Objects.requireNonNull(blend, "blend");
                if (blend != CgBlendMode.ALPHA && blend != CgBlendMode.ADDITIVE && blend != CgBlendMode.SCREEN
                        && !blend.readsBehind()) {
                    throw new IllegalArgumentException("a step does not blend " + blend);
                }
                this.blend = blend;
                return this;
            }

            /** A stroke's width. */
            public Builder width(float width) {
                this.width = width;
                return this;
            }

            public Builder join(Join join) {
                this.join = Objects.requireNonNull(join, "join");
                return this;
            }

            public Builder align(Align align) {
                this.align = Objects.requireNonNull(align, "align");
                return this;
            }

            /** A shadow's offset, y down. */
            public Builder offset(float x, float y) {
                this.offsetX = x;
                this.offsetY = y;
                return this;
            }

            public Builder outlined(boolean outlined) {
                this.outlined = outlined;
                return this;
            }

            public Builder spread(float spread) {
                this.spread = spread;
                return this;
            }

            public Builder blur(float sigma) {
                this.blur = sigma;
                return this;
            }

            /** Whether its material paint decides its shape ({@link Step#stencil}); a material paint only. */
            /**
             * The curve a shadow's or glow's falloff is painted through: a ring makes a halo, two rings a neon tube.
             * Needs a blur to show, since a sharp edge has no falloff.
             */
            public Builder contour(@Nullable CgContour contour) {
                this.contour = contour == null || contour.equals(CgContour.LINEAR) ? null : contour;
                return this;
            }

            /** Antialiases the contour's sharp turns. */
            public Builder contourSmooth(boolean smooth) {
                this.contourSmooth = smooth;
                return this;
            }

            /** Speckle in a shadow's or glow's falloff, 0 none to 1: Photoshop's Noise, still from frame to frame. */
            public Builder noise(float amount) {
                this.noise = amount;
                return this;
            }

            /**
             * Casts a shadow this far away from {@linkplain CgEffect#light the effect's light}, in place of an offset of
             * its own, so every such step turns with the light.
             */
            public Builder distance(float distance) {
                this.distance = distance;
                return this;
            }

            /** What a bevel highlight or shadow step raises. */
            public Builder bevel(CgBevel bevel) {
                this.bevel = bevel;
                return this;
            }

            /** A bevel's own light in place of the effect's: Photoshop's Use Global Light, off. */
            public Builder light(float angle, float altitude) {
                this.lightAngle = angle;
                this.lightAltitude = altitude;
                this.ownLight = true;
                return this;
            }

            /** A satin drawn where its two copies agree: Photoshop's Invert. */
            public Builder invert(boolean invert) {
                this.invert = invert;
                return this;
            }

            /** Photoshop's Range, over 0 to 1: the contour is spent on this much of the falloff, the rest full. */
            public Builder range(float range) {
                this.range = range;
                return this;
            }

            /** Scatters each pixel's place in a distance gradient: sparks and dust out of a smooth glow. */
            public Builder jitter(float jitter) {
                this.jitter = jitter;
                return this;
            }

            /** A straight falloff from the true distance, over twice the blur, keeping corners: Photoshop's Precise. */
            public Builder precise(boolean precise) {
                this.precise = precise;
                return this;
            }

            /** An inner glow lit from the middle. */
            public Builder fromCentre(boolean fromCentre) {
                this.fromCentre = fromCentre;
                return this;
            }

            /** A drop shadow the shape erases beneath itself: Photoshop's Layer Knocks Out Drop Shadow. */
            public Builder knockout(boolean knockout) {
                this.knockout = knockout;
                return this;
            }

            public Builder stencil(boolean stencil) {
                this.stencil = stencil;
                return this;
            }

            // A failed check's prefix, made only for one that fails
            private String at() {
                return kind.id() + " " + id + ": ";
            }

            /**
             * The step.
             *
             * @throws IllegalArgumentException for a field its kind does not take (an offset on a glow), an opacity
             *                                  outside 0 to 1, a negative width or blur, a gradient on a shadow, or a
             *                                  stencil without a material paint
             */
            public Step build() {
                if (!(opacity >= 0f && opacity <= 1f)) {
                    throw new IllegalArgumentException(at() + "opacity " + opacity + " is not 0 to 1");
                }
                if (kind != Kind.STROKE && (width != 0f || join != Join.ROUND || align != Align.OUTSIDE)) {
                    throw new IllegalArgumentException(at() + "width, join and align are a stroke's");
                }
                if (kind == Kind.STROKE && !(width >= 0f)) {
                    throw new IllegalArgumentException(at() + "width " + width + " is negative");
                }
                if (!(range > 0f && range <= 1f)) throw new IllegalArgumentException(at() + "range " + range + " is not over 0 to 1");
                if (!(jitter >= 0f && jitter <= 1f)) throw new IllegalArgumentException(at() + "jitter " + jitter + " is not 0 to 1");
                if (!kind.isShadow() && (range != 1f || jitter != 0f || precise)) {
                    throw new IllegalArgumentException(at() + "range, jitter and precise are a shadow's or glow's");
                }
                if (fromCentre && !kind.isInner()) throw new IllegalArgumentException(at() + "from the centre is an inner one's");
                if (knockout && (!kind.isShadow() || kind.isInner())) {
                    throw new IllegalArgumentException(at() + "knockout is an outer shadow's or glow's");
                }
                if (invert && kind != Kind.SATIN) throw new IllegalArgumentException(at() + "invert is a satin's");
                if (kind == Kind.SATIN && (outlined || spread != 0f)) {
                    throw new IllegalArgumentException(at() + "a satin has no outline or spread");
                }
                if (!kind.isShadow() && kind != Kind.SATIN
                        && (offsetX != 0f || offsetY != 0f || outlined || spread != 0f || blur != 0f)) {
                    throw new IllegalArgumentException(at() + "offset, outlined, spread and blur are a shadow's or glow's");
                }
                if ((kind == Kind.OUTER_GLOW || kind == Kind.INNER_GLOW) && (offsetX != 0f || offsetY != 0f)) {
                    throw new IllegalArgumentException(at() + "a glow has no offset: a shadow does");
                }
                if (!(blur >= 0f)) throw new IllegalArgumentException(at() + "blur " + blur + " is negative");
                if (kind.isBevel() != (bevel != null)) {
                    throw new IllegalArgumentException(at() + (bevel == null ? "a bevel step needs its bevel"
                            : "a bevel is a bevel step's"));
                }
                if (kind == Kind.SATIN && (noise != 0f || !Float.isNaN(distance))) {
                    throw new IllegalArgumentException(at() + "a satin takes no noise and no distance");
                }
                if (!kind.isShadow() && kind != Kind.SATIN && (contour != null || noise != 0f || !Float.isNaN(distance))) {
                    throw new IllegalArgumentException(at() + "contour, noise and distance are a shadow's or glow's");
                }
                if (!(noise >= 0f && noise <= 1f)) throw new IllegalArgumentException(at() + "noise " + noise + " is not 0 to 1");
                if (!Float.isNaN(distance)) {
                    if (kind == Kind.OUTER_GLOW || kind == Kind.INNER_GLOW) {
                        throw new IllegalArgumentException(at() + "a glow is not cast: a shadow is");
                    }
                    if (offsetX != 0f || offsetY != 0f) {
                        throw new IllegalArgumentException(at() + "an offset or a distance from the light, not both");
                    }
                }
                if (stencil && paint.kind() != CgEffectPaint.Kind.MATERIAL) {
                    throw new IllegalArgumentException(at() + "stencil leaves the shape to a material: its paint is "
                            + paint);
                }
                return new Step(this);
            }
        }
    }
}
