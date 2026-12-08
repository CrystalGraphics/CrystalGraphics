package com.crystalgraphics.text.render;

import com.crystalgraphics.image.CgImage;
import com.crystalgraphics.image.CgImages;
import com.crystalgraphics.image.gpu.CgImageTexture;
import com.crystalgraphics.render.ui.effect.CgEffectPaintQuads;
import com.crystalgraphics.render.ui.effect.CgEffectRamps;

import java.util.WeakHashMap;
import com.crystalgraphics.api.paint.effect.CgEffectPaint;
import com.crystalgraphics.api.material.CgMaterialDefinitions;
import lombok.EqualsAndHashCode;
import lombok.AllArgsConstructor;
import com.crystalgraphics.material.CgMaterialProxy;
import com.crystalgraphics.api.buffer.CgBufferLayout;
import com.crystalgraphics.gpu.resource.CgBufferLifetime;
import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.material.CgMaterialDefinition;
import com.crystalgraphics.api.material.CgMaterialState;
import com.crystalgraphics.api.state.CgDepthState;
import com.crystalgraphics.api.state.CgRenderState;
import com.crystalgraphics.gpu.resource.CgShaderBufferRegistry;
import com.crystalgraphics.gpu.resource.CgUniformBuffer;
import com.crystalgraphics.gpu.staging.CgBufferWriter;
import com.crystalgraphics.gpu.staging.CgStagingBuffer;
import com.crystalgraphics.render.draw.CgInstanceKind;
import com.crystalgraphics.render.draw.CgPipeline;
import com.crystalgraphics.render.precache.CgPipelineList;

import java.util.HashMap;
import java.util.Map;
import com.crystalgraphics.render.shader.CgBindingModel;
import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.api.material.CgMaterialInterface;

/**
 * The instances of {@code text.shader} text draws with: one per tier, screen or world, label form, depth cut,
 * {@link CgTextGamma} and blend, each made once with its keywords, its {@code TextData} and the gradient ramps fixed;
 * and a Text-domain material's, for a layer it paints. Screen text tests no depth: it
 * paints in submit order over whatever the host left there, as a GUI does; world text tests the scene's. Never toggled, so neighbouring glyphs of one atlas and
 * tier stay one canvas run. Any thread; released with the context ({@link #releaseAll}).
 *
 * <pre>{@code
 * CgPipelinePrecache.register("crystalgraphics:world", CgTextMaterials::precache);
 * }</pre>
 */
public final class CgTextMaterials {

    public static final String TEXT_SHADER = "crystalgraphics:shaders/ui/text.shader";

    /** {@code TextData}: the gamma correction and a label depth pass's discard. */
    private static final CgBufferLayout TEXT_DATA_FORMAT = CgBufferLayout
            .builder("TextData", CgBufferLayout.MemoryLayout.STD140)
            .vec4("u_TextGammaSmall")
            .vec4("u_TextGammaLarge")
            .vec4("u_TextGammaRamp")
            // x: the alpha below which a fragment is discarded; 0 but in a label depth pass
            .vec4("u_TextCut")
            .build();

    /** {@code TextData}'s declaration; each instance overrides it with its own bytes. */
    private static final CgUniformBuffer TEXT_DATA_UBO = CgShaderBufferRegistry.get().getOrCreateUboInternal(
            TEXT_DATA_FORMAT, "TextData", CgBindingModel.TEXT_DATA, CgBufferLifetime.FRAME);

    /** The alpha a label's depth pass writes from: half covered, so an antialiased edge stays see-through. */
    static final float DEPTH_PASS_CUT = 0.5f;

    @EqualsAndHashCode
    @AllArgsConstructor
    private static final class Key {
        boolean msdf, screen, label, depthPass;
        CgTextGamma gamma;
        boolean additive, linear;

        Key set(boolean msdf, boolean screen, boolean label, boolean depthPass, CgTextGamma gamma, boolean additive,
                boolean linear) {
            this.msdf = msdf;
            this.screen = screen;
            this.label = label;
            this.depthPass = depthPass;
            this.gamma = gamma;
            this.additive = additive;
            this.linear = linear;
            return this;
        }
    }

