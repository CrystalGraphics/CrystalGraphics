package com.crystalgraphics.api.paint.effect;

import java.util.function.UnaryOperator;
import java.util.function.Consumer;
import com.crystalgraphics.api.material.CgMaterialValues;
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
import com.crystalgraphics.api.paint.gradient.CgGradient;
import com.crystalgraphics.api.paint.gradient.CgSpread;
import com.crystalgraphics.asset.kind.CgLookKinds;
import com.crystalgraphics.asset.load.CgAssetRef;
import com.crystalgraphics.asset.load.CgVfxAssets;
import com.crystalgraphics.asset.tree.CgAssetException;
import com.crystalgraphics.material.CgMaterialProxy;

/**
 * What a {@link CgEffect.Step} is painted with: a colour, a {@link CgGradient}, a picture, or a UI material (Unreal's
 * font material). The step's coverage multiplies whichever it is, so a paint never decides the shape's.
 *
 * <pre>{@code
 * CgEffectPaint white = CgEffectPaint.colour(0xFFFFFFFF);
 * CgEffectPaint gold = CgEffectPaint.gradient(CgEffectPaint.Space.GLYPH,         // top to bottom of each glyph
 *         CgGradient.linear(180f).stop(0f, 0xFFFFF0A0).stop(1f, 0xFFE09000));
 * CgEffectPaint fire = CgEffectPaint.gradient(CgEffectPaint.Space.DISTANCE,      // outward from the shape's edge
 *         CgGradient.linear(0f).stop(0f, 0xFFFFFFFF).stop(0.4f, 0xFFFFD020).stop(1f, 0x00E02000));
 * CgEffectPaint shimmer = CgEffectPaint.material(shimmerDefinition);              // a #domain ui material
 * }</pre>
 *
 * <p>A picture, stretched over what it spans or tiled over it (Photoshop's Pattern Overlay); an animated one plays:</p>
 *
 * <pre>{@code
 * CgEffectPaint photo = CgEffectPaint.image("mymod:textures/fx/lava.png");
 * CgEffectPaint scales = CgEffectPaint.image("mymod:textures/fx/scales.png")
 *         .tiled(0.5f, 30f, 0f, 0f);                 // half size, turned 30 degrees, no shift
 * CgEffectPaint wall = scales.fixedToCanvas();       // the shape moves over it, rather than carrying it
 * }</pre>
 *
 * <ul>
 *   <li>Colours are {@code 0xAARRGGBB}, straight alpha. A gradient's geometry is in fractions of what it spans; its
 *       angle is CSS's (0 up, 90 right, 180 down).</li>
 *   <li>Over {@link Space#DISTANCE} only a gradient's stops and spread count, not its shape: t is 0 at the edge and 1 at
 *       the step's reach (a stroke's band from its inner edge to its outer, a glow's spread and blur).</li>
 *   <li>A distance reaches no farther than the shape's distance field carries, a few pixels past the edge on small text.</li>
 * </ul>
 */
public final class CgEffectPaint {

    /** What a gradient or a picture spans. On a picture's effects the first three all mean the picture's box. */
    public enum Space {
        /** Each glyph's own quad: every character graded alike, as TextMeshPro's per-character gradient. */
        GLYPH,
        /** Each line's box. */
        LINE,
        /** The whole text, as Slate's font-material UVs span the run. */
        RUN,
        /** The box the draw names ({@code CgTextDraw.paintBox}), else the whole text: one paint across several texts. */
        BOX,
        /** The distance from the shape's edge, Photoshop's Shape Burst. Gradients only. */
        DISTANCE
    }

    /** What kind of paint it is. */
    public enum Kind { COLOUR, GRADIENT, IMAGE, MATERIAL }

    /**
     * How a picture repeats: its natural size times {@code scale}, turned {@code angle} degrees clockwise, shifted by
     * the phase in pixels; from the span's corner, or from the canvas's when {@code canvas}.
     */
    public record Tile(float scale, float angle, float phaseX, float phaseY, boolean canvas) {
        public Tile {
            if (!(scale > 0f)) throw new IllegalArgumentException("a tile's scale is over 0: " + scale);
        }
    }

    /** White, the default paint. */
    public static final CgEffectPaint WHITE = colour(0xFFFFFFFF);

