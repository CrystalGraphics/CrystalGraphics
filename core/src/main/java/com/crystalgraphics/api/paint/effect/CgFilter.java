package com.crystalgraphics.api.paint.effect;

import com.crystalgraphics.api.vector.CgCornerRadii;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import javax.annotation.Nullable;

import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.material.CgMaterialDefinition;
import com.crystalgraphics.api.material.CgMaterialInterface;
import com.crystalgraphics.api.material.CgMaterialValues;
import com.crystalgraphics.material.CgMaterialProxy;

/**
 * What a layer's picture goes through before it is composited: CSS's {@code filter}, a chain of blurs, drop shadows,
 * colour adjustments and, past CSS, a material of your own. A value: chained once, kept, shared.
 *
 * <pre>{@code
 * static final CgFilter SOFT = CgFilter.blur(4f);
 * static final CgFilter MUTED = CgFilter.saturate(0.3f).then(CgFilter.brightness(0.8f));
 * static final CgFilter LIFTED = CgFilter.dropShadow(0, 4, 12, 0x80000000);
 * static final CgFilter HALO = CgFilter.dropShadow(0, 0, 6, 6, 4, 0xFFFFD700);        // grown 4, then blurred
 * static final CgFilter SMEAR = CgFilter.blur(0f, 6f);                                  // down only: a motion blur
 * static final CgFilter GLITCH = CgFilter.material(glitch);                              // the picture through a material
 * CgFilter changing = CgFilter.mix(GLITCH, CgFilter.NONE, 0.25f);                        // a quarter of the way out of it
 *
 * try (CgCanvasLayer layer = canvas.layer().filter(MUTED.then(SOFT))) {
 *     ...                                                                                // drawn, then filtered
 * }
 * }</pre>
 *
 * <ul>
 *   <li>Applied in order, each to the result of the one before, as CSS chains its functions.</li>
 *   <li>Blur and shadow lengths are in the units the layer is drawn in, and turn, scale and skew with them.</li>
 *   <li>A blur takes a Gaussian's sigma, CSS's {@code blur()} length. So does the last length of CSS's
 *       {@code drop-shadow()}: that is {@link #dropShadow(float, float, float, float, int)}. The overload with one blur
 *       takes a box shadow's blur radius, two sigma.</li>
 *   <li>Every step's colours are held to 0..1, as CSS holds them. Colour adjustments next to each other fold into one
 *       matrix, one pass, wherever that changes nothing.</li>
 *   <li>A shadow's spread grows its shape before the blur, or shrinks it when negative, as a box shadow's does.</li>
 *   <li>A blur or shadow reaches past the layer's bounds by three sigma and its spread, a material by its shader's
 *       {@code Material { Reach }}; the layer grows to hold it.</li>
 *   <li>A sigma past {@link #MAX_SIGMA} device pixels blurs by that.</li>
 * </ul>
 */
public final class CgFilter {

    /** One step of a chain. */
    public enum Kind {
        /** A Gaussian blur: {@link Op#values()} is sigma across, sigma down. */
        BLUR,
        /**
         * A blurred, offset, coloured copy of the picture's alpha under it: dx, dy, sigma across, sigma down, colour
         * as bits, spread.
         */
        DROP_SHADOW,
        /** A 4x5 colour matrix, row-major, on straight RGBA in 0..1: twenty values. */
        COLOR_MATRIX,
        /** The picture drawn through {@link Op#material()}, its texture parameter taking the picture. */
        MATERIAL,
        /**
         * Fluent's luminosity: toward the picture with a colour's brightness and its own hue, by an amount. r, g, b of
         * the colour (0..1, as written), then the amount. A backdrop's step: not linear, so no layer takes it.
         */
        LUMINOSITY,
        /** The picture through {@link Op#from()} and through {@link Op#to()}, cross-faded {@link Op#values()} of the way. */
        MIX,
        /**
         * The picture's frame bent round the layer's rect's rounded corners: the radii, x then y, top-left, top-right,
         * bottom-right, bottom-left, then the frame's widths, top, right, bottom, left. A layer's step.
         */
        BEND,
        /** A graph of nodes reading the picture and one another: {@link Op#graph()}. */
        GRAPH
    }