    /** What every draw looks a material up with, under the class's monitor: none is made per draw. */
    private static final Key LOOKUP = new Key(false, false, false, false, null, false, false);

    private record PaintKey(CgMaterialDefinition definition, boolean msdf) {
    }

    private record StateKey(CgRenderState state, boolean screen, boolean additive) {
    }

    private static final CgMaterialState SCREEN = CgMaterialState.builder().disableDepthTest().build();
    private static final CgMaterialState ADDITIVE = CgMaterialState.builder().blend(CgBlendMode.ADDITIVE).build();
    private static final CgMaterialState SCREEN_ADDITIVE = CgMaterialState.builder().disableDepthTest()
            .blend(CgBlendMode.ADDITIVE).build();

    private static final Map<Key, CgMaterialInstance> MATERIALS = new HashMap<>();
    private static final Map<PaintKey, CgMaterialInstance> PAINTS = new HashMap<>();
    private static final Map<PaintKey, CgMaterialInstance> PAINT_LABELS = new HashMap<>();
    private static final Map<StateKey, CgRenderState> PAINT_STATES = new HashMap<>();
    /** The paint whose values each instance holds, so an equal one writes nothing and joins its draw. */
    private static final Map<CgMaterialInstance, CgEffectPaint> WRITTEN = new WeakHashMap<>();

    private CgTextMaterials() {
    }

    /** The {@code text} engine token's block ({@code CgEngineBufferRegistry}). */
    public static CgUniformBuffer textData() {
        return TEXT_DATA_UBO;
    }

    /**
     * Names {@code text.shader} in every form a draw takes: on quads and as world labels, bitmap and MSDF, and each
     * state an instance draws under (screen or world, added or over): a state is its own pipeline, which the shader's
     * keyword sets alone do not reach.
     */
    public static void precache(CgPipelineList list) {
        list.add(TEXT_SHADER);
        list.addPass(TEXT_SHADER, CgInstanceKind.QUAD);
        for (boolean msdf : new boolean[]{false, true}) {
            for (boolean screen : new boolean[]{false, true}) {
                for (boolean additive : new boolean[]{false, true}) {
                    list.addPass(of(msdf, screen, CgTextGamma.initial(), additive, false), CgInstanceKind.QUAD);
                }
            }
        }
    }

    /**
     * A canvas glyph's material: {@code msdf} for distance-field atlases, {@code screen} under a screen camera,
     * {@code linear} into a float target, whose fills take the linear-blend correction in place of {@code gamma}.
     */
    public static synchronized CgMaterialInstance of(boolean msdf, boolean screen, CgTextGamma gamma, boolean additive,
                                                     boolean linear) {
        return get(LOOKUP.set(msdf, screen, false, false, linear ? CgTextGamma.NONE : gamma, additive, linear));
    }

    private static final Map<PatternKey, CgMaterialInstance> PATTERNS = new HashMap<>();
    private static final Map<String, CgImage> IMAGES = new HashMap<>();

    private record PatternKey(CgImage image, boolean msdf, boolean screen, CgTextGamma gamma, boolean additive,
                              boolean linear) {
    }

    /** The picture a step paints with, loading at its first ask and kept until the context goes. */
    public static synchronized CgImage image(String path) {
        return IMAGES.computeIfAbsent(path, CgImages::of);
    }

    /** Whether {@code image} shows more than one frame, so what draws it must draw again each frame. */
    public static boolean plays(CgImage image) {
        return image.stream() != null || image.timeline() != null && image.timeline().count() > 1;
    }