    private final Kind kind;
    private final int colour;
    private final Space space;
    @Nullable
    private final CgGradient gradient;
    @Nullable
    private final String image;
    @Nullable
    private final Tile tile;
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

    private CgEffectPaint(Kind kind, int colour, Space space, @Nullable CgGradient gradient, @Nullable String image,
                          @Nullable Tile tile, @Nullable String material, @Nullable CgMaterialDefinition definition) {
        this.kind = kind;
        this.colour = colour;
        this.space = space;
        this.gradient = gradient;
        this.image = image;
        this.tile = tile;
        this.material = material;
        this.definition = definition;
    }

    /** A plain colour, {@code 0xAARRGGBB}. */
    public static CgEffectPaint colour(int argb) {
        return new CgEffectPaint(Kind.COLOUR, argb, Space.GLYPH, null, null, null, null, null);
    }

    /**
     * {@code gradient} over {@code space}.
     *
     * @throws IllegalArgumentException with fewer than two stops
     */
    public static CgEffectPaint gradient(Space space, CgGradient gradient) {
        if (!gradient.isComplete()) {
            throw new IllegalArgumentException("a gradient needs at least two stops to draw: " + gradient);
        }
        if (gradient.shape() == CgGradient.Shape.FOCAL) {
            throw new IllegalArgumentException("a layer effect's paint draws no focal gradient: " + gradient);
        }
        return new CgEffectPaint(Kind.GRADIENT, gradient.color(0), Objects.requireNonNull(space, "space"), gradient,
                null, null, null, null);
    }

    /**
     * The picture at {@code path} ({@code CgImages}' paths: a resource, a file, a {@code data:} or web URL) stretched
     * over the whole text or picture. Nothing is drawn until it has decoded.
     */
    public static CgEffectPaint image(String path) {
        return new CgEffectPaint(Kind.IMAGE, 0xFFFFFFFF, Space.RUN, null, Objects.requireNonNull(path, "path"), null,
                null, null);
    }

    /**
     * This gradient or picture over another span.
     *
     * @throws IllegalStateException for a colour or a material, or a picture over {@link Space#DISTANCE}
     */
    public CgEffectPaint spanning(Space space) {
        if (kind == Kind.GRADIENT) return gradient(space, gradient);
        if (kind != Kind.IMAGE || space == Space.DISTANCE) throw new IllegalStateException(this + " cannot span " + space);
        return new CgEffectPaint(kind, colour, space, null, image, tile, null, null);
    }

    /** This picture repeated rather than stretched. @see Tile */
    public CgEffectPaint tiled(float scale, float angle, float phaseX, float phaseY) {
        return tiled(new Tile(scale, angle, phaseX, phaseY, tile != null && tile.canvas()));
    }

    /** This picture tiled from the canvas's corner, so the shape moves over it; at its natural size if not tiled yet. */
    public CgEffectPaint fixedToCanvas() {
        Tile t = tile != null ? tile : new Tile(1f, 0f, 0f, 0f, false);
        return tiled(new Tile(t.scale(), t.angle(), t.phaseX(), t.phaseY(), true));
    }

    private CgEffectPaint tiled(Tile tile) {
        if (kind != Kind.IMAGE) throw new IllegalStateException("only a picture tiles: " + this);
        return new CgEffectPaint(kind, colour, space, null, image, tile, null, null);
    }

    /**
     * A UI material on Primitive Effect by id, as a file or CSS names one. A style loaded as an asset has it compiled with
     * the style; any other draw loads it at its first draw, and paints the step once it has ({@link #drawnMaterial()}).
     */
    public static CgEffectPaint material(String id) {
        return new CgEffectPaint(Kind.MATERIAL, 0xFFFFFFFF, Space.RUN, null, null, null,
                Objects.requireNonNull(id, "id"), null);
    }

    /**
     * A UI material on Primitive Effect already compiled: a style built in Java.
     *
     * @throws CgAssetException when it is not a UI material
     */
    public static CgEffectPaint material(CgMaterialDefinition definition) {
        definition.requireDomain(CgMaterialDomain.UI, "a text paint");
        return new CgEffectPaint(Kind.MATERIAL, 0xFFFFFFFF, Space.RUN, null, null, null, definition.id(), definition);
    }

