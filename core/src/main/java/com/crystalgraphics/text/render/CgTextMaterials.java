package com.crystalgraphics.text.render;

import com.crystalgraphics.gpu.resource.CgTextureManager;
import com.crystalgraphics.gpu.resource.CgTexture2DArray;
import com.crystalgraphics.storage.web.CgDataUrl;
import com.crystalgraphics.svg.SvgPicture;
import com.crystalgraphics.api.canvas.CgVectorTiles;
import com.crystalgraphics.api.state.CgBlendState;
import javax.annotation.Nullable;
import java.util.Iterator;
import java.util.EnumMap;
import com.crystalgraphics.media.image.CgImage;
import com.crystalgraphics.media.image.CgImages;
import com.crystalgraphics.media.image.gpu.CgImageTexture;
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
        CgBlendMode blend;
        boolean linear;

        Key set(boolean msdf, boolean screen, boolean label, boolean depthPass, CgTextGamma gamma, CgBlendMode blend,
                boolean linear) {
            this.msdf = msdf;
            this.screen = screen;
            this.label = label;
            this.depthPass = depthPass;
            this.gamma = gamma;
            this.blend = blend;
            this.linear = linear;
            return this;
        }
    }

    /** What every draw looks a material up with, under the class's monitor: none is made per draw. */
    private static final Key LOOKUP = new Key(false, false, false, false, null, null, false);

    private record PaintKey(CgMaterialDefinition definition, boolean msdf, CgBlendMode behind) {
    }

    private record StateKey(CgRenderState state, boolean screen, CgBlendMode blend) {
    }

    private static final CgMaterialState SCREEN = CgMaterialState.builder().disableDepthTest().build();
    /** Each mode's state, on a screen and in the world. */
    private static final Map<CgBlendMode, CgMaterialState> SCREEN_STATES = new EnumMap<>(CgBlendMode.class);
    private static final Map<CgBlendMode, CgMaterialState> WORLD_STATES = new EnumMap<>(CgBlendMode.class);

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
                // One program serves every mode that reads what is behind, so one of them names them all
                for (CgBlendMode blend : new CgBlendMode[]{CgBlendMode.ALPHA, CgBlendMode.ADDITIVE, CgBlendMode.SCREEN,
                        CgBlendMode.MULTIPLY}) {
                    list.addPass(of(msdf, screen, CgTextGamma.initial(), blend, false), CgInstanceKind.QUAD);
                }
            }
        }
    }

    /**
     * A canvas glyph's material: {@code msdf} for distance-field atlases, {@code screen} under a screen camera,
     * {@code linear} into a float target, whose fills take the linear-blend correction in place of {@code gamma}.
     */
    public static synchronized CgMaterialInstance of(boolean msdf, boolean screen, CgTextGamma gamma, CgBlendMode blend,
                                                     boolean linear) {
        return get(LOOKUP.set(msdf, screen, false, false, linear ? CgTextGamma.NONE : gamma, blend, linear));
    }

    private static final Map<PatternKey, CgMaterialInstance> PATTERNS = new HashMap<>();
    private static final Map<String, CgImage> IMAGES = new HashMap<>();

    private record PatternKey(Object picture, boolean msdf, boolean screen, CgTextGamma gamma, CgBlendMode blend,
                              boolean linear) {
    }

    /** The picture a step paints with, loading at its first ask and kept until the context goes. */
    public static synchronized CgImage image(String path) {
        return IMAGES.computeIfAbsent(path, CgImages::of);
    }

    /** Whether a picture paint's file is a vector drawing, sampled from a tile of its own ({@link #tile}). */
    public static boolean vector(String path) {
        if (CgDataUrl.is(path)) return SvgPicture.named(path);
        int end = path.length();
        for (int i = 0; i < path.length(); i++) {
            if (path.charAt(i) == '?' || path.charAt(i) == '#') {
                end = i;
                break;
            }
        }
        return path.regionMatches(true, Math.max(0, end - 4), ".svg", 0, 4);
    }

    /**
     * The tile a vector {@code paint} samples at {@code pixels} device pixels a unit; null until its file is read and its
     * tile drawn.
     */
    @Nullable
    public static CgTexture2DArray tile(CgEffectPaint paint, float pixels) {
        SvgPicture svg = SvgPicture.of(paint.image());
        if (svg == null) return null;
        float scale = (paint.tile() == null ? 1f : paint.tile().scale()) * pixels;
        return CgVectorTiles.of(svg, Math.round(svg.width() * scale), Math.round(svg.height() * scale));
    }

    /** As {@link #pattern(CgImage, boolean, boolean, CgTextGamma, CgBlendMode, boolean)}, with a vector tile. */
    public static synchronized CgMaterialInstance pattern(CgTexture2DArray tile, boolean msdf, boolean screen,
                                                          CgTextGamma gamma, CgBlendMode blend, boolean linear) {
        PatternKey key = new PatternKey(tile, msdf, screen, linear ? CgTextGamma.NONE : gamma, blend, linear);
        CgMaterialInstance m = PATTERNS.get(key);
        if (m == null) {
            m = create(msdf, screen, false, false, key.gamma(), blend, linear);
            m.sampler("_Pattern", 2, tile);
            // One layer, so whichever frame a table names is it: any 2D texture stands for the table
            m.sampler("_cg_timeline_Pattern", 3, CgTextureManager.get().getFallback());
            PATTERNS.put(key, m);
        }
        return m;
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
                                                          CgTextGamma gamma, CgBlendMode blend, boolean linear) {
        PatternKey key = new PatternKey(image, msdf, screen, linear ? CgTextGamma.NONE : gamma, blend, linear);
        CgMaterialInstance m = PATTERNS.get(key);
        if (m == null) {
            m = create(msdf, screen, false, false, key.gamma(), blend, linear);
            PATTERNS.put(key, m);
        }
        CgImageTexture frames = CgImageTexture.of(image);
        frames.layer();   // a streamed animation uploads the frame showing
        m.sampler("_Pattern", 2, frames.texture());
        m.sampler("_cg_timeline_Pattern", 3, frames.timeline());
        return m;
    }

    /**
     * A UI material's instance for a step it paints on the Effect primitive, on {@code msdf} fields (glyphs, pictures);
     * drawn under {@link #paintState} of the same {@code blend}.
     */
    public static synchronized CgMaterialInstance paint(CgMaterialDefinition definition, boolean msdf, CgBlendMode blend) {
        CgMaterialDefinitions.used(definition);
        return PAINTS.computeIfAbsent(new PaintKey(definition, msdf, behind(blend)), k -> {
            CgMaterialInstance m = CgMaterial.of(blended(definition, k.behind())).keyword("MSDF_MODE", msdf).instance();
            CgMaterialProxy.of(m).overrideBlock(TEXT_DATA_UBO, block(CgTextGamma.initial(), 0f));
            return m;
        });
    }

    /**
     * The state a material's layer draws under: its pipeline's, premultiplied over or added, and untested on a screen,
     * as the built-in instances are. Null when its pipeline is not built yet.
     */
    public static synchronized CgRenderState paintState(CgMaterialInterface material, boolean screen, CgBlendMode blend) {
        CgPipeline pipeline = CgMaterialProxy.of(material).pipeline(CgInstanceKind.QUAD);
        if (pipeline == null) return null;
        return PAINT_STATES.computeIfAbsent(new StateKey(pipeline.state(), screen, blend), k -> {
            CgRenderState s = k.state().withBlend(overState(k.blend()));
            return screen ? s.withDepth(CgDepthState.NONE) : s;
        });
    }

    /**
     * A retained world label's material; {@code depthPass} discards below half coverage, {@code linear} as {@link #of},
     * under its layer's {@code blend}.
     */
    static synchronized CgMaterialInstance label(boolean msdf, boolean depthPass, CgTextGamma gamma, boolean linear,
                                                 CgBlendMode blend) {
        boolean corrected = linear && !depthPass;
        return get(LOOKUP.set(msdf, false, true, depthPass, corrected ? CgTextGamma.NONE : gamma, blend, corrected));
    }

    /** A Text-domain material's instance for a world label's layer: {@link #paint}'s, {@code WORLD_LABEL} on. */
    static synchronized CgMaterialInstance paintLabel(CgMaterialDefinition definition, boolean msdf, CgBlendMode blend) {
        CgMaterialDefinitions.used(definition);
        return PAINT_LABELS.computeIfAbsent(new PaintKey(definition, msdf, behind(blend)), k -> {
            CgMaterialInstance m = CgMaterial.of(blended(definition, k.behind())).keyword("MSDF_MODE", msdf)
                    .keyword("WORLD_LABEL", true)
                    .instance();
            CgMaterialProxy.of(m).overrideBlock(TEXT_DATA_UBO, block(CgTextGamma.initial(), 0f));
            return m;
        });
    }

    /** The state a world label's material layer draws under, as {@link #paintState} in the world. Null while building. */
    static synchronized CgRenderState labelPaintState(CgMaterialInterface material, CgBlendMode blend) {
        CgPipeline pipeline = CgMaterialProxy.of(material).pipeline(CgInstanceKind.OBJECT);
        if (pipeline == null) return null;
        return PAINT_STATES.computeIfAbsent(new StateKey(pipeline.state(), false, blend),
                k -> k.state().withBlend(overState(k.blend())));
    }

    /** A step's colour comes out premultiplied, so "over" is that; a mode that reads what is behind is over too. */
    private static CgBlendState overState(CgBlendMode blend) {
        return blend == CgBlendMode.ALPHA || blend.readsBehind() ? CgBlendMode.PREMULTIPLIED.state() : blend.state();
    }

    /** What of {@code blend} a paint material's program depends on: null where the render state alone does it. */
    @Nullable
    private static CgBlendMode behind(CgBlendMode blend) {
        return blend.readsBehind() ? blend : null;
    }

    private static CgMaterialDefinition blended(CgMaterialDefinition definition, @Nullable CgBlendMode blend) {
        if (blend == null) return definition;
        return CgMaterialDefinitions.derive(definition,
                Map.of("state", Map.of("BlendMode", CgMaterialDefinitions.blendName(blend))));
    }

    /** Deletes {@code definition}'s paint instances: it is being dropped. */
    public static synchronized void release(CgMaterialDefinition definition) {
        drop(PAINTS, definition);
        drop(PAINT_LABELS, definition);
    }

    private static void drop(Map<PaintKey, CgMaterialInstance> paints, CgMaterialDefinition definition) {
        for (Iterator<Map.Entry<PaintKey, CgMaterialInstance>> it = paints.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<PaintKey, CgMaterialInstance> e = it.next();
            if (e.getKey().definition() != definition) continue;
            e.getValue().delete();
            it.remove();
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
            m = create(key.msdf, key.screen, key.label, key.depthPass, key.gamma, key.blend, key.linear);
            MATERIALS.put(new Key(key.msdf, key.screen, key.label, key.depthPass, key.gamma, key.blend, key.linear), m);
        }
        return m;
    }

    private static CgMaterialInstance create(boolean msdf, boolean screen, boolean label, boolean depthPass,
                                             CgTextGamma gamma, CgBlendMode blend, boolean linear) {
        CgMaterialState state = state(screen, blend);
        CgMaterial text = state != null ? CgMaterial.load(TEXT_SHADER, state) : CgMaterial.load(TEXT_SHADER);
        CgMaterialInstance m = text.keyword("MSDF_MODE", msdf).keyword("WORLD_LABEL", label).instance();
        CgMaterialProxy.of(m).overrideBlock(TEXT_DATA_UBO,
                linear ? linearBlock() : block(gamma, depthPass ? DEPTH_PASS_CUT : 0f));
        m.sampler("_Gradients", 1, CgEffectRamps.texture());
        return m;
    }

    /** Null for the shader's own: over, tested against the scene's depth. */
    @Nullable
    private static CgMaterialState state(boolean screen, CgBlendMode blend) {
        if (blend == CgBlendMode.ALPHA) return screen ? SCREEN : null;
        return (screen ? SCREEN_STATES : WORLD_STATES).computeIfAbsent(blend, b -> {
            var state = CgMaterialState.builder().blend(b);
            return screen ? state.disableDepthTest().build() : state.build();
        });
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