    /**
     * As {@link #of}, with {@code image} bound as the picture its quads paint with, its frame the one showing now. Ask
     * in the frame that draws, and only once {@code image} is ready.
     */
    public static synchronized CgMaterialInstance pattern(CgImage image, boolean msdf, boolean screen,
                                                          CgTextGamma gamma, boolean additive, boolean linear) {
        PatternKey key = new PatternKey(image, msdf, screen, linear ? CgTextGamma.NONE : gamma, additive, linear);
        CgMaterialInstance m = PATTERNS.get(key);
        if (m == null) {
            m = create(msdf, screen, false, false, key.gamma(), additive, linear);
            PATTERNS.put(key, m);
        }
        CgImageTexture frames = CgImageTexture.of(image);
        frames.layer();   // a streamed animation uploads the frame showing
        m.sampler("_Pattern", 2, frames.texture());
        m.sampler("_cg_timeline_Pattern", 3, frames.timeline());
        return m;
    }

    /**
     * A UI material's instance for a step it paints on the Text primitive, on {@code msdf} fields (glyphs, pictures);
     * drawn under {@link #paintState}.
     */
    public static synchronized CgMaterialInstance paint(CgMaterialDefinition definition, boolean msdf) {
        CgMaterialDefinitions.used(definition);
        return PAINTS.computeIfAbsent(new PaintKey(definition, msdf), k -> {
            CgMaterialInstance m = CgMaterial.of(definition).keyword("MSDF_MODE", msdf).instance();
            CgMaterialProxy.of(m).overrideBlock(TEXT_DATA_UBO, block(CgTextGamma.initial(), 0f));
            return m;
        });
    }

    /**
     * The state a material's layer draws under: its pipeline's, premultiplied over or added, and untested on a screen,
     * as the built-in instances are. Null when its pipeline is not built yet.
     */
    public static synchronized CgRenderState paintState(CgMaterialInterface material, boolean screen, boolean additive) {
        CgPipeline pipeline = CgMaterialProxy.of(material).pipeline(CgInstanceKind.QUAD);
        if (pipeline == null) return null;
        return PAINT_STATES.computeIfAbsent(new StateKey(pipeline.state(), screen, additive), k -> {
            CgRenderState s = k.state().withBlend((additive ? CgBlendMode.ADDITIVE : CgBlendMode.PREMULTIPLIED).state());
            return screen ? s.withDepth(CgDepthState.NONE) : s;
        });
    }

    /**
     * A retained world label's material; {@code depthPass} discards below half coverage, {@code linear} as {@link #of},
     * {@code additive} for a glow layer.
     */
    static synchronized CgMaterialInstance label(boolean msdf, boolean depthPass, CgTextGamma gamma, boolean linear,
                                                 boolean additive) {
        boolean corrected = linear && !depthPass;
        return get(LOOKUP.set(msdf, false, true, depthPass, corrected ? CgTextGamma.NONE : gamma, additive, corrected));
    }

    /** A Text-domain material's instance for a world label's layer: {@link #paint}'s, {@code WORLD_LABEL} on. */
    static synchronized CgMaterialInstance paintLabel(CgMaterialDefinition definition, boolean msdf) {
        CgMaterialDefinitions.used(definition);
        return PAINT_LABELS.computeIfAbsent(new PaintKey(definition, msdf), k -> {
            CgMaterialInstance m = CgMaterial.of(definition).keyword("MSDF_MODE", msdf).keyword("WORLD_LABEL", true)
                    .instance();
            CgMaterialProxy.of(m).overrideBlock(TEXT_DATA_UBO, block(CgTextGamma.initial(), 0f));
            return m;
        });
    }

    /** The state a world label's material layer draws under, as {@link #paintState} in the world. Null while building. */
    static synchronized CgRenderState labelPaintState(CgMaterialInterface material, boolean additive) {
        CgPipeline pipeline = CgMaterialProxy.of(material).pipeline(CgInstanceKind.OBJECT);
        if (pipeline == null) return null;
        return PAINT_STATES.computeIfAbsent(new StateKey(pipeline.state(), false, additive),
                k -> k.state().withBlend((additive ? CgBlendMode.ADDITIVE : CgBlendMode.PREMULTIPLIED).state()));
    }

    /** Deletes {@code definition}'s paint instances: it is being dropped. */
    public static synchronized void release(CgMaterialDefinition definition) {
        for (boolean msdf : new boolean[] {false, true}) {
            PaintKey key = new PaintKey(definition, msdf);
            CgMaterialInstance paint = PAINTS.remove(key);
            if (paint != null) paint.delete();
            CgMaterialInstance label = PAINT_LABELS.remove(key);
            if (label != null) label.delete();
        }
    }

