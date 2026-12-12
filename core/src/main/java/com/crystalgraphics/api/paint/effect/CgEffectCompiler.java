package com.crystalgraphics.api.paint.effect;

import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.material.CgMaterialDefinition;
import com.crystalgraphics.api.material.CgMaterialDomain;
import com.crystalgraphics.asset.kind.CgLookKinds;
import com.crystalgraphics.asset.load.CgAssetCompiler;
import com.crystalgraphics.asset.tree.CgAssetData;
import com.crystalgraphics.asset.tree.CgAssetException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import com.crystalgraphics.api.paint.gradient.CgGradient;
import com.crystalgraphics.api.paint.gradient.CgSpread;
import java.util.Map;

/**
 * The {@code crystalgraphics:effect} kind's compiler ({@code ui/effects/}), and the step list any kind writes as
 * {@code effects:} (a text style's own).
 *
 * <pre>{@code
 * # assets/mymod/ui/effects/glowing.yaml
 * _v: 1
 * effects:
 *   - { id: glow, kind: outer_glow, blur: 5, spread: 2, paint: 0xFF30C0FF, blend: additive }
 *   - { id: edge, kind: stroke, width: 3, paint: 0xFF2A1060 }
 *   - { id: fill, kind: fill }
 *   - { id: inner, kind: inner_shadow, offset: [3, 3], blur: 2, paint: 0xC0000000 }
 * }</pre>
 *
 * <pre>{@code
 * CgEffect glowing = CgVfxAssets.ref(CgLookKinds.EFFECT, "mymod:glowing").get();
 * }</pre>
 *
 * <ul>
 *   <li>A step whose {@code enabled} is false is left out; one without a kind, or with a field its kind does not take,
 *       fails at load, naming the asset and the step.</li>
 *   <li>A material paint must be a {@code #domain ui} material.</li>
 * </ul>
 */
public final class CgEffectCompiler {

    /** The effect kind's compiler. */
    public static final CgAssetCompiler<CgEffect> COMPILER = CgEffectCompiler::compile;

    private CgEffectCompiler() {
    }

    /** Registers {@link #COMPILER} as the effect kind's. */
    public static void register() {
        CgAssetCompiler.register(CgLookKinds.EFFECT, COMPILER);
    }

    /** {@code asset}'s effect: its steps resolved over its parent, each material paint compiled. */
    public static CgEffect compile(CgAssetData asset, CgAssetCompiler.Dependencies deps) {
        CgEffect effect = CgEffect.of(steps(asset.resolved().get("effects"), asset.id(), deps));
        // (angle, altitude)
        if (!(asset.resolved().get("light") instanceof List<?> light)) return effect;
        return effect.light(number(light.get(0), CgEffect.LIGHT_ANGLE), number(light.get(1), CgEffect.LIGHT_ALTITUDE));
    }

    /**
     * The steps an {@code effects:} list writes, bottom to top; none for no list.
     *
     * @param id the asset's id, which errors name
     * @throws CgAssetException a step without a kind, a field its kind does not take, or a material that is not a UI
     *                          material, naming the asset and the step
     */
    public static List<CgEffect.Step> steps(Object list, String id, CgAssetCompiler.Dependencies deps) {
        List<CgEffect.Step> out = new ArrayList<>();
        if (!(list instanceof List<?> l)) return out;
        for (Object o : l) {
            Map<?, ?> m = (Map<?, ?>) o;
            if (Boolean.FALSE.equals(m.get("enabled"))) continue;
            String step = String.valueOf(m.get("id"));
            String at = id + ": effects." + step;
            try {
                out.add(step(m, step, at, deps));
            } catch (IllegalArgumentException e) {
                throw new CgAssetException(at + ": " + e.getMessage());
            }
        }
        return out;
    }