    /** This material paint with its compiled definition: the loader's. */
    CgEffectPaint resolved(CgMaterialDefinition definition) {
        CgEffectPaint paint = new CgEffectPaint(kind, colour, space, gradient, image, tile, material, definition);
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
        CgEffectPaint paint = new CgEffectPaint(kind, colour, space, gradient, image, tile, material, definition);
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

    /** A gradient paint's gradient; null otherwise. */
    @Nullable
    public CgGradient gradient() {
        return gradient;
    }

    /** A picture paint's path; null otherwise. */
    @Nullable
    public String image() {
        return image;
    }

    /** How a picture paint repeats; null stretched over its span. */
    @Nullable
    public Tile tile() {
        return tile;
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
     * {@code Primitive Effect}, null for good, the failure logged once naming why. A draw skips the step and counts only a loading one as incomplete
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
            if (d != null && d != onEffect) {
                // CgTextMaterials draws it by the Effect primitive's keyword, which would throw mid-frame
                if (!CgMaterialProxy.of(CgMaterial.of(d)).declares("MSDF_MODE")) {
                    throw new CgAssetException(material + " cannot paint text or a picture's strokes and shadows: it needs"
                            + " Material { Primitive Effect } (" + d.permutation().shader() + ")");
                }
                onEffect = d;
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
    /** The last definition {@link #drawable()} found to be on the Effect primitive. */
    @Nullable
    private volatile CgMaterialDefinition onEffect;

    /** Whether {@link #drawable()} found its material failed to load: it never draws. */
    public boolean failed() {
        return failure != null;
    }

    private static final Logger LOGGER = Logger.getLogger(CgEffectPaint.class.getName());
    /** Why its material failed, once {@link #drawable()} met it. */
    @Nullable
    private volatile String failure;

    /** As its file writes it: a colour, {@code { gradient: ... }}, {@code { image: ... }} or {@code { material: id }}. */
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
        if (kind == Kind.IMAGE) {
            g.put("path", image);
            if (tile != null) {
                g.put("scale", (double) tile.scale());
                g.put("angle", (double) tile.angle());
                g.put("phase", List.of((double) tile.phaseX(), (double) tile.phaseY()));
                g.put("canvas", tile.canvas());
            }
            m.put("image", g);
            return m;
        }
        g.put("shape", gradient.shape().name().toLowerCase(Locale.ROOT));
        g.put("geometry", List.of((double) gradient.geometry(0), (double) gradient.geometry(1),
                (double) gradient.geometry(2), (double) gradient.geometry(3)));
        if (gradient.spread() != CgSpread.PAD) g.put("spread", gradient.spread().name().toLowerCase(Locale.ROOT));
        if (!gradient.dithered()) g.put("dither", false);
        Object[] list = new Object[gradient.stopCount()];
        for (int i = 0; i < list.length; i++) {
            list[i] = List.of((double) gradient.position(i), (long) gradient.color(i) & 0xFFFFFFFFL);
        }
        g.put("stops", List.of(list));
        m.put("gradient", g);
        return m;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CgEffectPaint p && kind == p.kind && colour == p.colour && space == p.space
                && Objects.equals(gradient, p.gradient) && Objects.equals(image, p.image) && Objects.equals(tile, p.tile)
                && Objects.equals(material, p.material) && Objects.equals(key, p.key);
    }

    @Override
    public int hashCode() {
        // By hand: Objects.hash allocates, and a draw looks paints up in maps
        int h = kind.hashCode() * 31 + colour;
        h = h * 31 + space.hashCode();
        h = h * 31 + Objects.hashCode(gradient);
        h = h * 31 + Objects.hashCode(image);
        h = h * 31 + Objects.hashCode(tile);
        h = h * 31 + Objects.hashCode(material);
        return h * 31 + Objects.hashCode(key);
    }

    @Override
    public String toString() {
        return switch (kind) {
            case COLOUR -> String.format("#%08X", colour);
            case GRADIENT -> "gradient " + space + " " + gradient;
            case IMAGE -> "image " + image + " " + space + (tile == null ? "" : " " + tile);
            case MATERIAL -> "material " + material + (key == null ? "" : " (" + key + ')');
        };
    }
}
