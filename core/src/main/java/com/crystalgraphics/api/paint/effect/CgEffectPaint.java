package com.crystalgraphics.api.paint.effect;

import java.util.function.UnaryOperator;
import java.util.function.Consumer;
import com.crystalgraphics.api.material.CgMaterialValues;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import javax.annotation.Nullable;

import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.material.CgMaterialDefinition;
import com.crystalgraphics.api.material.CgMaterialDomain;
import com.crystalgraphics.api.paint.CgColor;
import com.crystalgraphics.asset.kind.CgLookKinds;
import com.crystalgraphics.asset.load.CgAssetRef;
import com.crystalgraphics.asset.load.CgVfxAssets;
import com.crystalgraphics.asset.tree.CgAssetException;
import com.crystalgraphics.material.CgMaterialProxy;

/**
 * What a {@link CgEffect.Step} is painted with: a colour, a gradient, or a UI material (Unreal's font material). The
 * step's coverage multiplies whichever it is, so a paint never decides the shape's.
 *
 * <pre>{@code
 * CgEffectPaint white = CgEffectPaint.colour(0xFFFFFFFF);
 * CgEffectPaint gold = CgEffectPaint.gradient(CgEffectPaint.Space.GLYPH, 90f,     // top to bottom of each glyph
 *         0f, 0xFFFFF0A0, 1f, 0xFFE09000);                                   // stops: t, then colour
 * CgEffectPaint shimmer = CgEffectPaint.material(shimmerDefinition);              // a #domain ui material
 * }</pre>
 *
 * <ul>
 *   <li>Colours are {@code 0xAARRGGBB}, straight alpha. A gradient interpolates its stops in sRGB with premultiplied
 *       alpha, as CSS does: toward a transparent stop it only fades, never darkening on the way.</li>
 *   <li>An angle is in degrees: 0 left to right, 90 top to bottom (y down).</li>
 *   <li>A gradient's stops ascend in {@code t}, from 0 to 1; before the first and past the last they hold.</li>
 * </ul>
 */
public final class CgEffectPaint {

    /** What a gradient's 0 to 1 spans. */
    public enum Space {
        /** Each glyph's own quad: every character graded alike, as TextMeshPro's per-character gradient. */
        GLYPH,
        /** Each line's box. */
        LINE,
        /** The whole text, as Slate's font-material UVs span the run. */
        RUN
    }

    /** What kind of paint it is. */
    public enum Kind { COLOUR, GRADIENT, MATERIAL }

    /** White, the default paint. */
    public static final CgEffectPaint WHITE = colour(0xFFFFFFFF);

    private final Kind kind;
    private final int colour;
    private final Space space;
    private final float angle;
    private final float[] stops;
    private final int[] colours;
    @Nullable
    private final String material;
    @Nullable
    private final CgMaterialDefinition definition;
    /** {@link #drawnAs}'s: what it draws as, what it writes, and what tells two such paints apart. */
    @Nullable
    private Object key;
    @Nullable
    private UnaryOperator<CgMaterialDefinition> as;
    @Nullable
    private Consumer<CgMaterialValues> values;
    @Nullable
    private volatile CgMaterialDefinition[] applied;
    /** A material by id with no compiled definition: its ref, declared at the first draw that asks. Not in equals. */
    @Nullable
    private volatile CgAssetRef<CgMaterialDefinition> ref;
    private volatile boolean asked;

    private CgEffectPaint(Kind kind, int colour, Space space, float angle, float[] stops, int[] colours,
                        @Nullable String material, @Nullable CgMaterialDefinition definition) {
        this.kind = kind;
        this.colour = colour;
        this.space = space;
        this.angle = angle;
        this.stops = stops;
        this.colours = colours;
        this.material = material;
        this.definition = definition;
    }

    /** A plain colour, {@code 0xAARRGGBB}. */
    public static CgEffectPaint colour(int argb) {
        return new CgEffectPaint(Kind.COLOUR, argb, Space.GLYPH, 0f, new float[0], new int[0], null, null);
    }