    private static CgEffect.Step step(Map<?, ?> m, String id, String at, CgAssetCompiler.Dependencies deps) {
        if (!(m.get("kind") instanceof String kind)) throw new CgAssetException(at + ".kind: a step needs a kind");
        CgEffect.Step.Builder s = switch (kind) {
            case "fill" -> CgEffect.fill(id);
            case "stroke" -> CgEffect.stroke(id);
            case "drop_shadow" -> CgEffect.dropShadow(id);
            case "inner_shadow" -> CgEffect.innerShadow(id);
            case "outer_glow" -> CgEffect.outerGlow(id);
            case "inner_glow" -> CgEffect.innerGlow(id);
            case "bevel_highlight" -> CgEffect.bevelHighlight(id).bevel(bevel(m, at));
            case "bevel_shadow" -> CgEffect.bevelShadow(id).bevel(bevel(m, at));
            case "satin" -> CgEffect.satin(id);
            default -> throw new CgAssetException(at + ".kind: " + kind + " is not a step's kind");
        };
        if (m.containsKey("paint")) s.paint(paint(m.get("paint"), at + ".paint", deps));
        if (m.get("opacity") instanceof Number n) s.opacity(n.floatValue());
        if (m.get("blend") instanceof String v) s.blend(CgBlendMode.valueOf(v.toUpperCase(Locale.ROOT)));
        if (m.get("width") instanceof Number n) s.width(n.floatValue());
        if (m.get("join") instanceof String v) s.join(CgEffect.Join.valueOf(v.toUpperCase(Locale.ROOT)));
        if (m.get("align") instanceof String v) s.align(CgEffect.Align.valueOf(v.toUpperCase(Locale.ROOT)));
        if (m.get("offset") instanceof List<?> o) s.offset(((Number) o.get(0)).floatValue(), ((Number) o.get(1)).floatValue());
        if (m.get("outlined") instanceof Boolean v) s.outlined(v);
        if (m.get("spread") instanceof Number n) s.spread(n.floatValue());
        if (m.get("blur") instanceof Number n) s.blur(n.floatValue());
        if (m.get("stencil") instanceof Boolean v) s.stencil(v);
        if (m.get("contour") instanceof String v) {
            CgContour contour = CgContour.parse(v);
            if (contour == null) throw new CgAssetException(at + ".contour: " + v + " is no preset and no list of points");
            s.contour(contour);
        }
        if (m.get("anti_aliased") instanceof Boolean v) s.contourSmooth(v);
        if (m.get("noise") instanceof Number n) s.noise(n.floatValue());
        if (m.get("distance") instanceof Number n) s.distance(n.floatValue());
        if (m.get("invert") instanceof Boolean v) s.invert(v);
        if (m.get("range") instanceof Number n) s.range(n.floatValue());
        if (m.get("jitter") instanceof Number n) s.jitter(n.floatValue());
        if (m.get("precise") instanceof Boolean v) s.precise(v);
        if (m.get("from_centre") instanceof Boolean v) s.fromCentre(v);
        if (m.get("knockout") instanceof Boolean v) s.knockout(v);
        if (m.get("light") instanceof List<?> l) {
            s.light(number(l.get(0), CgEffect.LIGHT_ANGLE), number(l.get(1), CgEffect.LIGHT_ALTITUDE));
        }
        return s.build();
    }

    private static CgBevel bevel(Map<?, ?> m, String at) {
        CgBevel.Style style = m.get("style") instanceof String v
                ? CgBevel.Style.valueOf(v.toUpperCase(Locale.ROOT)) : CgBevel.Style.INNER;
        return new CgBevel(style, !Boolean.TRUE.equals(m.get("chisel")), number(m.get("depth"), 1f),
                number(m.get("size"), 4f), !Boolean.TRUE.equals(m.get("down")), number(m.get("soften"), 0f),
                curve(m, "gloss", at), curve(m, "profile", at));
    }

    private static CgContour curve(Map<?, ?> m, String key, String at) {
        if (!(m.get(key) instanceof String v)) return null;
        CgContour contour = CgContour.parse(v);
        if (contour == null) throw new CgAssetException(at + "." + key + ": " + v + " is no preset and no list of points");
        return contour;
    }

    private static CgEffectPaint.Space space(String name) {
        return CgEffectPaint.Space.valueOf(name.toUpperCase(Locale.ROOT));
    }

