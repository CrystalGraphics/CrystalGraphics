package com.crystalgraphics.api.canvas;

import javax.annotation.Nullable;

import com.crystalgraphics.api.material.CgBlendMode;
import com.crystalgraphics.api.material.CgMaterial;
import com.crystalgraphics.api.material.CgMaterialInstance;
import com.crystalgraphics.api.material.CgMaterialState;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.render.draw.CgInstanceKind;
import com.crystalgraphics.render.precache.CgPipelineList;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * The engine's ready {@code #domain ui} materials, so a mod never writes a shader to draw an image: the canvas's own
 * element under each blend, and an image material for an API that takes a material rather than a paint.
 *
 * <pre>{@code
 * static final CgMaterialInstance SPLASH = CgUiMaterials.image(splashTexture);   // made once, kept
 * target.drawMaterial(SPLASH);                                                   // the texture over the whole target
 * canvas.box(x, y, w, h).material(SPLASH).fill(0x80FFFFFF).draw();             // tinted, half faded
 * }</pre>
 *
 * <pre>{@code
 * CgMaterialInstance glow = CgUiMaterials.image(sparkTexture, CgBlendMode.ADDITIVE);   // added onto what is behind
 * }</pre>
 *
 * <ul>
 *   <li>On the canvas a paint is simpler: {@code box(...).fill(texture)}, {@code fill(CgBrush)}, {@code blend(...)}.
 *       These are for {@code CgRenderTarget.drawMaterial} and anything else that takes a material.</li>
 *   <li>{@link #image(CgTexture)} answers a new instance each call: make it once, and {@code delete()} it when done.</li>
 *   <li>The shared materials ({@link #element}, {@link #image(CgBlendMode)}) are the engine's: take an
 *       {@code instance()} to set values, never set them on the material.</li>
 *   <li>A ui element writes premultiplied, so {@code ALPHA} and {@code OPAQUE} are refused; {@code SCREEN} and every
 *       mode that {@link CgBlendMode#readsBehind reads what is behind} are taken.</li>
 * </ul>
 */
public final class CgUiMaterials {

    /** The canvas's element: the record's own paint, its surface adding nothing. */
    public static final String ELEMENT = "crystalgraphics:shaders/ui/element.shader";
    /** {@code _MainTex}, straight alpha, over the element times its colour. */
    public static final String IMAGE = "crystalgraphics:shaders/ui/image.shader";

    /** {@code CgFilter.bend}'s. */
    private static final String BEND = "crystalgraphics:shaders/ui/bend.shader";

    private static final CgBlendMode[] BLENDS = {CgBlendMode.PREMULTIPLIED, CgBlendMode.ADDITIVE, CgBlendMode.PLUS,
            CgBlendMode.MODULATE, CgBlendMode.SUBTRACT, CgBlendMode.MASK, CgBlendMode.ERASE,
            CgBlendMode.SOURCE_IN, CgBlendMode.SOURCE_OUT, CgBlendMode.XOR, CgBlendMode.SCREEN};

    private static final Map<CgBlendMode, CgMaterial> ELEMENTS = new EnumMap<>(CgBlendMode.class);
    private static final Map<CgBlendMode, CgMaterial> IMAGES = new EnumMap<>(CgBlendMode.class);

    /** {@code CgCanvas.projectedLayer}'s. */
    private static final String SVG_FILTER = "crystalgraphics:shaders/ui/svg_filter.shader";
    private static final String PROJECT = "crystalgraphics:shaders/ui/project.shader";

    private static CgMaterial bend, project, svgFilter;

    private CgUiMaterials() {
    }

    /** The material a canvas item draws with unless it names its own: the element, premultiplied over. */
    public static CgMaterial element() {
        return element(CgBlendMode.PREMULTIPLIED);
    }

    /** The element under {@code blend}. */
    public static synchronized CgMaterial element(CgBlendMode blend) {
        return ELEMENTS.computeIfAbsent(require(blend), b -> load(ELEMENT, b));
    }

    /** The image material under {@code blend}, its {@code _MainTex} white until an instance sets it. */
    public static synchronized CgMaterial image(CgBlendMode blend) {
        return IMAGES.computeIfAbsent(require(blend), b -> load(IMAGE, b));
    }

    /** A new instance drawing {@code texture}, straight alpha, premultiplied over what is behind. */
    public static CgMaterialInstance image(CgTexture texture) {
        return image(texture, CgBlendMode.PREMULTIPLIED);
    }

    /** A new instance drawing {@code texture}, straight alpha, under {@code blend}. */
    public static CgMaterialInstance image(CgTexture texture, CgBlendMode blend) {
        return image(blend).instance().sampler("_MainTex", 0, Objects.requireNonNull(texture, "texture"));
    }

    /** The material {@code CgFilter.bend} draws a layer through. */
    static synchronized CgMaterial bend() {
        if (bend == null) bend = load(BEND, CgBlendMode.PREMULTIPLIED);
        return bend;
    }

    /** The material a filter graph's shader primitives draw through. */
    static synchronized CgMaterial svgFilter() {
        if (svgFilter == null) svgFilter = load(SVG_FILTER, CgBlendMode.PREMULTIPLIED);
        return svgFilter;
    }

    /** The material a projected layer composites through. */
    static synchronized CgMaterial project() {
        if (project == null) project = load(PROJECT, CgBlendMode.PREMULTIPLIED);
        return project;
    }

    /** Every blend of the element, the bend, the projection and the image over: what a canvas draws ahead of its first frame. */
    static void precache(CgPipelineList list) {
        for (CgBlendMode b : BLENDS) list.addPass(element(b), CgInstanceKind.ELEMENT);
        // One program serves every mode that reads what is behind
        list.addPass(element(CgBlendMode.MULTIPLY), CgInstanceKind.ELEMENT);
        list.addPass(image(CgBlendMode.PREMULTIPLIED), CgInstanceKind.ELEMENT);
        list.addPass(bend(), CgInstanceKind.ELEMENT);
        list.addPass(svgFilter(), CgInstanceKind.ELEMENT);
        list.addPass(project(), CgInstanceKind.ELEMENT);
    }

    /** Forgets them at a context's teardown: the material registry frees them. */
    static synchronized void releaseAll() {
        ELEMENTS.clear();
        IMAGES.clear();
        bend = null;
        svgFilter = null;
        project = null;
    }

    /** {@code blend}, refused where a premultiplied writer has no form. */
    static CgBlendMode require(@Nullable CgBlendMode blend) {
        Objects.requireNonNull(blend, "blend");
        if (blend.readsBehind()) return blend;
        for (CgBlendMode b : BLENDS) if (b == blend) return blend;
        throw new IllegalArgumentException("a ui element blends premultiplied, additive, plus, modulate, subtract, mask,"
                + " erase, screen or a mode reading what is behind, not " + blend);
    }

    private static CgMaterial load(String shader, CgBlendMode blend) {
        CgMaterial m = CgMaterial.load(shader, CgMaterialState.builder().blend(blend).twoSided().disableDepthTest()
                .build());
        m.precache();
        return m;
    }
}
