package com.crystalgraphics.api.material;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import javax.annotation.Nullable;

import com.crystalgraphics.api.state.CgCullState;
import com.crystalgraphics.api.texture.CgSampler;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.asset.kind.CgLookKinds;
import com.crystalgraphics.asset.tree.CgAssetData;
import com.crystalgraphics.asset.tree.CgBinaryAsset;
import com.crystalgraphics.asset.tree.CgAssetException;
import com.crystalgraphics.material.shader.CgShaderSpec;
import com.crystalgraphics.object.CgType;
import com.crystalgraphics.object.validate.CgValidation;
import com.github.bsideup.jabel.Desugar;

/**
 * A {@code material} asset compiled: its parent chain merged, its archetype's names checked, and split into what
 * changes its programs (the {@link CgMaterialPermutation}) and what does not (constants, textures, render state). What
 * the renderers draw a material from; compiled on a worker by {@link CgMaterialDefinitions}.
 *
 * <pre>{@code
 * CgMaterialDefinitions.register();                                       // once, at init
 * CgAssetLoad load = pipeline.request(CgLookKinds.MATERIAL, "kakarot_kit:Art/EFF/e/cmn/M_Glow");
 * CgMaterialDefinition glow = (CgMaterialDefinition) load.definition();   // once COMPILED
 * glow.permutation();            // its programs' key: shared with its parent when it overrides only values
 * glow.constants().get("_Glow"); // the values, the parent's under the child's
 * glow.rows().slot("_Color");    // where a bind writes it per draw
 * }</pre>
 *
 * @param id          its asset id
 * @param parent      its parent's id, null for a root
 * @param permutation what changes its programs
 * @param constants   numeric {@code values}, each padded to its property's floats
 * @param forms       {@code values} given as a value form ({@code bind}, {@code curve}, ...): not constants
 * @param textures    {@code textures}, by sampler property
 * @param rows        its archetype's row layout
 * @param draw        its state's fields that are pipeline state, not program
 * @param order       its order among its effect's draws
 * @param sortLayer   the world renderer's sort layer
 * @param post        its root's {@code post} block, null when it is not a post material
 * @param domain      where it is drawn: its archetype's
 * @param shading     the shading model it names, null for its archetype's own
 * @param distortion  whether its archetype has a Distortion pass: it bends what is drawn before it
 * @param tube        the tube geometry its archetype needs on a tube slot ({@code "Tube"}), null for the chunked tube
 * @param usage       what draws it ({@code usage}): static mesh where its file lists none
 * @param resolved    the asset it was compiled from, its parent chain merged: what a derived child is merged over
 */