    private static float number(Object value, float otherwise) {
        return value instanceof Number n ? n.floatValue() : otherwise;
    }

    /** {@code shape} and its {@code geometry} ({@link CgGradient#geometry}); a linear one may give its CSS {@code angle}. */
    private static CgGradient shape(Map<?, ?> g) {
        CgGradient.Shape shape = g.get("shape") instanceof String s
                ? CgGradient.Shape.valueOf(s.toUpperCase(Locale.ROOT)) : CgGradient.Shape.LINEAR;
        List<?> v = g.get("geometry") instanceof List<?> l ? l : List.of();
        float angle = number(g.get("angle"), 180f);
        float a = v.size() > 0 ? number(v.get(0), 0f) : shape == CgGradient.Shape.LINEAR
                || shape == CgGradient.Shape.REFLECTED ? angle : 0.5f;
        float b = v.size() > 1 ? number(v.get(1), 0f) : 0.5f;
        float c = v.size() > 2 ? number(v.get(2), 0f) : shape == CgGradient.Shape.CONIC ? 0f : 0.5f;
        float d = v.size() > 3 ? number(v.get(3), 0f) : 0.5f;
        return switch (shape) {
            case LINEAR -> CgGradient.linear(a);
            case REFLECTED -> CgGradient.reflected(a);
            case RADIAL -> CgGradient.radial(a, b, c, d);
            case DIAMOND -> CgGradient.diamond(a, b, c, d);
            case CONIC -> CgGradient.conic(a, b, c);
            case TWO_POINT -> CgGradient.between(a, b, c, d);
            case FOCAL -> throw new IllegalArgumentException("a layer effect's paint draws no focal gradient");
        };
    }

    private static CgEffectPaint paint(Object p, String at, CgAssetCompiler.Dependencies deps) {
        if (p instanceof Number n) return CgEffectPaint.colour((int) n.longValue());
        Map<?, ?> m = (Map<?, ?>) p;
        if (m.get("material") instanceof String material) {
            if (!(deps.definition(CgLookKinds.MATERIAL, material) instanceof CgMaterialDefinition d)) {
                throw new CgAssetException(at + ": material " + material + " did not compile");
            }
            d.requireDomain(CgMaterialDomain.UI, at);
            return CgEffectPaint.material(material).resolved(d);
        }
        if (m.get("image") instanceof Map<?, ?> i) {
            CgEffectPaint paint = CgEffectPaint.image((String) i.get("path"));
            if (i.get("space") instanceof String s) paint = paint.spanning(space(s));
            if (i.get("scale") != null || i.get("angle") != null || i.get("phase") != null) {
                List<?> phase = i.get("phase") instanceof List<?> l ? l : List.of(0, 0);
                paint = paint.tiled(number(i.get("scale"), 1f), number(i.get("angle"), 0f), number(phase.get(0), 0f),
                        number(phase.get(1), 0f));
            }
            return Boolean.TRUE.equals(i.get("canvas")) ? paint.fixedToCanvas() : paint;
        }
        Map<?, ?> g = (Map<?, ?>) m.get("gradient");
        CgEffectPaint.Space space = g.get("space") instanceof String s ? space(s) : CgEffectPaint.Space.GLYPH;
        List<?> stops = (List<?>) g.get("stops");
        float[] t = new float[stops.size()];
        int[] c = new int[stops.size()];
        for (int i = 0; i < t.length; i++) {
            List<?> stop = (List<?>) stops.get(i);
            if (stop.size() != 2) throw new CgAssetException(at + ".gradient.stops[" + i + "]: a stop is [t, colour]");
            t[i] = ((Number) stop.get(0)).floatValue();
            c[i] = (int) ((Number) stop.get(1)).longValue();
        }
        CgGradient shape = shape(g);
        if (g.get("spread") instanceof String s) shape = shape.spread(CgSpread.valueOf(s.toUpperCase(Locale.ROOT)));
        if (g.get("dither") instanceof Boolean d) shape = shape.dither(d);
        return CgEffectPaint.gradient(space, shape.stops(t, c));
    }
}
