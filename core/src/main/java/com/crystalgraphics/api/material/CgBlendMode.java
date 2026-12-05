package com.crystalgraphics.api.material;

import com.crystalgraphics.platform.gl.driver.GLC;
import com.crystalgraphics.api.state.CgBlendState;

/**
 * How a material's colour lands on what is behind it: Unreal's material blend modes, set per material through
 * {@link CgMaterialState#blend}. Each is exactly the {@code Blend} line a shader would author, so a shader written
 * without one draws under each as if it had been written with it.
 *
 * <pre>{@code
 * CgMaterial glow = CgMaterial.newInstance("mymod:shaders/fx/soft.shader", CgMaterialState.of().blend(CgBlendMode.ADDITIVE));
 * CgMaterial smoke = CgMaterial.newInstance("mymod:shaders/fx/soft.shader", CgMaterialState.of().blend(CgBlendMode.PREMULTIPLIED));
 * }</pre>
 *
 * <ul>
 *   <li>The fragment writes for its mode: straight colour and alpha for {@link #ALPHA}, colour already times its
 *       coverage for {@link #PREMULTIPLIED}, light for {@link #ADDITIVE} and {@link #SUBTRACT}: a
 *       surface material's colour times its opacity, as Unreal's additive output, the target's alpha untouched;
 *       a multiplier for {@link #MODULATE}; colour and coverage alike, both added, for {@link #PLUS}.</li>
 *   <li>A mode never moves a draw between the opaque and transparent passes: that is the shader's {@code Queue}.</li>
 * </ul>
 */
public enum CgBlendMode {
    /** No blend: {@code Blend OFF}. Unreal's Opaque. */
    OPAQUE(CgBlendState.DISABLED),
    /** {@code Blend SRC_ALPHA ONE_MINUS_SRC_ALPHA}. Unreal's Translucent. */
    ALPHA(blend(GLC.GL_SRC_ALPHA, GLC.GL_ONE_MINUS_SRC_ALPHA, GLC.GL_FUNC_ADD)),
    /** {@code Blend ONE ONE_MINUS_SRC_ALPHA}. Unreal's AlphaComposite. */
    PREMULTIPLIED(blend(GLC.GL_ONE, GLC.GL_ONE_MINUS_SRC_ALPHA, GLC.GL_FUNC_ADD)),
    /** {@code Blend ONE ONE}. Unreal's Additive. */
    ADDITIVE(blend(GLC.GL_ONE, GLC.GL_ONE, GLC.GL_FUNC_ADD)),
    /**
     * {@code Blend ONE ONE} over a premultiplied colour, its alpha added too: CSS's {@code plus-lighter}, Porter-Duff's
     * plus. Two pictures faded to {@code 1 - t} and {@code t} this way sum to one that covers what each covered, as
     * {@code cross-fade()} wants. No Unreal mode; a ui material's only, refused on any other domain.
     */
    PLUS(blend(GLC.GL_ONE, GLC.GL_ONE, GLC.GL_FUNC_ADD)),
    /**
     * {@code Blend DST_COLOR ZERO}: what is behind times the colour. Unreal's Modulate; fogged toward
     * white, as a fogged multiplier is.
     */
    MODULATE(blend(GLC.GL_DST_COLOR, GLC.GL_ZERO, GLC.GL_FUNC_ADD)),
    /**
     * {@code Blend ONE ONE} with {@code BlendEquation REV_SUB}: what is behind, less the colour. No Unreal mode; CC2's
     * kits author it. Fogged and decoded as {@link #ADDITIVE} is.
     */
    SUBTRACT(blend(GLC.GL_ONE, GLC.GL_ONE, GLC.GL_FUNC_REVERSE_SUBTRACT)),
    /**
     * {@code Blend ZERO SRC_ALPHA}: what is behind, kept where the source covers it. Porter-Duff's destination-in; a
     * canvas layer's mask. No Unreal mode.
     */
    MASK(blend(GLC.GL_ZERO, GLC.GL_SRC_ALPHA, GLC.GL_FUNC_ADD)),
    /**
     * {@code Blend ZERO ONE_MINUS_SRC_ALPHA}: what is behind, removed where the source covers it. Porter-Duff's
     * destination-out; what see-through glass replaces. No Unreal mode.
     */
    ERASE(blend(GLC.GL_ZERO, GLC.GL_ONE_MINUS_SRC_ALPHA, GLC.GL_FUNC_ADD)),
    /**
     * {@code Blend DST_ALPHA ZERO}: the source where something is behind it, in place of what was. Porter-Duff's
     * source-in over premultiplied pictures; CSS's {@code mask-composite: intersect}. No Unreal mode.
     */
    SOURCE_IN(blend(GLC.GL_DST_ALPHA, GLC.GL_ZERO, GLC.GL_FUNC_ADD)),
    /**
     * {@code Blend ONE_MINUS_DST_ALPHA ZERO}: the source where nothing is behind it, in place of what was.
     * Porter-Duff's source-out; CSS's {@code mask-composite: subtract}. No Unreal mode.
     */
    SOURCE_OUT(blend(GLC.GL_ONE_MINUS_DST_ALPHA, GLC.GL_ZERO, GLC.GL_FUNC_ADD)),
    /**
     * {@code Blend ONE_MINUS_DST_ALPHA ONE_MINUS_SRC_ALPHA}: the source and what is behind where only one of them is.
     * Porter-Duff's xor; CSS's {@code mask-composite: exclude}. No Unreal mode.
     */
    XOR(blend(GLC.GL_ONE_MINUS_DST_ALPHA, GLC.GL_ONE_MINUS_SRC_ALPHA, GLC.GL_FUNC_ADD));

    private final CgBlendState state;

    CgBlendMode(CgBlendState state) {
        this.state = state;
    }

    /** The blend state a pass draws under in this mode. */
    public CgBlendState state() {
        return state;
    }

    /** RGB and alpha alike, as a two-factor {@code Blend} line sets them. */
    private static CgBlendState blend(int src, int dst, int equation) {
        return new CgBlendState(true, src, dst, src, dst, equation, equation);
    }
}