    /**
     * A linear gradient over {@code space} at {@code angle} degrees, its stops given as pairs: {@code t, argb, t, argb...}.
     *
     * @throws IllegalArgumentException with no stop, a {@code t} outside 0 to 1, or stops not ascending
     */
    public static CgEffectPaint gradient(Space space, float angle, Number... stopsThenColours) {
        if (stopsThenColours.length == 0 || stopsThenColours.length % 2 != 0) {
            throw new IllegalArgumentException("a gradient's stops are pairs of t and colour, at least one");
        }
        int n = stopsThenColours.length / 2;
        float[] t = new float[n];
        int[] c = new int[n];
        for (int i = 0; i < n; i++) {
            t[i] = stopsThenColours[2 * i].floatValue();
            c[i] = (int) stopsThenColours[2 * i + 1].longValue();
        }
        return gradient(space, angle, t, c);
    }

    /** As {@link #gradient(Space, float, Number...)}, its stops' positions and colours apart. */
    public static CgEffectPaint gradient(Space space, float angle, float[] stops, int[] colours) {
        if (stops.length == 0 || stops.length != colours.length) {
            throw new IllegalArgumentException("a gradient needs as many colours as stops, at least one");
        }
        for (int i = 0; i < stops.length; i++) {
            if (!(stops[i] >= 0f && stops[i] <= 1f)) throw new IllegalArgumentException("stop " + i + " is " + stops[i] + ", not 0 to 1");
            if (i > 0 && stops[i] < stops[i - 1]) throw new IllegalArgumentException("stop " + i + " comes before stop " + (i - 1));
        }
        return new CgEffectPaint(Kind.GRADIENT, colours[0], Objects.requireNonNull(space, "space"), angle, stops.clone(),
                colours.clone(), null, null);
    }

    /**
     * A UI material on Primitive Text by id, as a file or CSS names one. A style loaded as an asset has it compiled with
     * the style; any other draw loads it at its first draw, and paints the step once it has ({@link #drawnMaterial()}).
     */
    public static CgEffectPaint material(String id) {
        return new CgEffectPaint(Kind.MATERIAL, 0xFFFFFFFF, Space.RUN, 0f, new float[0], new int[0],
                Objects.requireNonNull(id, "id"), null);
    }

    /**
     * A UI material on Primitive Text already compiled: a style built in Java.
     *
     * @throws CgAssetException when it is not a UI material
     */
    public static CgEffectPaint material(CgMaterialDefinition definition) {
        definition.requireDomain(CgMaterialDomain.UI, "a text paint");
        return new CgEffectPaint(Kind.MATERIAL, 0xFFFFFFFF, Space.RUN, 0f, new float[0], new int[0], definition.id(),
                definition);
    }

    /** This material paint with its compiled definition: the loader's. */
    CgEffectPaint resolved(CgMaterialDefinition definition) {
        CgEffectPaint paint = new CgEffectPaint(kind, colour, space, angle, stops, colours, material, definition);
        paint.key = key;
        paint.as = as;
        paint.values = values;
        return paint;
    }