@Desugar
public record CgMaterialDefinition(String id, @Nullable String parent, CgMaterialPermutation permutation,
                                   Map<String, float[]> constants, Map<String, Object> forms,
                                   Map<String, Texture> textures, CgMaterialRowLayout rows, Draw draw, int order,
                                   String sortLayer, @Nullable Map<Object, Object> post, CgMaterialDomain domain,
                                   @Nullable CgShadingModel shading, boolean distortion,
                                   @Nullable CgShaderSpec.Tube tube, Set<CgMaterialUsage> usage,
                                   Map<Object, Object> resolved) {

    /**
     * A material written in Java: the same tree its file holds, compiled by the same compiler.
     *
     * <pre>{@code
     * CgMaterialDefinition glow = CgMaterialDefinition.of("mymod:materials/glow", "mymod:shaders/fx/soft.shader")
     *         .blend(CgBlendMode.ADDITIVE).twoSided()
     *         .keyword("SOFT")
     *         .color("_Color", 0xFFFF8A20, 2f)                                   // rgb times 2: past white
     *         .value("_Speed", 1.5f)
     *         .texture("_MainTex", "mymod:textures/fx/noise.png", CgSampler.Filter.BILINEAR, CgSampler.Address.WRAP)
     *         .build();
     * Map<String, Object> file = builder.tree();   // what CgAssetYaml writes as its file
     * }</pre>
     *
     * <ul>
     *   <li>A name its shader does not declare fails at {@link Builder#build()}, as the file would at load.</li>
     *   <li>{@link Builder#masked(float)} is a blend of its own: it clips at the threshold and writes depth there.</li>
     * </ul>
     */
    public static Builder of(String id, String shader) {
        return new Builder(id, shader);
    }

    /**
     * Its render state: its permutation's blend and clip, and its {@link Draw}'s cull and depth write over the
     * archetype's.
     *
     * <pre>{@code
     * CgMaterial m = CgMaterial.newInstance(definition.permutation().shader(), definition.state());
     * }</pre>
     */
    public CgMaterialState state() {
        CgMaterialState p = permutation.state();
        CgMaterialState.Builder b = CgMaterialState.builder();
        if (p.blend() != null) b.blend(p.blend());
        if (!p.depthTested()) b.disableDepthTest();
        if (p.clip()) b.clip();
        else if (draw.depthWrite() != null) b.depthWrite(draw.depthWrite());
        else if (p.depthWrite() != null) b.depthWrite(p.depthWrite());
        if (draw.cull() != null) b.cull(draw.cull());
        if (draw.translucencyPass() != null) b.translucencyPass(draw.translucencyPass());
        return b.build();
    }

    /**
     * Checks it is drawn where {@code who} draws it.
     *
     * <pre>{@code
     * definition.requireDomain(CgMaterialDomain.SURFACE, "renderer sprite of emitter kakarot_kit:sparks");   // at load
     * }</pre>
     *
     * @throws CgAssetException naming both when its domain is another
     */
    public void requireDomain(CgMaterialDomain expected, String who) {
        if (domain != expected) {
            throw new CgAssetException(who + " draws " + id + " as a " + expected.name().toLowerCase(Locale.ROOT)
                    + " material, but it is a " + domain.name().toLowerCase(Locale.ROOT) + " material ("
                    + permutation.shader() + ")");
        }
    }

    /**
     * A texture binding: a {@code textures} asset's id, or a texture made in code, and the sampler it is read with.
     *
     * @param texture its texture asset's id; null where {@code made} is the texture
     * @param made    a texture made in code, or made at its first bind; null for an asset
     * @param sampler its {@code sampler} block, null for the texture's own
     */
    @Desugar
    public record Texture(@Nullable String texture, @Nullable Supplier<? extends CgTexture> made,
                          @Nullable Map<Object, Object> sampler) {

        /** The texture it binds: the one made in code, else the registry's of {@code texture}. */
        public CgTexture resolve() {
            return made != null ? made.get() : CgMaterialRegistry.texture(texture);
        }

        /** What it binds, for a message: its id, or the texture made in code. */
        public String describe() {
            return made != null ? "a texture made in code" : texture;
        }
    }

    /** A texture made in code at its first bind, held in a material's tree where a file holds its path. */
    static final class MadeTexture implements CgBinaryAsset, Supplier<CgTexture> {
        private final Supplier<? extends CgTexture> make;
        @Nullable private volatile CgTexture texture;

        MadeTexture(Supplier<? extends CgTexture> make) {
            this.make = Objects.requireNonNull(make, "texture");
        }

        @Override
        public CgTexture get() {
            CgTexture t = texture;
            if (t == null) {
                synchronized (this) {
                    if ((t = texture) == null) texture = t = Objects.requireNonNull(make.get(), "made texture");
                }
            }
            return t;
        }
    }

    /**
     * The state fields that never change a program: applied per pass ({@link CgMaterialState#onPass}). Null is the
     * archetype's own.
     *
     * @param cull       the faces it culls, from {@code Faces}: {@code Front} culls {@link CgCullState#BACK},
     *                   {@code Back} culls {@link CgCullState#FRONT}, {@code Both} is {@link CgCullState#NONE}
     * @param depthWrite {@code DepthWrite}
     * @param maskClip   {@code MaskClip}: a masked material's threshold
     * @param translucencyPass {@code TranslucencyPass}: where its translucent draws are laid over the scene, null its
     *                         shader's
     */
    @Desugar
    public record Draw(@Nullable CgCullState cull, @Nullable Boolean depthWrite, @Nullable Float maskClip,
                       @Nullable CgTranslucencyPass translucencyPass) {
    }

    /** Whether it draws with {@code other}'s programs: the same permutation. */
    public boolean sharesProgramsWith(CgMaterialDefinition other) {
        return permutation == other.permutation;
    }

    /** How {@code property} reaches a draw from this material alone: its {@code bind} form's route, else a constant. */
    public CgMaterialRoute route(String property) {
        Object form = forms.get(property);
        if (form instanceof Map && ((Map<?, ?>) form).get("bind") instanceof String) {
            return CgMaterialRoute.of((String) ((Map<?, ?>) form).get("bind"));
        }
        return CgMaterialRoute.CONSTANT;
    }

    /**
     * {@code property}'s first vec4 in a draw's row, for {@code who} keying it per draw: a track, a renderer's bind.
     *
     * <pre>{@code
     * int at = definition.requireRow("_Glow", "track glow of sequence kakarot_kit:moves/kamehameha");   // at load
     * }</pre>
     *
     * @throws CgAssetException naming both when its archetype cannot read it per draw (no {@code PerDrawValues On}, a
     *                          sampler, an int): a track keying it would move nothing
     */
    public int requireRow(String property, String who) {
        int slot = rows.slot(property);
        if (slot < 0) {
            throw new CgAssetException(who + " keys " + property + " of " + id + ", which " + permutation.shader()
                    + " cannot read per draw: only a number, vector or colour of a shader setting PerDrawValues On"
                    + " is a row property; its row properties are " + rows.properties());
        }
        return slot;
    }

    /**
     * Checks {@code who} may draw it as {@code usage}, and answers the keyword its program is compiled with for it.
     *
     * <pre>{@code
     * String keyword = definition.requireUsage(CgMaterialUsage.SPRITES, "renderer r1 of emitter mymod:sparks");   // at load
     * CgMaterialRegistry.get().getOrCreate(definition, keyword);
     * }</pre>
     *
     * @throws CgAssetException naming both when its file does not list the usage: Unreal draws such a material as its
     *                          default one, which here would be a construct playing as something else
     */
    @Nullable
    public String requireUsage(CgMaterialUsage usage, String who) {
        if (!this.usage.contains(usage)) {
            throw new CgAssetException(who + " draws " + id + " as " + usage.fileName() + ", which its usage " + usages()
                    + " does not list");
        }
        return usage.keyword();
    }

    private List<String> usages() {
        List<String> names = new ArrayList<>();
        for (CgMaterialUsage u : usage) names.add(u.fileName());
        return names;
    }

    /** Writes a material's tree and compiles it: see {@link CgMaterialDefinition#of}. */
    public static final class Builder {
        private final String id, shader;
        private final Map<String, Object> state = new LinkedHashMap<>(), values = new LinkedHashMap<>(),
                textures = new LinkedHashMap<>();
        private final List<String> keywords = new ArrayList<>();
        private final Map<String, Object> layers = new LinkedHashMap<>();
        private final List<String> usage = new ArrayList<>();
        private Integer order;
        private String sortLayer;

        private Builder(String id, String shader) {
            this.id = id;
            this.shader = shader;
        }

        /** {@code BlendMode}: how it blends, Unreal's blend mode. */
        public Builder blend(CgBlendMode blend) {
            state.put("BlendMode", CgMaterialDefinitions.BLEND_MODES.get(blend));
            return this;
        }

        /** {@code BlendMode Masked} and its {@code MaskClip}: opaque where its opacity mask reaches {@code clip}. */
        public Builder masked(float clip) {
            state.put("BlendMode", "Masked");
            state.put("MaskClip", clip);
            return this;
        }

        /** {@code Faces Both}: Unreal's two-sided. */
        public Builder twoSided() {
            return cull(CgCullState.NONE);
        }

        /** {@code Faces}, as the faces it culls: {@link CgCullState#BACK}, {@link CgCullState#FRONT} or none. */
        public Builder cull(CgCullState cull) {
            state.put("Faces", cull == CgCullState.NONE ? "Both" : cull == CgCullState.FRONT ? "Back" : "Front");
            return this;
        }

        /** {@code DepthTest}: off draws it over everything, a translucent blend's only. */
        public Builder depthTest(boolean test) {
            state.put("DepthTest", test);
            return this;
        }

        /** {@code DepthWrite}, over its blend's own. */
        public Builder depthWrite(boolean write) {
            state.put("DepthWrite", write);
            return this;
        }

        /** {@code TranslucencyPass}: where its translucent draws are laid over the scene, later than its shader's. */
        public Builder translucencyPass(CgTranslucencyPass pass) {
            state.put("TranslucencyPass", pass.formatName());
            return this;
        }

        /** {@code ShadingModel}: one of {@link CgShadingModels}' models, the engine's or a kit's. */
        public Builder shading(CgShadingModel model) {
            state.put("ShadingModel", CgMaterialDefinitions.shadingName(model));
            return this;
        }

        /** What draws it, each a program variant: static mesh where none is given. */
        public Builder usage(CgMaterialUsage... usages) {
            for (CgMaterialUsage u : usages) usage.add(u.fileName());
            return this;
        }

        /**
         * A layer slot's choice: one of the layers its shader's {@code Layers { }} names for it, or {@code hidden} for any
         * slot but the first.
         *
         * <pre>{@code
         * CgMaterialDefinition.of("mymod:materials/wet_rock", "mymod:shaders/rock.shader").layer("Moss", "wet_moss").build();
         * }</pre>
         */
        public Builder layer(String slot, String choice) {
            layers.put(slot, choice);
            return this;
        }

        /** A keyword its shader declares ({@code Keywords { }}). */
        public Builder keyword(String keyword) {
            keywords.add(keyword);
            return this;
        }

        /** A number or vector property's value: one float, or as many as the property holds. */
        public Builder value(String property, float... v) {
            if (v.length == 1) {
                values.put(property, (double) v[0]);
            } else {
                List<Object> list = new ArrayList<>(v.length);
                for (float f : v) list.add((double) f);
                values.put(property, list);
            }
            return this;
        }

        /**
         * A colour or vec4 property's value as CSS writes it, as a file's {@code values:} may: {@code "gold"},
         * {@code "#ff880080"}, {@code "oklch(0.8 0.2 330)"}. Its numbers as written, converted to no colour space.
         */
        public Builder value(String property, String colour) {
            values.put(property, colour);
            return this;
        }

        /** A colour property's value, {@code 0xAARRGGBB}. */
        public Builder color(String property, int argb) {
            return color(property, argb, 1f);
        }

        /** A colour property's value, {@code 0xAARRGGBB}, its rgb times {@code intensity}. */
        public Builder color(String property, int argb, float intensity) {
            return value(property, (argb >> 16 & 0xFF) / 255f * intensity, (argb >> 8 & 0xFF) / 255f * intensity,
                    (argb & 0xFF) / 255f * intensity, (argb >>> 24) / 255f);
        }

        /** A sampler property's texture asset, by id, sampled as the texture says. */
        public Builder texture(String property, String texture) {
            return bindTexture(property, texture);
        }

        /** A sampler property's texture asset, by id, sampled with {@code filter} and {@code address} on every axis. */
        public Builder texture(String property, String texture, CgSampler.Filter filter, CgSampler.Address address) {
            return sampled(bindTexture(property, texture), property, filter, address);
        }

        /**
         * A sampler property's texture made in code, held as it is (a frame array, a lookup table, a render target).
         * Its kind must be the sampler's: a {@code sampler2DArray} takes a {@code CgTexture2DArray}. A material holding
         * one cannot be written to a file.
         */
        public Builder texture(String property, CgTexture texture) {
            return bindTexture(property, Objects.requireNonNull(texture, "texture"));
        }

        /** A sampler property's texture made in code, sampled with {@code filter} and {@code address} on every axis. */
        public Builder texture(String property, CgTexture texture, CgSampler.Filter filter, CgSampler.Address address) {
            return sampled(texture(property, texture), property, filter, address);
        }

        /**
         * A sampler property's texture made in code at its first bind, so a material declared in common code makes
         * nothing on a dedicated server: {@code texture("_Colormap", colormap::texture)}.
         */
        public Builder texture(String property, Supplier<? extends CgTexture> texture) {
            return bindTexture(property, new MadeTexture(texture));
        }

        private Builder bindTexture(String property, Object texture) {
            Map<String, Object> binding = new LinkedHashMap<>();
            binding.put("texture", texture);
            textures.put(property, binding);
            return this;
        }

        private Builder sampled(Builder b, String property, CgSampler.Filter filter, CgSampler.Address address) {
            Map<String, Object> sampler = new LinkedHashMap<>();
            sampler.put("filter", filter.name().toLowerCase(Locale.ROOT));
            sampler.put("wrap", address == CgSampler.Address.WRAP ? "repeat" : address.name().toLowerCase(Locale.ROOT));
            @SuppressWarnings("unchecked") Map<String, Object> binding = (Map<String, Object>) textures.get(property);
            binding.put("sampler", sampler);
            return b;
        }

        /** Its order among its effect's draws, 0 to 255. */
        public Builder order(int order) {
            this.order = order;
            return this;
        }

        /** The world renderer's sort layer: {@code background}, {@code default}, {@code effects} or {@code overlay}. */
        public Builder sortLayer(String layer) {
            this.sortLayer = layer;
            return this;
        }

        /** Its file's tree, in the declaration's key order. */
        public Map<String, Object> tree() {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put(CgType.VERSION, CgLookKinds.MATERIAL.version());
            t.put("shader", shader);
            if (!state.isEmpty()) t.put("state", new LinkedHashMap<>(state));
            if (!usage.isEmpty()) t.put("usage", new ArrayList<>(usage));
            if (order != null) t.put("order", order);
            if (sortLayer != null) t.put("sort_layer", sortLayer);
            if (!keywords.isEmpty()) t.put("keywords", new ArrayList<>(keywords));
            if (!layers.isEmpty()) t.put("layers", new LinkedHashMap<>(layers));
            if (!values.isEmpty()) t.put("values", new LinkedHashMap<>(values));
            if (!textures.isEmpty()) t.put("textures", new LinkedHashMap<>(textures));
            return t;
        }

        /**
         * Validated against the {@code material} declaration and compiled.
         *
         * @throws CgAssetException naming what the declaration or its shader refuses
         */
        public CgMaterialDefinition build() {
            CgAssetData asset = CgAssetData.of(id, CgLookKinds.MATERIAL, tree(), null);
            CgValidation v = asset.validate(CgValidation.Usecase.LOAD);
            if (!v.valid()) throw new CgAssetException(id + ": " + v.issues());
            return CgMaterialDefinitions.compile(asset);
        }
    }
}
