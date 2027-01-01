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
 *   <li>From {@link #MULTIPLY} on, the modes are CSS's and Photoshop's, and {@link #readsBehind() read a copy} of what
 *       is behind: a {@code ui} or {@code surface} material only, whose fragment writes as it would for
 *       {@link #ALPHA} (a surface) or premultiplied (ui). A copy is taken before such a draw that overlaps anything
 *       drawn since the last one, so each costs a copy of its rect; the glyphs of one text draw share one.</li>
 *   <li>In the world what is behind is taken as opaque. On a canvas it is what the UI has drawn into the same target:
 *       over a see-through part, as over the game, the colour draws as it would without a mode.</li>
 * </ul>
 */
public enum CgBlendMode {
    /** No blend: {@code Blend OFF}. Unreal's Opaque. */
    OPAQUE(CgBlendState.DISABLED),
    /** {@code Blend SRC_ALPHA ONE_MINUS_SRC_ALPHA}. Unreal's Translucent. */
    // Alpha composites as ONE, or a soft edge leaves an opaque target see-through
    ALPHA(CgBlendState.ALPHA),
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
    XOR(blend(GLC.GL_ONE_MINUS_DST_ALPHA, GLC.GL_ONE_MINUS_SRC_ALPHA, GLC.GL_FUNC_ADD)),
    /**
     * Lightens: the two inverted, multiplied and inverted back. Black changes nothing. The blend unit does it exactly, so
     * it needs no copy of what is behind.
     */
    SCREEN(new CgBlendState(true, GLC.GL_ONE, GLC.GL_ONE_MINUS_SRC_COLOR, GLC.GL_ONE, GLC.GL_ONE_MINUS_SRC_ALPHA,
            GLC.GL_FUNC_ADD, GLC.GL_FUNC_ADD)),
    /** What is behind times the colour: tinting, shadows. White changes nothing. */
    MULTIPLY(Over.STATE, 0),
    /** Multiplies the dark behind and screens the light: contrast kept. */
    OVERLAY(Over.STATE, 1),
    /** The darker of the two, a channel at a time. */
    DARKEN(Over.STATE, 2),
    /** The lighter of the two, a channel at a time. */
    LIGHTEN(Over.STATE, 3),
    /** Brightens what is behind by the colour: hot glows. */
    COLOR_DODGE(Over.STATE, 4),
    /** Darkens what is behind by the colour. */
    COLOR_BURN(Over.STATE, 5),
    /** Multiplies where the colour is dark, screens where it is light. */
    HARD_LIGHT(Over.STATE, 6),
    /** {@code HARD_LIGHT}'s gentle form: tints. */
    SOFT_LIGHT(Over.STATE, 7),
    /** How far apart the two are. */
    DIFFERENCE(Over.STATE, 8),
    /** {@code DIFFERENCE} at lower contrast. */
    EXCLUSION(Over.STATE, 9),
    /** The colour's hue; what is behind keeps its saturation and brightness. */
    HUE(Over.STATE, 10),
    /** The colour's saturation; what is behind keeps its hue and brightness. */
    SATURATION(Over.STATE, 11),
    /** The colour's hue and saturation; what is behind keeps its shading: recolouring. */
    COLOR(Over.STATE, 12),
    /** The colour's brightness; what is behind keeps its hue and saturation. */
    LUMINOSITY(Over.STATE, 13),
    /** Photoshop's: the two added, less white. */
    LINEAR_BURN(Over.STATE, 14),
    /** Photoshop's Add: the two added, held at white. */
    LINEAR_DODGE(Over.STATE, 15),
    /** Photoshop's: burns where the colour is dark, dodges where it is light. */
    VIVID_LIGHT(Over.STATE, 16),
    /** Photoshop's: linear burn where the colour is dark, linear dodge where it is light. */
    LINEAR_LIGHT(Over.STATE, 17),
    /** Photoshop's: darkens where the colour is dark, lightens where it is light. */
    PIN_LIGHT(Over.STATE, 18),
    /** Photoshop's: each channel all or nothing: posterising. */
    HARD_MIX(Over.STATE, 19),
    /** Photoshop's Subtract: what is behind less the colour, by the compositing formula. {@link #SUBTRACT} is the blend unit's, with no copy. */
    SUBTRACT_COLOUR(Over.STATE, 20),
    /** Photoshop's: what is behind divided by the colour. */
    DIVIDE(Over.STATE, 21),
    /** Photoshop's: whichever whole colour is darker. */
    DARKER_COLOR(Over.STATE, 22),
    /** Photoshop's: whichever whole colour is lighter. */
    LIGHTER_COLOR(Over.STATE, 23);

    /** A holder: an enum constant cannot name a static of its own enum. */
    private static final class Over {
        static final CgBlendState STATE = blend(GLC.GL_ONE, GLC.GL_ONE_MINUS_SRC_ALPHA, GLC.GL_FUNC_ADD);
    }

    private final CgBlendState state;
    private final int behindCode;

    CgBlendMode(CgBlendState state) {
        this(state, -1);
    }

    CgBlendMode(CgBlendState state, int behindCode) {
        this.state = state;
        this.behindCode = behindCode;
    }

    /**
     * Whether it is computed in the shader against a copy of what is behind: the draw's colour is composited premultiplied
     * over, with the mode applied to the part that overlaps something.
     */
    public boolean readsBehind() {
        return behindCode >= 0;
    }

    /** Its number in {@code shaders/lib/blend.glsl}, -1 where the blend unit does it. */
    public int behindCode() {
        return behindCode;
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
