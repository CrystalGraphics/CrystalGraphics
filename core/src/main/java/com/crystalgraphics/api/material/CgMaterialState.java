package com.crystalgraphics.api.material;

import com.crystalgraphics.api.state.CgCullState;
import com.crystalgraphics.api.state.CgDepthState;
import com.crystalgraphics.api.state.CgRenderState;

import javax.annotation.Nullable;
import java.util.Objects;

/**
 * A material's render state where it is not its shader's: how it blends, whether it is two-sided, whether it writes
 * depth, whether it clips. Mirrors Unreal's material instance base property overrides: each field is the shader's
 * until set, so one shader serves every state a kit draws it under.
 *
 * <pre>{@code
 * CgMaterialState glow = CgMaterialState.builder().blend(CgBlendMode.ADDITIVE).twoSided().build();
 * CgMaterial material = CgMaterial.newInstance("mymod:shaders/fx/soft.shader", glow);
 * }</pre>
 *
 * <p>A clipped decal: drawn blended, writing depth where it is solid, its threshold the material's {@code _Clip}:</p>
 *
 * <pre>{@code
 * CgMaterialState ink = CgMaterialState.builder().blend(CgBlendMode.ALPHA).clip().build();
 * CgMaterialInstance decal = CgMaterial.load("mymod:shaders/fx/ink.shader", ink).instance().set1f("_Clip", 0.33f);
 * }</pre>
 *
 * <p>Laid over the scene after depth of field, sharp while what is behind it blurs, still tested against the scene's
 * depth ({@link CgTranslucencyPass}):</p>
 *
 * <pre>{@code
 * CgMaterialState specks = CgMaterialState.builder().blend(CgBlendMode.ADDITIVE)
 *         .translucencyPass(CgTranslucencyPass.AFTER_DOF).build();
 * }</pre>
 *
 * <p>Drawn over what is in front of it, as Unreal's {@code bDisableDepthTest}: a hit spark the floor would cut.
 * Translucent blends only:</p>
 *
 * <pre>{@code
 * CgMaterialState spark = CgMaterialState.builder().blend(CgBlendMode.ADDITIVE).disableDepthTest().build();
 * }</pre>
 *
 * <ul>
 *   <li><b>A blend, a clip or no depth test compiles</b>: the generated fragment {@code main} is built from the blend (fog, the HDR
 *       scene's decode, smoke dimming, the Emissive merge), so each blend mode is a program of its own, made on first
 *       use. Cull and depth write are pipeline state alone: they share the program.</li>
 *   <li><b>Refused at load</b>, naming the shader: {@code depthWrite} with {@code clip()}, or on a shader whose
 *       {@code "Depth"} tag owns its depth; {@code clip()} on a {@code "Prepass"} shader; {@code disableDepthTest()}
 *       on an opaque or clipped draw, a {@code "Prepass"} shader, or with a depth write.</li>
 *   <li>Without a depth test it shows through walls too: pair it with an occlusion test of its own (a particle's
 *       {@code crystalgraphics:occlusion} module).</li>
 *   <li>Its blend picks its pass, as Unreal's blend mode does ({@link #queue}): a translucent mode on an opaque-queue
 *       shader draws in the transparent pass, {@link CgBlendMode#OPAQUE} on a transparent one in the opaque pass.</li>
 *   <li>A translucency pass places a translucent draw only: with {@link CgBlendMode#OPAQUE} it does nothing. It moves
 *       its shader's later, never earlier: an earlier one draws at the shader's.</li>
 * </ul>
 */
public final class CgMaterialState {

    /** Everything as the shader authors it. */
    public static final CgMaterialState SHADER = new CgMaterialState(null, false, null, null, null, true);

    @Nullable
    private final CgBlendMode blend;
    private final boolean clip;
    @Nullable
    private final CgCullState cull;
    @Nullable
    private final Boolean depthWrite;
    @Nullable
    private final CgTranslucencyPass translucencyPass;
    private final boolean depthTested;