    /**
     * This material paint drawn as {@code child} of its material, once that has loaded, with {@code values} written onto
     * it before each draw: how a style's arguments reach a text.
     *
     * <pre>{@code
     * CgEffectPaint slow = CgEffectPaint.material("mymod:fire").drawnAs("slow",
     *         fire -> CgMaterialDefinitions.deriveForUse(fire, Map.of("values", Map.of("_Speed", 1.0))),
     *         v -> v.set1f("_Speed", 0.25f));
     * }</pre>
     *
     * <ul>
     *   <li>{@code values}, where given, writes every value any draw of that child writes: they stay on it between
     *       draws.</li>
     *   <li>{@code child} may answer null while something it needs is loading: asked again at the next draw.</li>
     *   <li>{@code key} is what makes two such paints equal: equal keys must mean the same child and values.</li>
     *   <li>A style file has no place for it: saving a style holding one throws.</li>
     * </ul>
     *
     * @throws IllegalStateException for a paint that is no material's
     */
    public CgEffectPaint drawnAs(Object key, UnaryOperator<CgMaterialDefinition> child,
                                 @Nullable Consumer<CgMaterialValues> values) {
        if (kind != Kind.MATERIAL) throw new IllegalStateException("only a material paint is drawn as a child: " + this);
        CgEffectPaint paint = new CgEffectPaint(kind, colour, space, angle, stops, colours, material, definition);
        paint.key = Objects.requireNonNull(key, "key");
        paint.as = Objects.requireNonNull(child, "child");
        paint.values = values;
        return paint;
    }

    /** Writes {@link #drawnAs}'s values; nothing for any other paint. */
    public void write(CgMaterialValues onto) {
        if (values != null) values.accept(onto);
    }

    /** Whether it writes values before it draws. */
    public boolean writes() {
        return values != null;
    }

    public Kind kind() {
        return kind;
    }

    /** A colour paint's colour; a gradient's first stop's; white for a material. */
    public int colour() {
        return colour;
    }

    public Space space() {
        return space;
    }

    /** In degrees: 0 left to right, 90 top to bottom. */
    public float angle() {
        return angle;
    }

    /** How many stops a gradient has; 0 otherwise. */
    public int stops() {
        return stops.length;
    }

    public float stop(int i) {
        return stops[i];
    }

    public int stopColour(int i) {
        return colours[i];
    }

    /** A gradient's colour at {@code t}, {@code 0xAARRGGBB}: interpolated between its stops, held past them. */
    public int at(float t) {
        if (kind != Kind.GRADIENT) return colour;
        if (t <= stops[0]) return colours[0];
        for (int i = 1; i < stops.length; i++) {
            if (t <= stops[i]) {
                float span = stops[i] - stops[i - 1];
                float u = span <= 0f ? 1f : (t - stops[i - 1]) / span;
                return CgColor.lerpArgbPremultiplied(colours[i - 1], colours[i], u);
            }
        }
        return colours[colours.length - 1];
    }

    /** A material paint's id; null otherwise. */
    @Nullable
    public String material() {
        return material;
    }

    /** A material paint's compiled definition, once the loader has resolved it. */
    @Nullable
    public CgMaterialDefinition definition() {
        return definition;
    }

    /**
     * The material a draw paints with: the compiled definition, else, for a paint named by id alone, the id's material
     * once it has loaded. While it loads this answers null, and asks for it the first time; a draw then paints the
     * step's other glyphs and comes back, as for a glyph still generating. Any thread.
     *
     * <pre>{@code
     * CgEffectPaint fire = CgEffectPaint.material("mymod:fire");   // a style built from CSS, say
     * CgMaterialDefinition d = fire.drawnMaterial();                       // null until it has loaded
     * }</pre>
     *
     * @throws CgAssetException when the id failed to load, naming why, or is not a UI material
     */
    @Nullable
    public CgMaterialDefinition drawnMaterial() {
        if (definition != null || kind != Kind.MATERIAL) return childOf(definition);
        CgAssetRef<CgMaterialDefinition> r = ref;
        if (r == null) ref = r = CgVfxAssets.ref(CgLookKinds.MATERIAL, material);
        CgMaterialDefinition d = r.loaded();
        if (d != null) {
            d.requireDomain(CgMaterialDomain.UI, "a text paint");
            return childOf(d);
        }
        String failure = r.failure();
        if (failure != null) throw new CgAssetException(material + ": " + failure);
        if (!asked) {
            asked = true;
            CgVfxAssets.instance().prefetch(List.of(r));
        }
        return null;
    }

