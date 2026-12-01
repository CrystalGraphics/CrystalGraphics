package com.crystalgraphics.api.canvas;

import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.api.material.CgMaterialInstances;
import com.crystalgraphics.api.material.CgMaterialState;
import com.crystalgraphics.api.material.CgMaterialValues;
import com.crystalgraphics.api.paint.effect.CgBackdropFilter;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.render.draw.CgInstanceKind;
import com.crystalgraphics.render.precache.CgPipelineList;

import javax.annotation.Nullable;

/**
 * A pane's material: the canvas's glass element over a blurred and a sharp copy of what is behind it, its look a
 * {@link CgBackdropFilter}. One per pane drawn in a turn, since each writes its own instance.
 *
 * <p>Over a kept picture, which may be see-through, it replaces what it covers: {@link #erase} removes what is there,
 * as much as {@link #overPicture} drawn over it will not cover.</p>
 */
final class CgCanvasGlass {

    static final String SHADER = "crystalgraphics:shaders/ui/glass.shader";
    private static final String WITH_REFRACTION = "WITH_REFRACTION", WITH_CHROMATIC = "WITH_CHROMATIC",
            WITH_SPECULAR = "WITH_SPECULAR", WITH_NOISE = "WITH_NOISE";
    private static final String[] LAYERS = {WITH_REFRACTION, WITH_CHROMATIC, WITH_SPECULAR, WITH_NOISE};
    private static final String OVER_PICTURE = "OVER_PICTURE", ERASES = "ERASES";

    private static CgMaterial shared, sharedPicture, sharedErase;

    /** An instance per set of layers its values switch on. */
    private final CgMaterialInstances instances = new CgMaterialInstances(material());
    private CgMaterialInstance current = instances.of(instances.material());
    /** The same over a kept picture, and its erase: made by the first pane in one. */
    @Nullable private CgMaterialInstances pictures, erases;

    private CgTexture blurred, sharp;
    private float width, height;
    private final float[] radii = new float[8];
    private int gridWidth = 1, gridHeight = 1;
    private float offsetX, offsetY;
    private int bx0, by0, bx1 = 1, by1 = 1;
    private CgBackdropFilter look = CgBackdropFilter.DEFAULT;

    /** The glass shader under its blend, made once: straight alpha over what is there, no depth. */
    private static synchronized CgMaterial material() {
        if (shared == null) {
            shared = load(CgBlendMode.ALPHA);
            shared.precache();
        }
        return shared;
    }

    /** Glass over a kept picture, premultiplied over what is there. */
    private static synchronized CgMaterial pictureMaterial() {
        if (sharedPicture == null) sharedPicture = load(CgBlendMode.PREMULTIPLIED).keyword(OVER_PICTURE, true);
        return sharedPicture;
    }

    /** Its erase, drawn first. */
    private static synchronized CgMaterial eraseMaterial() {
        if (sharedErase == null) {
            sharedErase = load(CgBlendMode.ERASE).keyword(OVER_PICTURE, true).keyword(ERASES, true);
        }
        return sharedErase;
    }

    private static CgMaterial load(CgBlendMode blend) {
        return CgMaterial.load(SHADER, CgMaterialState.builder().blend(blend).twoSided().disableDepthTest().build());
    }

    /** Glass in every set of its layers: a pane's set follows its look, so each is drawn somewhere. */
    static void precache(CgPipelineList list) {
        CgMaterial[] kinds = {material(), pictureMaterial(), eraseMaterial()};
        for (CgMaterial kind : kinds) {
            for (int set = 0; set < 1 << LAYERS.length; set++) {
                CgMaterial m = kind;
                for (int k = 0; k < LAYERS.length; k++) m = m.keyword(LAYERS[k], (set & 1 << k) != 0);
                list.addPass(m, CgInstanceKind.ELEMENT);
            }
        }
    }

    /** Forgets the shared materials, at a context's teardown. */
    static synchronized void release() {
        shared = sharedPicture = sharedErase = null;
    }

    /** What its element draws under: the instance {@link #apply} wrote. */
    CgMaterialInstance instance() {
        return current;
    }

    /** The box, in the units its element is drawn in. */
    CgCanvasGlass size(float width, float height) {
        this.width = width;
        this.height = height;
        return this;
    }