    /**
     * A material step's definition, asked for at each draw: one that may still be loading, or is derived and let go
     * when unused. Make it a record, so that equal sources make equal filters.
     *
     * <pre>{@code
     * record Loading(CgAssetRef<CgMaterialDefinition> ref) implements CgFilter.Source {
     *     public CgMaterialDefinition definition() { return ref.loaded(); }
     *     public boolean pending() { return ref.loaded() == null && ref.failure() == null; }
     * }
     * CgFilter filter = CgFilter.material(new Loading(ref));
     * }</pre>
     */
    public interface Source {
        /** What to draw with now, or null while it loads or where it cannot: the step is then left out. */
        @Nullable
        CgMaterialDefinition definition();

        /** Whether a definition is still to come: the canvas is then drawn again. */
        default boolean pending() {
            return false;
        }

        /**
         * Whether its values are its own, changing from one draw to the next as a transition's do: it is then drawn on
         * an instance the canvas keeps, which {@link #write} fills.
         */
        default boolean moves() {
            return false;
        }

        /** Writes this draw's values. The instance is reused: write every value any draw of this material writes. */
        default void write(CgMaterialValues onto) {
        }

        /** How far it reads past the element, in the canvas's units; under 0, what its material says. */
        default float reach() {
            return -1f;
        }
    }

    private record Loaded(CgMaterialDefinition definition) implements Source {
    }

