package com.crystalgraphics.api.paint.effect;

import com.crystalgraphics.api.material.CgMaterialDefinition;
import com.crystalgraphics.api.material.CgMaterialDomain;
import com.crystalgraphics.asset.kind.CgLookKinds;
import com.crystalgraphics.asset.load.CgAssetCompiler;
import com.crystalgraphics.asset.tree.CgAssetData;
import com.crystalgraphics.asset.tree.CgAssetException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
        return CgEffect.of(steps(asset.resolved().get("effects"), asset.id(), deps));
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
            default -> throw new CgAssetException(at + ".kind: " + kind + " is not a step's kind");
        };
        if (m.containsKey("paint")) s.paint(paint(m.get("paint"), at + ".paint", deps));
        if (m.get("opacity") instanceof Number n) s.opacity(n.floatValue());
        if (m.get("blend") instanceof String v) s.blend(CgEffect.Blend.valueOf(v.toUpperCase(Locale.ROOT)));
        if (m.get("width") instanceof Number n) s.width(n.floatValue());
        if (m.get("join") instanceof String v) s.join(CgEffect.Join.valueOf(v.toUpperCase(Locale.ROOT)));
        if (m.get("align") instanceof String v) s.align(CgEffect.Align.valueOf(v.toUpperCase(Locale.ROOT)));
        if (m.get("offset") instanceof List<?> o) s.offset(((Number) o.get(0)).floatValue(), ((Number) o.get(1)).floatValue());
        if (m.get("outlined") instanceof Boolean v) s.outlined(v);
        if (m.get("spread") instanceof Number n) s.spread(n.floatValue());
        if (m.get("blur") instanceof Number n) s.blur(n.floatValue());
        if (m.get("stencil") instanceof Boolean v) s.stencil(v);
        return s.build();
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
        Map<?, ?> g = (Map<?, ?>) m.get("gradient");
        CgEffectPaint.Space space = g.get("space") instanceof String s
                ? CgEffectPaint.Space.valueOf(s.toUpperCase(Locale.ROOT)) : CgEffectPaint.Space.GLYPH;
        float angle = g.get("angle") instanceof Number n ? n.floatValue() : 90f;
        List<?> stops = (List<?>) g.get("stops");
        float[] t = new float[stops.size()];
        int[] c = new int[stops.size()];
        for (int i = 0; i < t.length; i++) {
            List<?> stop = (List<?>) stops.get(i);
            if (stop.size() != 2) throw new CgAssetException(at + ".gradient.stops[" + i + "]: a stop is [t, colour]");
            t[i] = ((Number) stop.get(0)).floatValue();
            c[i] = (int) ((Number) stop.get(1)).longValue();
        }
        return CgEffectPaint.gradient(space, angle, t, c);
    }
}