    /** Corner radii per corner and axis, CSS order (TL, TR, BR, BL). */
    CgCanvasGlass radii(float rxTL, float ryTL, float rxTR, float ryTR, float rxBR, float ryBR, float rxBL, float ryBL) {
        radii[0] = rxTL; radii[1] = ryTL; radii[2] = rxTR; radii[3] = ryTR;
        radii[4] = rxBR; radii[5] = ryBR; radii[6] = rxBL; radii[7] = ryBL;
        return this;
    }

    /** The same radius at every corner. */
    CgCanvasGlass radii(float radius) {
        return radii(radius, radius, radius, radius, radius, radius, radius, radius);
    }

    /**
     * What is behind it: where the bound target's pixel (0, 0) is in the backdrop's texels, and the rect of them it may
     * sample, bottom-left. A pane in a layer draws into another target than the one captured.
     */
    CgCanvasGlass backdrop(CgTexture blurred, CgTexture sharp, int gridWidth, int gridHeight, float offsetX,
                           float offsetY, int x0, int y0, int x1, int y1) {
        this.blurred = blurred;
        this.sharp = sharp;
        this.gridWidth = Math.max(1, gridWidth);
        this.gridHeight = Math.max(1, gridHeight);
        this.offsetX = offsetX;
        this.offsetY = offsetY;
        this.bx0 = x0; this.by0 = y0;
        this.bx1 = x1; this.by1 = y1;
        return this;
    }

    /** Every value of {@code filter} but its blur, which is the backdrop's ladder's. */
    CgCanvasGlass look(CgBackdropFilter filter) {
        this.look = filter;
        return this;
    }

    /** How far its lens samples past its edge, in its own units: what a backdrop captures around it. */
    float reach() {
        return look.lensReach();
    }

    /** Writes its values into the instance of the layers they switch on. */
    CgCanvasGlass apply() {
        current = instance(instances);
        write(current);
        return this;
    }

    /**
     * Its values over a kept picture, drawn over what {@link #erase} left there. Where the picture holds nothing it is
     * its look's fallback, or with {@code seeThrough} only what it adds itself: a tint, its light.
     */
    CgMaterialInstance overPicture(boolean seeThrough) {
        if (pictures == null) pictures = new CgMaterialInstances(pictureMaterial());
        return overPicture(instance(pictures), seeThrough, 1f);
    }

    /** Its values for the erase before it, {@code opacity} the canvas's, which the element must not apply again. */
    CgMaterialInstance erase(boolean seeThrough, float opacity) {
        if (erases == null) erases = new CgMaterialInstances(eraseMaterial());
        return overPicture(instance(erases), seeThrough, opacity);
    }

    private CgMaterialInstance overPicture(CgMaterialInstance b, boolean seeThrough, float opacity) {
        write(b);
        b.colorARGB("_Empty", look.fallback());
        b.set1f("_FillsEmpty", seeThrough ? 0f : 1f);
        b.set1f("_PaneOpacity", opacity);
        return b;
    }

    /** {@code from}'s instance for the layers its look switches on. */
    private CgMaterialInstance instance(CgMaterialInstances from) {
        if (blurred == null || sharp == null) throw new IllegalStateException("glass without a backdrop");
        boolean refracts = refracts();
        return from.of(from.material().keyword(WITH_REFRACTION, refracts)
                .keyword(WITH_CHROMATIC, refracts && look.lens().chromatic() > 0f)
                .keyword(WITH_SPECULAR, look.lens().specular() > 0f).keyword(WITH_NOISE, look.lens().grain() > 0f));
    }

    private boolean refracts() {
        return look.lens().refracts();
    }

    private void write(CgMaterialValues b) {
        b.sampler("_MainTex", 0, blurred);
        b.sampler("_SharpTex", 1, sharp);
        b.vec4("_CornerRadiusX", radii[0], radii[2], radii[4], radii[6]);
        b.vec4("_CornerRadiusY", radii[1], radii[3], radii[5], radii[7]);
        b.vec2("_BoxSize", width, height);
        b.vec2("_GridSize", gridWidth, gridHeight);
        b.vec2("_TargetOffset", offsetX, offsetY);
        // Half a texel in, so a bilinear tap never reaches past it
        b.vec4("_CaptureRect", (bx0 + 0.5f) / gridWidth, (by0 + 0.5f) / gridHeight, (bx1 - 0.5f) / gridWidth,
                (by1 - 0.5f) / gridHeight);
        look.writeTo(b);
    }
}