    /** {@code loaded}, or the child of it {@link #drawnAs} gave: made once per generation of the material. */
    @Nullable
    private CgMaterialDefinition childOf(@Nullable CgMaterialDefinition loaded) {
        if (as == null || loaded == null) return loaded;
        CgMaterialDefinition[] made = applied;
        if (made != null && made[0] == loaded) return made[1];
        CgMaterialDefinition child = as.apply(loaded);
        if (child != null) applied = new CgMaterialDefinition[] {loaded, child};   // null: asked again next time
        return child;
    }

    /**
     * {@link #drawnMaterial()} for a draw: the material, or null while it loads and, for one that failed or is not on
     * {@code Primitive Text}, null for good, the failure logged once naming why. A draw skips the step and counts only a loading one as incomplete
     * ({@link #failed()} tells them apart), so a bad id in a style draws the rest of it rather than failing the frame.
     *
     * <pre>{@code
     * CgMaterialDefinition d = paint.drawable();
     * if (d == null && !paint.failed()) incomplete++;   // painted again once it has loaded
     * }</pre>
     */
    @Nullable
    public CgMaterialDefinition drawable() {
        if (failure != null) return null;
        try {
            CgMaterialDefinition d = drawnMaterial();
            if (d != null && d != onText) {
                // CgTextMaterials draws it by the Text primitive's keyword, which would throw mid-frame
                if (!CgMaterialProxy.of(CgMaterial.of(d)).declares("MSDF_MODE")) {
                    throw new CgAssetException(material + " cannot paint text or a picture's strokes and shadows: it needs"
                            + " Material { Primitive Text } (" + d.permutation().shader() + ")");
                }
                onText = d;
            }
            return d;
        } catch (CgAssetException e) {
            failure = e.getMessage();
            // Once a message: CSS makes a new paint whenever a style is read again
            if (WARNED.size() < 64 && WARNED.add(failure)) LOGGER.warning("a material step draws nothing: " + failure);
            return null;
        }
    }

    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();
    /** The last definition {@link #drawable()} found to be on the Text primitive. */
    @Nullable
    private volatile CgMaterialDefinition onText;

    /** Whether {@link #drawable()} found its material failed to load: it never draws. */
    public boolean failed() {
        return failure != null;
    }

    private static final Logger LOGGER = Logger.getLogger(CgEffectPaint.class.getName());
    /** Why its material failed, once {@link #drawable()} met it. */
    @Nullable
    private volatile String failure;

    /** As its file writes it: a colour, {@code { gradient: ... }} or {@code { material: id }}. */
    Object toTree() {
        if (kind == Kind.COLOUR) return (long) colour & 0xFFFFFFFFL;
        Map<String, Object> m = new LinkedHashMap<>();
        if (kind == Kind.MATERIAL) {
            if (key != null) throw new IllegalStateException("a style file has no place for arguments: " + this);
            m.put("material", material);
            return m;
        }
        Map<String, Object> g = new LinkedHashMap<>();
        g.put("space", space.name().toLowerCase(Locale.ROOT));
        g.put("angle", (double) angle);
        Object[] list = new Object[stops.length];
        for (int i = 0; i < stops.length; i++) list[i] = List.of((double) stops[i], (long) colours[i] & 0xFFFFFFFFL);
        g.put("stops", List.of(list));
        m.put("gradient", g);
        return m;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CgEffectPaint p && kind == p.kind && colour == p.colour && space == p.space
                && angle == p.angle && Arrays.equals(stops, p.stops) && Arrays.equals(colours, p.colours)
                && Objects.equals(material, p.material) && Objects.equals(key, p.key);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, colour, space, angle, Arrays.hashCode(stops), Arrays.hashCode(colours), material, key);
    }

    @Override
    public String toString() {
        return switch (kind) {
            case COLOUR -> String.format("#%08X", colour);
            case GRADIENT -> "gradient " + space + " " + angle + "° " + stops.length + " stops";
            case MATERIAL -> "material " + material + (key == null ? "" : " (" + key + ')');
        };
    }
}