    private CgMaterialState(@Nullable CgBlendMode blend, boolean clip, @Nullable CgCullState cull,
                            @Nullable Boolean depthWrite, @Nullable CgTranslucencyPass translucencyPass, boolean depthTested) {
        this.blend = blend;
        this.clip = clip;
        this.cull = cull;
        this.depthWrite = depthWrite;
        this.translucencyPass = translucencyPass;
        this.depthTested = depthTested;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Its blend mode, or null for the shader's. */
    @Nullable
    public CgBlendMode blend() {
        return blend;
    }

    /**
     * The queue a material in this state draws in, from its shader's: Unreal picks the pass by the material's blend
     * mode ({@code FBasePassMeshProcessor::TryAddMeshBatch}, {@code IsTranslucentBlendMode}). A translucent blend on a
     * shader of the opaque queues draws in {@link CgRenderQueue#TRANSPARENT}; {@link CgBlendMode#OPAQUE} on a shader of
     * the transparent queues draws in {@link CgRenderQueue#GEOMETRY}, or {@link CgRenderQueue#ALPHA_TEST} when it clips.
     * The background and overlay queues, which Unreal has no pass for, stay the shader's.
     *
     * <pre>{@code
     * int q = CgMaterialState.builder().blend(CgBlendMode.ALPHA).build().queue(CgRenderQueue.ALPHA_TEST);   // TRANSPARENT
     * }</pre>
     */
    public int queue(int shaderQueue) {
        if (blend == null || shaderQueue < CgRenderQueue.GEOMETRY || shaderQueue >= CgRenderQueue.OVERLAY_THRESHOLD) {
            return shaderQueue;
        }
        boolean opaqueQueue = shaderQueue < CgRenderQueue.TRANSPARENT_THRESHOLD;
        if (blend != CgBlendMode.OPAQUE) return opaqueQueue ? CgRenderQueue.TRANSPARENT : shaderQueue;
        return opaqueQueue ? shaderQueue : clip ? CgRenderQueue.ALPHA_TEST : CgRenderQueue.GEOMETRY;
    }

    /** Whether it clips: Unreal's Masked, the shader's {@code "Depth" = "Clip"}. */
    public boolean clip() {
        return clip;
    }

    /** Which faces it culls, or null for the shader's. */
    @Nullable
    public CgCullState cull() {
        return cull;
    }

    /** Whether its Forward pass writes depth, or null for the shader's. */
    @Nullable
    public Boolean depthWrite() {
        return depthWrite;
    }

    /** Where its translucent draws are laid over the scene, or null for its shader's ({@link CgTranslucencyPass}). */
    @Nullable
    public CgTranslucencyPass translucencyPass() {
        return translucencyPass;
    }

    /** Whether it is tested against the scene's depth: false is Unreal's {@code bDisableDepthTest}. */
    public boolean depthTested() {
        return depthTested;
    }

    /**
     * Whether it changes what is compiled: a blend, a clip, or no depth test (an Emissive pass's scene test is
     * compiled). Cull, depth write and separate translucency never do.
     */
    public boolean changesProgram() {
        return blend != null || clip || !depthTested;
    }

    /** What a shader asset compiled under it is told apart by: its blend, clip and depth test; empty for the shader's. */
    public String programKey() {
        if (!changesProgram()) return "";
        // Every mode that reads what is behind is one program, told which by a value (CgMaterialProxy)
        return (blend == null ? "" : "blend=" + (blend.readsBehind() ? "behind" : blend.name()))
                + (clip ? ";clip" : "") + (depthTested ? "" : ";nodepth");
    }

    /**
     * The state a pass draws under: {@code authored} with this cull, on every pass as Unreal's two-sidedness is the
     * material's, and on a Forward pass this depth write. {@code authored} itself when neither is set.
     */
    public CgRenderState onPass(CgRenderState authored, boolean forward) {
        boolean writes = forward && depthWrite != null;
        if (cull == null && !writes) return authored;
        CgRenderState state = authored;
        if (cull != null) state = state.withCull(cull);
        if (writes) {
            CgDepthState depth = state.getDepth() != null ? state.getDepth() : CgDepthState.TEST_ONLY;
            state = state.withDepth(new CgDepthState(depth.test(), depthWrite, depth.compareFunc()));
        }
        return state;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CgMaterialState)) return false;
        CgMaterialState s = (CgMaterialState) o;
        return clip == s.clip && blend == s.blend && Objects.equals(cull, s.cull) && Objects.equals(depthWrite, s.depthWrite)
                && translucencyPass == s.translucencyPass && depthTested == s.depthTested;
    }

    @Override
    public int hashCode() {
        return Objects.hash(blend, clip, cull, depthWrite, translucencyPass, depthTested);
    }

    @Override
    public String toString() {
        if (equals(SHADER)) return "CgMaterialState{shader's}";
        return "CgMaterialState{" + (blend == null ? "" : "blend " + blend) + (clip ? " clip" : "")
                + (cull == null ? "" : " cull " + (cull.enabled() ? cull.face() : "none"))
                + (depthWrite == null ? "" : " depthWrite " + depthWrite) + (translucencyPass == null ? "" : " " + translucencyPass.formatName())
                + (depthTested ? "" : " noDepthTest") + "}";
    }

    /** Builds a {@link CgMaterialState}; anything unset stays the shader's. */
    public static final class Builder {
        private CgBlendMode blend;
        private boolean clip;
        private CgCullState cull;
        private Boolean depthWrite;
        private CgTranslucencyPass translucencyPass;
        private boolean depthTested = true;

        private Builder() {}

        /** How it blends, in place of the shader's {@code Blend} and {@code BlendEquation}. */
        public Builder blend(CgBlendMode blend) {
            this.blend = Objects.requireNonNull(blend, "blend");
            return this;
        }

        /**
         * Discards below the material's {@code _Clip} (0.5 where the shader declares none) and writes depth where it
         * draws: the shader's {@code "Depth" = "Clip"}. Its fragment says where it is solid with {@code cg_Clip}.
         */
        public Builder clip() {
            this.clip = true;
            return this;
        }

        /** Which faces it culls: {@link CgCullState#NONE}, {@link CgCullState#BACK} or {@link CgCullState#FRONT}. */
        public Builder cull(CgCullState cull) {
            this.cull = Objects.requireNonNull(cull, "cull");
            return this;
        }

        /** Both faces drawn: {@code cull(CgCullState.NONE)}, Unreal's two-sided. */
        public Builder twoSided() {
            return cull(CgCullState.NONE);
        }

        /** Whether its Forward pass writes depth. */
        public Builder depthWrite(boolean write) {
            this.depthWrite = write;
            return this;
        }

        /** Where its translucent draws are laid over the scene: later than its shader's, never earlier. */
        public Builder translucencyPass(CgTranslucencyPass pass) {
            this.translucencyPass = Objects.requireNonNull(pass, "pass");
            return this;
        }

        /**
         * Not tested against the scene's depth: drawn over everything in front of it, Unreal's {@code bDisableDepthTest}.
         * Translucent blends only, and it writes no depth.
         */
        public Builder disableDepthTest() {
            this.depthTested = false;
            return this;
        }

        public CgMaterialState build() {
            if (clip && depthWrite != null) {
                throw new IllegalStateException("A clipped material writes depth where it draws: drop depthWrite");
            }
            if (!depthTested && (clip || blend == CgBlendMode.OPAQUE || Boolean.TRUE.equals(depthWrite))) {
                throw new IllegalStateException("A material with no depth test is translucent and writes no depth: "
                        + "drop clip, an opaque blend or depthWrite");
            }
            CgMaterialState state = new CgMaterialState(blend, clip, cull, depthWrite, translucencyPass, depthTested);
            return state.equals(SHADER) ? SHADER : state;
        }
    }
}