    /**
     * One step: its kind and numbers; for {@link Kind#MATERIAL} the material, or the source asked for one at each
     * draw, and the texture parameter that takes the picture; for {@link Kind#MIX} the two chains it mixes.
     */
    public record Op(Kind kind, float[] values, CgMaterialInterface material, String textureParameter, Source source,
                     CgFilter from, CgFilter to, CgFilterGraph graph) {

        /** A step without a graph. */
        public Op(Kind kind, float[] values, CgMaterialInterface material, String textureParameter, Source source,
                  CgFilter from, CgFilter to) {
            this(kind, values, material, textureParameter, source, from, to, null);
        }

        /** A step of numbers alone. */
        public Op(Kind kind, float[] values) {
            this(kind, values, null, null, null, null, null, null);
        }

        /** How far a material or mix step reads past the element, in the canvas's units. */
        public float reach() {
            if (kind == Kind.MIX) return Math.max(from.reach(), to.reach());
            if (source != null && source.reach() >= 0f) return source.reach();
            CgMaterialInterface drawn = drawn();
            return drawn == null ? 0f : CgMaterialProxy.of(drawn).filterReach();
        }

        /** The material the step draws through now; null for another kind, or while its source has none. */
        @Nullable
        public CgMaterialInterface drawn() {
            if (source == null) return material;
            CgMaterialDefinition definition = source.definition();
            return definition == null ? null : CgMaterial.of(definition);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Op op && kind == op.kind && Arrays.equals(values, op.values)
                    && material == op.material && Objects.equals(textureParameter, op.textureParameter)
                    && Objects.equals(source, op.source) && Objects.equals(from, op.from) && Objects.equals(to, op.to)
                    && Objects.equals(graph, op.graph);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * (31 * kind.hashCode() + Arrays.hashCode(values)) + System.identityHashCode(material))
                    + 31 * Objects.hashCode(source) + 7 * Objects.hashCode(from) + Objects.hashCode(to)
                    + 13 * Objects.hashCode(graph);
        }
    }

    /** The function a step was written as: CSS's, and past CSS a tint, a luminosity, a matrix, a material and a mix. */
    public enum Fn {
        BLUR, DROP_SHADOW, OPACITY, BRIGHTNESS, CONTRAST, SATURATE, GRAYSCALE, SEPIA, INVERT, HUE_ROTATE, TINT,
        LUMINOSITY, MATRIX, MATERIAL, MIX, BEND, GRAPH
    }

    /**
     * One step as written: its function, its arguments as given (a blur's two sigmas, a colour function's amount, a
     * hue's degrees, a drop shadow's offsets, sigmas and spread, a matrix's twenty values), its colour where it has one (a tint,
     * a luminosity, a shadow), and the {@link Op} it runs as. A mix's argument is how far it is.
     */
    public record Step(Fn function, float[] args, int color, Op op) {

        /** Its first argument: the amount, the degrees, a blur's sigma across. */
        public float value() {
            return args.length == 0 ? 0f : args[0];
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Step t && function == t.function && Arrays.equals(args, t.args) && color == t.color
                    && op.equals(t.op);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * function.hashCode() + Arrays.hashCode(args)) + color;
        }
    }

    /** The widest a layer's blur is, device pixels on each axis: Skia's {@code SkBlurImageFilter} limit. */
    public static final float MAX_SIGMA = 532f;

    /** No change: the picture as drawn. */
    public static final CgFilter NONE = new CgFilter(Collections.emptyList());

    private final List<Step> steps;
    /** The steps as they run: colour matrices that meet folded into one, where no clamp between them is lost. */
    private final List<Op> ops;

    private CgFilter(List<Step> steps) {
        this.steps = steps;
        List<Op> folded = new ArrayList<>(steps.size());
        for (Step step : steps) {
            Op op = step.op;
            Op last = folded.isEmpty() ? null : folded.get(folded.size() - 1);
            if (last != null && op.kind == Kind.COLOR_MATRIX && last.kind == Kind.COLOR_MATRIX
                    && staysInRange(last.values)) {
                folded.set(folded.size() - 1, new Op(Kind.COLOR_MATRIX, compose(op.values, last.values)));
            } else {
                folded.add(op);
            }
        }
        this.ops = Collections.unmodifiableList(folded);
    }

    /** {@code steps} as a chain, in order: what an editor rebuilds a filter from. */
    public static CgFilter of(List<Step> steps) {
        return steps.isEmpty() ? NONE : new CgFilter(Collections.unmodifiableList(new ArrayList<>(steps)));
    }

    /** A Gaussian blur of {@code sigma} on both axes. */
    public static CgFilter blur(float sigma) {
        return blur(sigma, sigma);
    }

    /** A Gaussian blur of {@code sigmaX} across and {@code sigmaY} down: one axis at 0 blurs along the other only. */
    public static CgFilter blur(float sigmaX, float sigmaY) {
        nonNegative(sigmaX, "sigmaX");
        nonNegative(sigmaY, "sigmaY");
        return of(Fn.BLUR, new float[]{sigmaX, sigmaY}, 0, new Op(Kind.BLUR, new float[]{sigmaX, sigmaY}));
    }

    /**
     * The picture's shape, offset, blurred and coloured, under it, {@code blur} a box shadow's blur radius (two sigma).
     *
     * <pre>{@code
     * CgFilter.dropShadow(0, 4, 12, 0x80000000);      // as soft as box-shadow: 0 4px 12px
     * CgFilter.dropShadow(0, 4, 12, 12, 0x80000000);  // filter: drop-shadow(0 4px 12px), twice as soft
     * }</pre>
     */
    public static CgFilter dropShadow(float dx, float dy, float blur, int argb) {
        nonNegative(blur, "blur");
        return dropShadow(dx, dy, blur * 0.5f, blur * 0.5f, argb);
    }

    /**
     * A drop shadow blurred by a sigma per axis: CSS's {@code drop-shadow()}, whose last length is both, and SVG's
     * {@code feDropShadow stdDeviation}.
     */
    public static CgFilter dropShadow(float dx, float dy, float sigmaX, float sigmaY, int argb) {
        return dropShadow(dx, dy, sigmaX, sigmaY, 0f, argb);
    }

    /**
     * {@link #dropShadow(float, float, float, float, int)} with a box shadow's spread: the shape grown by that much on
     * every side before the blur, or shrunk where negative. Past CSS, whose {@code drop-shadow()} has none.
     *
     * <pre>{@code
     * CgFilter.dropShadow(0, 0, 6, 6, 4, 0xFFFFD700);    // a halo 4 wide round whatever is drawn, then softened
     * CgFilter.dropShadow(0, 0, 0, 0, 2, 0xFF000000);    // no blur: an outline 2 wide, its corners round
     * }</pre>
     */
    public static CgFilter dropShadow(float dx, float dy, float sigmaX, float sigmaY, float spread, int argb) {
        nonNegative(sigmaX, "sigmaX");
        nonNegative(sigmaY, "sigmaY");
        if (!Float.isFinite(spread)) throw new IllegalArgumentException("spread must be finite: " + spread);
        return of(Fn.DROP_SHADOW, new float[]{dx, dy, sigmaX, sigmaY, spread}, argb, new Op(Kind.DROP_SHADOW,
                new float[]{dx, dy, sigmaX, sigmaY, Float.intBitsToFloat(argb), spread}));
    }

    /** CSS's {@code opacity(amount)}: 0 clear, 1 unchanged. */
    public static CgFilter opacity(float amount) {
        float a = clamp01(amount);
        return as(Fn.OPACITY, amount, 0, new float[]{1, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, a, 0});
    }

    /** CSS's {@code brightness(amount)}: 0 black, 1 unchanged, above 1 brighter. */
    public static CgFilter brightness(float amount) {
        float b = Math.max(0f, amount);
        return as(Fn.BRIGHTNESS, amount, 0, new float[]{b, 0, 0, 0, 0, 0, b, 0, 0, 0, 0, 0, b, 0, 0, 0, 0, 0, 1, 0});
    }

    /** CSS's {@code contrast(amount)}: 0 grey, 1 unchanged. */
    public static CgFilter contrast(float amount) {
        float c = Math.max(0f, amount), o = 0.5f - 0.5f * c;
        return as(Fn.CONTRAST, amount, 0, new float[]{c, 0, 0, 0, o, 0, c, 0, 0, o, 0, 0, c, 0, o, 0, 0, 0, 1, 0});
    }

    /** CSS's {@code saturate(amount)}: 0 grey, 1 unchanged, above 1 more vivid. */
    public static CgFilter saturate(float amount) {
        float s = Math.max(0f, amount);
        return as(Fn.SATURATE, amount, 0, new float[]{
                0.213f + 0.787f * s, 0.715f - 0.715f * s, 0.072f - 0.072f * s, 0, 0,
                0.213f - 0.213f * s, 0.715f + 0.285f * s, 0.072f - 0.072f * s, 0, 0,
                0.213f - 0.213f * s, 0.715f - 0.715f * s, 0.072f + 0.928f * s, 0, 0,
                0, 0, 0, 1, 0});
    }

    /** CSS's {@code grayscale(amount)}: 1 fully grey. The spec's weights, finer than {@link #saturate}'s. */
    public static CgFilter grayscale(float amount) {
        float k = 1f - clamp01(amount);
        return as(Fn.GRAYSCALE, amount, 0, new float[]{
                0.2126f + 0.7874f * k, 0.7152f - 0.7152f * k, 0.0722f - 0.0722f * k, 0, 0,
                0.2126f - 0.2126f * k, 0.7152f + 0.2848f * k, 0.0722f - 0.0722f * k, 0, 0,
                0.2126f - 0.2126f * k, 0.7152f - 0.7152f * k, 0.0722f + 0.9278f * k, 0, 0,
                0, 0, 0, 1, 0});
    }

    /** CSS's {@code sepia(amount)}: 1 fully sepia. */
    public static CgFilter sepia(float amount) {
        float k = 1f - clamp01(amount);
        return as(Fn.SEPIA, amount, 0, new float[]{
                0.393f + 0.607f * k, 0.769f - 0.769f * k, 0.189f - 0.189f * k, 0, 0,
                0.349f - 0.349f * k, 0.686f + 0.314f * k, 0.168f - 0.168f * k, 0, 0,
                0.272f - 0.272f * k, 0.534f - 0.534f * k, 0.131f + 0.869f * k, 0, 0,
                0, 0, 0, 1, 0});
    }

    /** CSS's {@code invert(amount)}: 1 fully inverted. */
    public static CgFilter invert(float amount) {
        float i = clamp01(amount), d = 1f - 2f * i;
        return as(Fn.INVERT, amount, 0, new float[]{d, 0, 0, 0, i, 0, d, 0, 0, i, 0, 0, d, 0, i, 0, 0, 0, 1, 0});
    }

    /** CSS's {@code hue-rotate(degrees)}, the Filter Effects spec's matrix. */
    public static CgFilter hueRotate(float degrees) {
        double r = Math.toRadians(degrees);
        float c = (float) Math.cos(r), s = (float) Math.sin(r);
        return as(Fn.HUE_ROTATE, degrees, 0, new float[]{
                0.213f + c * 0.787f - s * 0.213f, 0.715f - c * 0.715f - s * 0.715f, 0.072f - c * 0.072f + s * 0.928f, 0, 0,
                0.213f - c * 0.213f + s * 0.143f, 0.715f + c * 0.285f + s * 0.140f, 0.072f - c * 0.072f - s * 0.283f, 0, 0,
                0.213f - c * 0.213f - s * 0.787f, 0.715f - c * 0.715f + s * 0.715f, 0.072f + c * 0.928f + s * 0.072f, 0, 0,
                0, 0, 0, 1, 0});
    }

    /**
     * {@code argb} laid over the picture by its alpha, straight {@code 0xAARRGGBB}: Fluent's tint, past CSS. A colour
     * matrix, so it folds with its neighbours.
     */
    public static CgFilter tint(int argb) {
        float a = (argb >>> 24) / 255f, k = 1f - a;
        float r = (argb >>> 16 & 0xFF) / 255f * a, g = (argb >>> 8 & 0xFF) / 255f * a, b = (argb & 0xFF) / 255f * a;
        return as(Fn.TINT, 0f, argb, new float[]{k, 0, 0, 0, r, 0, k, 0, 0, g, 0, 0, k, 0, b, 0, 0, 0, 1, 0});
    }

    /**
     * Toward the picture taking {@code argb}'s brightness and keeping its own hue, by {@code amount} 0 to 1: Fluent
     * acrylic's luminosity layer, so a dark tint is a dark pane over anything. A backdrop filter's step alone.
     *
     * <pre>{@code
     * CgBackdropFilter acrylic = CgBackdropFilter.of(CgFilter.blur(30f).then(CgFilter.saturate(1.5f))
     *         .then(CgFilter.luminosity(0xFF1F1F23, 0.1f)).then(CgFilter.tint(0x401F1F23)));
     * }</pre>
     */
    public static CgFilter luminosity(int argb, float amount) {
        return of(Fn.LUMINOSITY, new float[]{clamp01(amount)}, argb, new Op(Kind.LUMINOSITY, new float[]{(argb >>> 16 & 0xFF) / 255f, (argb >>> 8 & 0xFF) / 255f,
                (argb & 0xFF) / 255f, clamp01(amount)}));
    }

    /** A 4x5 colour matrix, row-major: each output channel is a weighted sum of R, G, B, A plus an offset, in 0..1. */
    public static CgFilter matrix(float[] matrix4x5) {
        if (matrix4x5.length != 20) throw new IllegalArgumentException("a colour matrix is 20 values, not " + matrix4x5.length);
        for (float v : matrix4x5) {
            if (!Float.isFinite(v)) throw new IllegalArgumentException("a colour matrix's values must be finite");
        }
        return of(Fn.MATRIX, matrix4x5.clone(), 0, new Op(Kind.COLOR_MATRIX, matrix4x5.clone()));
    }

    /**
     * The picture drawn through {@code material}, a {@code #domain ui} one of {@code Primitive Element}: a dissolve, a
     * distortion, a glow of your own.
     *
     * <pre>{@code
     * // mymod:shaders/ui/wobble.shader
     * #domain ui
     * Material { Reach 4 }                      // it draws up to 4 units past the element
     * void surface(in CgUiInput i, inout CgUiSurface s) {
     *     vec2 across = vec2(sin(i.local.y * 0.2 + CG_TIME * 4.0) * 4.0, 0.0);
     *     s.color = texture(_MainTex, cg_ui_uv_offset(i, across));    // premultiplied, as s.color came
     * }
     *
     * layer.filter(CgFilter.material(CgMaterial.load("mymod:shaders/ui/wobble.shader")));
     * }</pre>
     *
     * <ul>
     *   <li>The picture is {@code _MainTex}, premultiplied, already in {@code s.color}; {@code texture(_MainTex, i.uv)}
     *       is the pixel as it is. {@code i.local} and {@code i.size} are the picture grown by the reach, in the
     *       canvas's units.</li>
     *   <li>One that is still compiling, fails, or draws another primitive is skipped: the element shows as without it.</li>
     *   <li>A layer with one is redrawn every frame.</li>
     * </ul>
     */
    public static CgFilter material(CgMaterialInterface material) {
        return material(material, "_MainTex");
    }

    /** {@link #material(CgMaterialInterface)} from a definition, its material asked for at each draw: for a derived one. */
    public static CgFilter material(CgMaterialDefinition definition) {
        return material(new Loaded(Objects.requireNonNull(definition, "definition")));
    }

    /** {@link #material(CgMaterialInterface)} from a {@link Source}: for one that may not have loaded yet. */
    public static CgFilter material(Source source) {
        return of(Fn.MATERIAL, new float[0], 0, new Op(Kind.MATERIAL, new float[0], null, "_MainTex",
                Objects.requireNonNull(source, "source"), null, null));
    }

    /**
     * {@link #material(CgMaterialInterface)} whose sampler {@code textureParameter} also takes the picture.
     *
     * <ul>
     *   <li>The canvas draws an instance of it per layer, so one filter serves any number of layers in a frame; set its
     *       other values on {@code material} itself.</li>
     * </ul>
     */
    public static CgFilter material(CgMaterialInterface material, String textureParameter) {
        return of(Fn.MATERIAL, new float[0], 0, new Op(Kind.MATERIAL, new float[0], Objects.requireNonNull(material, "material"),
                Objects.requireNonNull(textureParameter, "textureParameter"), null, null, null));
    }

    /**
     * The picture through {@code from} and through {@code to}, cross-faded: {@code from} at {@code 1 - t} and {@code to}
     * at {@code t}, colour and coverage both, so a transition can go between two chains that cannot blend.
     *
     * <pre>{@code
     * CgFilter.mix(CgFilter.material(ripple), CgFilter.material(frost), t);   // one material becoming another
     * CgFilter.mix(CgFilter.NONE, CgFilter.material(ripple), t);              // an effect fading in
     * }</pre>
     *
     * <ul>
     *   <li>Both chains run while {@code t} is between 0 and 1; at either end it is that chain alone.</li>
     *   <li>Its reach is the further of the two.</li>
     *   <li>In a backdrop filter each side is materials and mixes only, or {@link #NONE}.</li>
     * </ul>
     */
    public static CgFilter mix(CgFilter from, CgFilter to, float t) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (t <= 0f || from.equals(to)) return from;
        if (t >= 1f) return to;
        return of(Fn.MIX, new float[]{t}, 0, new Op(Kind.MIX, new float[]{t}, null, null, null, from, to));
    }

    /**
     * Bends a rectangular frame drawn in the layer round rounded corners, cut at the curve: a picture frame or a border
     * following {@code border-radius}. The frame is the layer's own rect, {@code top} to {@code left} wide a side. The
     * straight sides stay as drawn; at each rounded corner the frame is mapped onto the ring between the corner's curve
     * and the curve inside it (the radius less the width), and what lies inside the frame fills what lies inside that.
     *
     * <pre>{@code
     * try (CgCanvasLayer l = canvas.layer(x, y, w, h).filter(CgFilter.bend(CgCornerRadii.all(24f), 8f, 8f, 8f, 8f))) {
     *     canvas.pieces(art, x, y, w, h, pieces);          // laid square: it comes out round
     * }
     * }</pre>
     *
     * <ul>
     *   <li>The radii are fitted to the rect by the caller ({@link CgCornerRadii#fitted}); a corner of 0 stays square.</li>
     *   <li>The layer must be given a rect, and the step comes first in its chain.</li>
     *   <li>Not a backdrop filter's step.</li>
     * </ul>
     */
    public static CgFilter bend(CgCornerRadii radii, float top, float right, float bottom, float left) {
        Objects.requireNonNull(radii, "radii");
        if (radii.cuts() != 0) throw new IllegalArgumentException("a border is bent round curves, not cut corners");
        nonNegative(top, "top");
        nonNegative(right, "right");
        nonNegative(bottom, "bottom");
        nonNegative(left, "left");
        float[] v = {radii.topLeftX(), radii.topLeftY(), radii.topRightX(), radii.topRightY(), radii.bottomRightX(),
                radii.bottomRightY(), radii.bottomLeftX(), radii.bottomLeftY(), top, right, bottom, left};
        return of(Fn.BEND, v, 0, new Op(Kind.BEND, v));
    }

    /** This chain followed by {@code next}. */
    public CgFilter then(CgFilter next) {
        if (next.steps.isEmpty()) return this;
        if (steps.isEmpty()) return next;
        List<Step> joined = new ArrayList<>(steps.size() + next.steps.size());
        joined.addAll(steps);
        joined.addAll(next.steps);
        return new CgFilter(Collections.unmodifiableList(joined));
    }

    /** Its steps as written, in order: each function with its own arguments, nothing folded. */
    public List<Step> steps() {
        return steps;
    }

    /**
     * Its steps as they run, in order. Colour matrices that meet are one where the first keeps every colour in 0..1;
     * past that its clamp comes between them, so {@code brightness(2)} then {@code brightness(0.5)} stays two.
     */
    public List<Op> ops() {
        return ops;
    }

    /** Whether it changes nothing. */
    public boolean isNone() {
        return steps.isEmpty();
    }

    /** How far past the picture's bounds it draws, on the side it draws furthest, in its own units. */
    public float reach() {
        float[] sides = new float[4];
        reach(1f, 0f, 0f, 1f, sides);
        return Math.max(Math.max(sides[0], sides[1]), Math.max(sides[2], sides[3]));
    }

    /**
     * How far past the picture's bounds it draws on each side, under the transform {@code x' = ax + cy},
     * {@code y' = bx + dy} into device pixels: {@code left, top, right, bottom} into {@code out}, none below 0. Each step
     * reaches from the last one's result. Allocates nothing but for a mix.
     *
     * <pre>{@code
     * float[] sides = new float[4];
     * CgFilter.dropShadow(10, 0, 2, 2, 0xFF000000).reach(1, 0, 0, 1, sides);    // 0, 6, 16, 6: further right
     * CgFilter.dropShadow(10, 0, 2, 2, 0xFF000000).reach(0, 1, -1, 0, sides);   // 6, 0, 6, 16: a quarter turn, so down
     * }</pre>
     *
     * <p>What shows in a region is drawn from that region grown the other way: by the right's reach on its left, the
     * bottom's on its top.</p>
     */
    public void reach(float a, float b, float c, float d, float[] out) {
        float left = 0f, top = 0f, right = 0f, bottom = 0f;
        for (int i = 0; i < ops.size(); i++) {
            Op op = ops.get(i);
            float[] v = op.values;
            if (op.kind == Kind.BLUR) {
                float x = 3f * sigma(a * v[0], c * v[1]), y = 3f * sigma(b * v[0], d * v[1]);
                left += x;
                top += y;
                right += x;
                bottom += y;
            } else if (op.kind == Kind.DROP_SHADOW) {
                float grow = Math.max(0f, v[5]);
                float x = 3f * sigma(a * v[2], c * v[3]) + grow * sigma(a, c);
                float y = 3f * sigma(b * v[2], d * v[3]) + grow * sigma(b, d);
                float dx = a * v[0] + c * v[1], dy = b * v[0] + d * v[1];
                left = Math.max(left, left + x - dx);
                top = Math.max(top, top + y - dy);
                right = Math.max(right, right + x + dx);
                bottom = Math.max(bottom, bottom + y + dy);
            } else if (op.kind == Kind.MATERIAL) {
                float r = op.reach();
                float x = r * (Math.abs(a) + Math.abs(c)), y = r * (Math.abs(b) + Math.abs(d));
                left += x;
                top += y;
                right += x;
                bottom += y;
            } else if (op.kind == Kind.BEND) {
                // A corner reads from as far off as its radius or its sides' widths
                float most = 0f;
                for (float length : v) most = Math.max(most, length);
                float x = most * (Math.abs(a) + Math.abs(c)), y = most * (Math.abs(b) + Math.abs(d));
                left += x;
                top += y;
                right += x;
                bottom += y;
            } else if (op.kind == Kind.GRAPH) {
                float[] g = new float[4];
                op.graph.reach(a, b, c, d, g);
                left += g[0];
                top += g[1];
                right += g[2];
                bottom += g[3];
            } else if (op.kind == Kind.MIX) {
                float[] first = new float[4], second = new float[4];
                op.from.reach(a, b, c, d, first);
                op.to.reach(a, b, c, d, second);
                left += Math.max(first[0], second[0]);
                top += Math.max(first[1], second[1]);
                right += Math.max(first[2], second[2]);
                bottom += Math.max(first[3], second[3]);
            }
        }
        out[0] = left;
        out[1] = top;
        out[2] = right;
        out[3] = bottom;
    }

    /** A transformed Gaussian's sigma along one device axis, from what each of its own axes brings to it. */
    private static float sigma(float fromX, float fromY) {
        return Math.min(MAX_SIGMA, (float) Math.sqrt(fromX * fromX + fromY * fromY));
    }

    /** Whether {@code matrix} takes every colour in 0..1 to one in 0..1: its clamp changes nothing. */
    private static boolean staysInRange(float[] matrix) {
        for (int row = 0; row < 20; row += 5) {
            float low = matrix[row + 4], high = low;
            for (int k = 0; k < 4; k++) {
                if (matrix[row + k] < 0f) low += matrix[row + k];
                else high += matrix[row + k];
            }
            // A row of weights adding to 1 may round a hair past it
            if (low < -1e-5f || high > 1f + 1e-5f) return false;
        }
        return true;
    }

    /**
     * A graph of nodes as one step: SVG's {@code <filter>} with its {@code in}, {@code in2} and {@code result}. It runs on
     * the picture so far, which its nodes read as {@link CgFilterGraph#SOURCE_GRAPHIC}.
     */
    public static CgFilter graph(CgFilterGraph graph) {
        Objects.requireNonNull(graph, "graph");
        return of(Fn.GRAPH, new float[0], 0, new Op(Kind.GRAPH, new float[0], null, null, null, null, null, graph));
    }

    private static CgFilter of(Fn fn, float[] args, int color, Op op) {
        return new CgFilter(Collections.singletonList(new Step(fn, args, color, op)));
    }

    /** A colour function written as {@code fn(arg)}, running as {@code matrix}. */
    private static CgFilter as(Fn fn, float arg, int color, float[] matrix) {
        return of(fn, new float[]{arg}, color, matrix(matrix).ops.get(0));
    }

    /** {@code outer} applied after {@code inner}: outer x [inner; 0 0 0 0 1]. */
    private static float[] compose(float[] outer, float[] inner) {
        float[] r = new float[20];
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 5; col++) {
                float sum = col == 4 ? outer[row * 5 + 4] : 0f;
                for (int k = 0; k < 4; k++) sum += outer[row * 5 + k] * inner[k * 5 + col];
                r[row * 5 + col] = sum;
            }
        }
        return r;
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static void nonNegative(float v, String name) {
        if (!(v >= 0f) || Float.isInfinite(v)) throw new IllegalArgumentException(name + " must be finite and >= 0: " + v);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CgFilter f && steps.equals(f.steps);
    }

    @Override
    public int hashCode() {
        return steps.hashCode();
    }

    @Override
    public String toString() {
        StringBuilder b = new StringBuilder("CgFilter[");
        for (int i = 0; i < steps.size(); i++) b.append(i == 0 ? "" : ", ").append(steps.get(i).function);
        return b.append(']').toString();
    }
}