    /**
     * Writes {@code paint}'s values onto {@code material}, its paint instance. Hold {@code material}'s monitor from here
     * to the draw: documents on their own threads share one.
     */
    public static synchronized void write(CgMaterialInstance material, CgEffectPaint paint) {
        if (!paint.writes() || paint.equals(WRITTEN.get(material))) return;
        WRITTEN.put(material, paint);
        paint.write(material);
    }

    private static synchronized CgMaterialInstance get(Key key) {
        CgMaterialInstance m = MATERIALS.get(key);
        if (m == null) {
            m = create(key.msdf, key.screen, key.label, key.depthPass, key.gamma, key.additive, key.linear);
            MATERIALS.put(new Key(key.msdf, key.screen, key.label, key.depthPass, key.gamma, key.additive, key.linear), m);
        }
        return m;
    }

    private static CgMaterialInstance create(boolean msdf, boolean screen, boolean label, boolean depthPass,
                                             CgTextGamma gamma, boolean additive, boolean linear) {
        CgMaterialState state = screen ? additive ? SCREEN_ADDITIVE : SCREEN : additive ? ADDITIVE : null;
        CgMaterial text = state != null ? CgMaterial.load(TEXT_SHADER, state) : CgMaterial.load(TEXT_SHADER);
        CgMaterialInstance m = text.keyword("MSDF_MODE", msdf).keyword("WORLD_LABEL", label).instance();
        CgMaterialProxy.of(m).overrideBlock(TEXT_DATA_UBO,
                linear ? linearBlock() : block(gamma, depthPass ? DEPTH_PASS_CUT : 0f));
        m.sampler("_Gradients", 1, CgEffectRamps.texture());
        return m;
    }

    private static CgBufferWriter block(CgTextGamma gamma, float cut) {
        CgTextGamma.Level small = gamma.small(), large = gamma.large();
        CgBufferWriter w = new CgBufferWriter(new CgStagingBuffer(TEXT_DATA_FORMAT.getFloatCount()), TEXT_DATA_FORMAT);
        w.beginRecord()
                .vec4("u_TextGammaSmall", small.exponent(), small.contrast(), 1f / small.exponent(), 0f)
                .vec4("u_TextGammaLarge", large.exponent(), large.contrast(), 1f / large.exponent(), 0f)
                .vec4("u_TextGammaRamp", gamma.smallPx(), gamma.largePx(), gamma.isIdentity() ? 0f : 1f, 0f)
                .vec4("u_TextCut", cut, 0f, 0f, 0f);
        return w;
    }

    /** A float target's: fills corrected for its linear blend at the encoding's gamma (text_linear_coverage). */
    private static CgBufferWriter linearBlock() {
        CgBufferWriter w = new CgBufferWriter(new CgStagingBuffer(TEXT_DATA_FORMAT.getFloatCount()), TEXT_DATA_FORMAT);
        w.beginRecord()
                .vec4("u_TextGammaSmall", ENCODING_GAMMA, 0f, 1f / ENCODING_GAMMA, 0f)
                .vec4("u_TextGammaLarge", ENCODING_GAMMA, 0f, 1f / ENCODING_GAMMA, 0f)
                .vec4("u_TextGammaRamp", 0f, 0f, 0f, 1f)
                .vec4("u_TextCut", 0f, 0f, 0f, 0f);
        return w;
    }

    /** sRGB's, near enough: what a blend in the encoded space blends in. */
    private static final float ENCODING_GAMMA = 2.2f;

    /** Drops every instance: the context is going, and the materials with it. */
    public static synchronized void releaseAll() {
        MATERIALS.clear();
        PAINTS.clear();
        PAINT_LABELS.clear();
        PAINT_STATES.clear();
        WRITTEN.clear();
        PATTERNS.clear();
        for (CgImage image : IMAGES.values()) image.release();
        IMAGES.clear();
        CgEffectPaintQuads.releaseAll();
    }
}
