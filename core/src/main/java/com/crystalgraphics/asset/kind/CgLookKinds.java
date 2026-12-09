package com.crystalgraphics.asset.kind;

import com.crystalgraphics.asset.codec.CgAssetVersions;
import com.crystalgraphics.object.CgPropertyFlag;
import com.crystalgraphics.object.CgType;
import com.crystalgraphics.object.CgTypes;
import com.crystalgraphics.object.CgValueType;
import com.crystalgraphics.object.value.CgValueForm;
import com.crystalgraphics.serialization.CgTreeEdit;

import static com.crystalgraphics.asset.kind.CgCommonStructs.hard;
import static com.crystalgraphics.asset.kind.CgCommonStructs.mapOfValues;
import static com.crystalgraphics.object.CgValueType.BOOL;
import static com.crystalgraphics.object.CgValueType.CURVE;
import static com.crystalgraphics.object.CgValueType.FLOAT;
import static com.crystalgraphics.object.CgValueType.INT;
import static com.crystalgraphics.object.CgValueType.STRING;
import static com.crystalgraphics.object.CgValueType.VEC4;

/**
 * The look kinds: {@code material}, {@code texture},
 * {@code mesh}, {@code parameters}, {@code curve} and {@code text_style}. Unreal's {@code UMaterialInstanceConstant},
 * texture and mesh settings, {@code UMaterialParameterCollection}, {@code UCurveFloat}/{@code Vector}/{@code LinearColor}
 * and {@code FTextBlockStyle}.
 *
 * <p>Registered by {@link CgAssetKinds#register()}.</p>
 */
public final class CgLookKinds {

    private CgLookKinds() {
    }

    // ── Material ─────────────────────────────────────────────────────────────────────────

    /** A material asset's {@code state}: the {@code Material { }} properties it sets over its shader's, by their names. */
    static final CgType STATE = CgTypes.struct("crystalgraphics:material.state")
            .property("BlendMode", CgValueType.enumOf("Opaque", "Masked", "Translucent", "AlphaComposite", "Additive",
                    "Modulate", "Subtract",
                    "Screen", "Multiply", "Overlay", "Darken", "Lighten", "ColorDodge",
                    "ColorBurn", "HardLight", "SoftLight", "Difference", "Exclusion", "Hue",
                    "Saturation", "Color", "Luminosity", "LinearBurn", "LinearDodge", "VividLight",
                    "LinearLight", "PinLight", "HardMix", "SubtractColour", "Divide", "DarkerColor",
                    "LighterColor")).flags(CgPropertyFlag.STRUCTURAL)
            .property("ShadingModel", CgValueType.oneOf(CgValueType.enumOf("WorldLit", "Unlit", "Subsurface"), STRING))
                    .flags(CgPropertyFlag.STRUCTURAL)
            .property("Faces", CgValueType.enumOf("Front", "Back", "Both")).flags(CgPropertyFlag.STRUCTURAL)
            .property("MaskClip", FLOAT)
            .property("DepthTest", BOOL).flags(CgPropertyFlag.STRUCTURAL)
            .property("DepthWrite", BOOL).flags(CgPropertyFlag.STRUCTURAL)
            .property("TranslucencyPass", CgValueType.enumOf("BeforeDOF", "AfterDOF", "AfterMotionBlur"))
            .register();

    static final CgType STENCIL = CgTypes.struct("crystalgraphics:material.post.stencil")
            .property("compare", CgValueType.enumOf("less", "less_equal", "greater", "greater_equal", "equal", "not_equal",
                    "never", "always")).required()
            .property("ref", INT).required().range(0, 255)
            .register();

    static final CgType POST = CgTypes.struct("crystalgraphics:material.post")
            .property("stage", CgValueType.enumOf("before_translucency", "before_tonemapping", "ssr_input",
                    "replacing_tonemapper", "after_tonemapping")).flags(CgPropertyFlag.STRUCTURAL)
            .property("priority", INT)
            .property("blendable", BOOL)
            .property("output_alpha", BOOL)
            .property("stencil", CgValueType.struct(STENCIL))
            .register();

    /** A sampler: filtering, wrapping, anisotropy. */
    static final CgType SAMPLER = CgTypes.struct("crystalgraphics:sampler")
            .property("filter", CgValueType.enumOf("nearest", "bilinear", "trilinear")).defaultValue("trilinear")
            .property("wrap", CgValueType.oneOf(CgValueType.enumOf("repeat", "clamp", "mirror"),
                    CgValueType.listOf(CgValueType.enumOf("repeat", "clamp", "mirror"))))
            .property("anisotropy", INT)
            .register();

    static final CgType TEXTURE_BINDING = CgTypes.struct("crystalgraphics:material.texture")
            .property("texture", CgValueType.binaryRef("textures")).required().flags(CgPropertyFlag.STRUCTURAL)
            .property("sampler", CgValueType.struct(SAMPLER))
            .register();

    /** {@code materials/} ({@code UMaterialInstanceConstant}). */
    public static final CgType MATERIAL = CgTypes.kind("crystalgraphics:material").folder("materials").version(1)
            .property("shader", CgValueType.NAMESPACED_ID).flags(CgPropertyFlag.STRUCTURAL)
            .property("state", CgValueType.struct(STATE))
            .property("usage", CgValueType.listOf(CgValueType.enumOf("static_mesh", "skeletal_mesh", "sprites",
                    "mesh_particles", "ribbons"))).flags(CgPropertyFlag.STRUCTURAL)
            .property("post", CgValueType.struct(POST))
            .property("order", INT).forms(CgValueForm.CONSTANT).range(0, 255)
            .property("sort_layer", CgValueType.enumOf("background", "default", "effects", "overlay"))
            .property("keywords", CgValueType.listOf(STRING)).flags(CgPropertyFlag.STRUCTURAL)
            .property("layers", CgValueType.mapOf(STRING)).flags(CgPropertyFlag.STRUCTURAL)
            .property("values", mapOfValues())
            .property("textures", CgValueType.mapOf(CgValueType.struct(TEXTURE_BINDING)))
            .register();

    // ── Texture, mesh ────────────────────────────────────────────────────────────────────

    /** A texture with no image, drawn into at run time: Unreal's {@code UTextureRenderTarget2D} and its ten formats. */
    static final CgType RENDER_TARGET = CgTypes.struct("crystalgraphics:texture.render_target")
            .property("size", CgValueType.listOf(INT)).required().flags(CgPropertyFlag.STRUCTURAL)
            .property("format", CgValueType.enumOf("r8", "rg8", "rgba8", "rgba8_srgb", "r16f", "rg16f", "rgba16f", "r32f",
                    "rg32f", "rgba32f", "rgb10a2")).flags(CgPropertyFlag.STRUCTURAL)
            .property("clear", VEC4)
            .register();

    /** {@code textures/}: the settings beside an image of the same path. */
    public static final CgType TEXTURE = CgTypes.kind("crystalgraphics:texture").folder("textures").version(1)
            .property("colour", CgValueType.enumOf("srgb", "linear")).flags(CgPropertyFlag.STRUCTURAL)
            .property("mips", BOOL).flags(CgPropertyFlag.STRUCTURAL)
            .property("compression", CgValueType.enumOf("bc7", "normal_map", "masks", "grayscale", "alpha", "hdr",
                    "hdr_compressed", "none")).flags(CgPropertyFlag.STRUCTURAL)
            .property("cube", BOOL).flags(CgPropertyFlag.STRUCTURAL)
            .property("sampler", CgValueType.struct(SAMPLER))
            .property("render_target", CgValueType.struct(RENDER_TARGET))
            .register();

    static final CgType LOD = CgTypes.struct("crystalgraphics:mesh.lod")
            .property("mesh", CgValueType.binaryRef("models")).required()
            .property("screen_size", FLOAT)
            .register();

    /** {@code models/}: the settings beside a glTF of the same path. */
    /** A clip's float curve (Unreal's {@code FFloatCurve}): its keys, `[time, value, interp, arrive?, leave?]`. */
    static final CgType CLIP_CURVE = CgTypes.struct("crystalgraphics:mesh.curve")
            .property("name", STRING).required()
            .property("drives", CgValueType.enumOf("material", "morph", "none"))
            .property("keys", CgValueType.listOf(CgValueType.listOf(CgValueType.VALUE)))
            .register();

    public static final CgType MESH = CgTypes.kind("crystalgraphics:mesh").folder("models").version(1)
            .property("lods", CgValueType.listOf(CgValueType.struct(LOD))).flags(CgPropertyFlag.STRUCTURAL)
            .property("bounds_scale", FLOAT).defaultValue(1.0)
            .property("skeleton", hard("skeleton"))
            .property("springs", hard("springs"))
            .property("curves", CgValueType.listOf(CgValueType.struct(CLIP_CURVE)))
            .register();

    // ── Parameters, curve ────────────────────────────────────────────────────────────────

    static final CgType SCALAR = CgTypes.element("crystalgraphics:parameters.scalar")
            .property("name", STRING).flags(CgPropertyFlag.LOCKED)
            .property("default", FLOAT)
            .register();

    static final CgType VECTOR = CgTypes.element("crystalgraphics:parameters.vector")
            .property("name", STRING).flags(CgPropertyFlag.LOCKED)
            .property("default", VEC4)
            .register();

    /** {@code parameters/}: global values sequences key and shaders read ({@code UMaterialParameterCollection}). */
    public static final CgType PARAMETERS = CgTypes.kind("crystalgraphics:parameters").folder("parameters").version(1)
            .property("namespace", CgValueType.string("^(?!.*__)[A-Za-z_][A-Za-z0-9_]*$")).required().flags(CgPropertyFlag.STRUCTURAL)
            .property("base", hard("parameters")).flags(CgPropertyFlag.STRUCTURAL)
            .property("scalars", CgValueType.idList(SCALAR)).flags(CgPropertyFlag.STRUCTURAL)
            .property("vectors", CgValueType.idList(VECTOR)).flags(CgPropertyFlag.STRUCTURAL)
            .property("overrides", mapOfValues())
            .register();

    static final CgType ADJUST = CgTypes.struct("crystalgraphics:curve.adjust")
            .property("hue", FLOAT)
            .property("saturation", FLOAT)
            .property("brightness", FLOAT)
            .property("brightness_curve", CURVE)
            .property("vibrance", FLOAT)
            .property("min_alpha", FLOAT)
            .property("max_alpha", FLOAT)
            .register();

    /** {@code curves/}: a shared curve. */
    public static final CgType CURVE_KIND = CgTypes.kind("crystalgraphics:curve").folder("curves").version(1)
            .property("type", CgValueType.enumOf("float", "vector", "colour")).required().flags(CgPropertyFlag.HEADLESS)
            .property("curves", CgValueType.listOf(CURVE)).required().flags(CgPropertyFlag.HEADLESS)
            .property("adjust", CgValueType.struct(ADJUST))
            .register();

    // ── Effects and text styles ──────────────────────────────────────────────────────────

    static final CgType EFFECT_GRADIENT = CgTypes.struct("crystalgraphics:effect.gradient")
            .property("space", CgValueType.enumOf("glyph", "line", "run", "distance"))
            .property("shape", CgValueType.enumOf("linear", "radial", "conic", "two_point", "reflected", "diamond"))
            .property("angle", FLOAT).forms(CgValueForm.CONSTANT)
            .property("geometry", CgValueType.listOf(FLOAT))
            .property("spread", CgValueType.enumOf("pad", "repeat", "reflect"))
            .property("dither", BOOL)
            .property("stops", CgValueType.listOf(CgValueType.tuple(CgValueType.VALUE, FLOAT, CgValueType.ARGB))).required()
            .register();

    static final CgType EFFECT_GRADIENT_PAINT = CgTypes.struct("crystalgraphics:effect.gradient_paint")
            .property("gradient", CgValueType.struct(EFFECT_GRADIENT)).required()
            .register();

    static final CgType EFFECT_IMAGE = CgTypes.struct("crystalgraphics:effect.image")
            .property("path", STRING).required()
            .property("space", CgValueType.enumOf("glyph", "line", "run"))
            .property("scale", FLOAT).forms(CgValueForm.CONSTANT).range(0, null)
            .property("angle", FLOAT).forms(CgValueForm.CONSTANT)
            .property("phase", CgValueType.VEC2)
            .property("canvas", BOOL)
            .register();

    static final CgType EFFECT_IMAGE_PAINT = CgTypes.struct("crystalgraphics:effect.image_paint")
            .property("image", CgValueType.struct(EFFECT_IMAGE)).required()
            .register();

    static final CgType EFFECT_MATERIAL_PAINT = CgTypes.struct("crystalgraphics:effect.material_paint")
            .property("material", hard("material")).required()
            .register();

    /** One step of an effect: what it draws of the shape, its paint, and what its kind takes. */
    static final CgType EFFECT_STEP = CgTypes.element("crystalgraphics:effect.step")
            .property("kind", CgValueType.enumOf("fill", "stroke", "drop_shadow", "inner_shadow", "outer_glow",
                    "inner_glow", "bevel_highlight", "bevel_shadow", "satin"))
            .property("paint", CgValueType.oneOf(CgValueType.ARGB, CgValueType.struct(EFFECT_GRADIENT_PAINT),
                    CgValueType.struct(EFFECT_IMAGE_PAINT), CgValueType.struct(EFFECT_MATERIAL_PAINT)))
            .property("opacity", FLOAT).forms(CgValueForm.CONSTANT).range(0, 1)
            .property("blend", CgValueType.enumOf("alpha", "additive", "screen", "multiply", "overlay", "darken",
                    "lighten", "color_dodge", "color_burn", "hard_light", "soft_light", "difference",
                    "exclusion", "hue", "saturation", "color", "luminosity", "linear_burn",
                    "linear_dodge", "vivid_light", "linear_light", "pin_light", "hard_mix", "subtract_colour",
                    "divide", "darker_color", "lighter_color"))
            .property("width", FLOAT).forms(CgValueForm.CONSTANT).range(0, null)
            .property("join", CgValueType.enumOf("round", "mitre"))
            .property("align", CgValueType.enumOf("outside", "centre", "inside"))
            .property("offset", CgValueType.VEC2)
            .property("outlined", BOOL)
            .property("spread", FLOAT).forms(CgValueForm.CONSTANT)
            .property("blur", FLOAT).forms(CgValueForm.CONSTANT).range(0, null)
            .property("stencil", BOOL)
            .property("contour", STRING)
            .property("anti_aliased", BOOL)
            .property("noise", FLOAT).forms(CgValueForm.CONSTANT).range(0, 1)
            .property("distance", FLOAT).forms(CgValueForm.CONSTANT)
            // A bevel step's (CgBevel)
            .property("style", CgValueType.enumOf("inner", "outer", "emboss", "pillow", "stroke"))
            .property("chisel", BOOL)
            .property("depth", FLOAT).forms(CgValueForm.CONSTANT).range(0, 10)
            .property("size", FLOAT).forms(CgValueForm.CONSTANT).range(0, null)
            .property("down", BOOL)
            .property("soften", FLOAT).forms(CgValueForm.CONSTANT).range(0, null)
            .property("gloss", STRING)
            .property("profile", STRING)
            .property("light", CgValueType.VEC2)
            .property("invert", BOOL)
            .property("range", FLOAT).forms(CgValueForm.CONSTANT).range(0, 1)
            .property("jitter", FLOAT).forms(CgValueForm.CONSTANT).range(0, 1)
            .property("precise", BOOL)
            .property("from_centre", BOOL)
            .property("knockout", BOOL)
            .register();

    /** {@code ui/effects/}: a shape's fill, strokes, shadows and glows ({@code CgEffect}), bottom to top. */
    public static final CgType EFFECT = CgTypes.kind("crystalgraphics:effect").folder("ui/effects").version(1)
            .property("effects", CgValueType.idList(EFFECT_STEP))
            .property("light", CgValueType.VEC2)
            .register();

    /** {@code ui/text_styles/}: a face and its effect ({@code FTextBlockStyle} with its {@code FSlateFontInfo}). */
    public static final CgType TEXT_STYLE = CgTypes.kind("crystalgraphics:text_style").folder("ui/text_styles").version(2)
            .property("font", CgValueType.binaryRef("fonts"))
            .property("bold", BOOL)
            .property("size", FLOAT).forms(CgValueForm.CONSTANT).range(0, null)
            .property("letter_spacing", INT).forms(CgValueForm.CONSTANT)
            .property("skew", FLOAT).forms(CgValueForm.CONSTANT).range(-5, 5)
            .property("transform", CgValueType.enumOf("none", "upper", "lower"))
            .property("raster", CgValueType.enumOf("auto", "msdf", "bitmap"))
            .property("effect", hard("effect"))
            .property("effects", CgValueType.idList(EFFECT_STEP))
            .register();

    /**
     * {@code ui/emoji/pack.yaml}: a namespace's picture emoji ({@code CgEmojiPack}), one pack a namespace. A folder of
     * pictures with no manifest is a pack too.
     */
    public static final CgType EMOJI_PACK = CgTypes.kind("crystalgraphics:emoji_pack").folder("ui/emoji").version(1)
            .property("name", STRING)
            .property("icon", STRING)
            .property("emoji", CgValueType.mapOf(STRING))
            .register();

    static {
        CgAssetVersions.step(TEXT_STYLE, 1, CgLookKinds::textStyleFromV1);
    }

    /** A text style's {@code _v: 1} file to 2: {@code layers} are {@code effects}, each kind named for what it draws. */
    private static void textStyleFromV1(CgTreeEdit tree) {
        tree.rename("layers", "effects");
        tree.each("effects", step -> {
            CgTreeEdit.Value kind = step.get("kind");
            CgTreeEdit.Value inset = step.get("inset");
            String k = kind == null ? null : kind.asString();
            if ("outline".equals(k)) {
                step.set("kind", "stroke");
            } else if ("shadow".equals(k) || k == null && inset != null) {
                // A child patching its parent's shadow by id carries no kind: inset alone says which it now is. A v1
                // shadow with no offset stays a drop shadow, which draws as the outer glow it would be in v2
                step.set("kind", inset != null && inset.asBool() ? "inner_shadow" : "drop_shadow");
            }
            step.remove("inset");
        });
    }

    // ── Widget ───────────────────────────────────────────────────────────────────────────

    private static final CgValueType WIDGET_NAME = CgValueType.string("^[A-Za-z0-9_]+$");
    private static final CgValueType PAIR = CgValueType.VEC2;

    /** {@code FSlateBrush}: a texture, an SVG or a material, its image size, tint and draw type. */
    static final CgType WIDGET_BRUSH = CgTypes.struct("crystalgraphics:widget.brush")
            .property("texture", CgValueType.binaryRef("textures"))
            .property("svg", CgValueType.binaryRef("svg"))
            .property("material", hard("material"))
            // [x, y, w, h] and [left, top, right, bottom], in the image's pixels
            .property("region", VEC4).forms(CgValueForm.CONSTANT)
            .property("layer", INT).forms(CgValueForm.CONSTANT).range(0, null)
            .property("nine_slice", VEC4).forms(CgValueForm.CONSTANT)
            .property("tiling", CgValueType.enumOf("stretch", "repeat", "repeat_x", "repeat_y", "round", "space"))
            .property("image_size", PAIR).forms(CgValueForm.CONSTANT)
            .property("tint", VEC4).forms(CgValueForm.CONSTANT)
            .property("draw_as", CgValueType.enumOf("image", "none"))
            .register();

    static final CgType WIDGET_FILL = CgTypes.struct("crystalgraphics:widget.fill")
            .property("fill", FLOAT).forms(CgValueForm.CONSTANT).range(0, null).required()
            .register();

    /** A panel slot: a canvas's fields and a box's or a border's, each read by its parent's kind. */
    static final CgType WIDGET_SLOT = CgTypes.struct("crystalgraphics:widget.slot")
            .property("anchors", CgValueType.oneOf(PAIR, CgValueType.listOf(PAIR)))
            .property("offsets", VEC4).forms(CgValueForm.CONSTANT)
            .property("alignment", PAIR).forms(CgValueForm.CONSTANT)
            .property("auto_size", BOOL)
            .property("z_order", INT).forms(CgValueForm.CONSTANT)
            .property("padding", CgValueType.oneOf(FLOAT, VEC4))
            .property("size", CgValueType.oneOf(CgValueType.enumOf("auto"), CgValueType.struct(WIDGET_FILL)))
            .property("horizontal_alignment", CgValueType.enumOf("fill", "left", "centre", "right"))
            .property("vertical_alignment", CgValueType.enumOf("fill", "top", "centre", "bottom"))
            .register();

    /** {@code FWidgetTransform}. */
    static final CgType WIDGET_TRANSFORM = CgTypes.struct("crystalgraphics:widget.transform")
            .property("translation", PAIR).forms(CgValueForm.CONSTANT)
            .property("scale", PAIR).forms(CgValueForm.CONSTANT)
            .property("shear", PAIR).forms(CgValueForm.CONSTANT)
            .property("angle", FLOAT).forms(CgValueForm.CONSTANT)
            .register();

    /** Widgets by {@code kind}: UMG's classes the engine draws. */
    public static final CgType WIDGETS = CgTypes.dispatch("crystalgraphics:widget.widget", "kind").register();

    /** A widget kind with {@code UWidget}'s common properties. */
    private static CgType.Builder widget(String kind) {
        return CgTypes.struct("crystalgraphics:widget." + kind).onRegister(t -> WIDGETS.member(kind, t))
                .property("slot", CgValueType.struct(WIDGET_SLOT))
                .property("transform", CgValueType.struct(WIDGET_TRANSFORM))
                .property("pivot", PAIR).forms(CgValueForm.CONSTANT)
                .property("render_opacity", FLOAT).forms(CgValueForm.CONSTANT).range(0, 1)
                .property("visibility", CgValueType.enumOf("visible", "hidden", "collapsed", "hit_test_invisible",
                        "self_hit_test_invisible"));
    }

    static final CgType WIDGET_CANVAS = widget("canvas")
            .property("children", CgValueType.listOf(WIDGET_NAME))
            .register();
    static final CgType WIDGET_HORIZONTAL_BOX = widget("horizontal_box")
            .property("children", CgValueType.listOf(WIDGET_NAME))
            .register();
    static final CgType WIDGET_BORDER = widget("border")
            .property("content", WIDGET_NAME)
            .property("background", CgValueType.struct(WIDGET_BRUSH))
            .property("brush_colour", VEC4).forms(CgValueForm.CONSTANT)
            .property("content_colour_and_opacity", VEC4).forms(CgValueForm.CONSTANT)
            .register();
    /** {@code UScaleBox}: only its {@code UserSpecified} stretch is drawn, so a file names it. */
    static final CgType WIDGET_SCALE_BOX = widget("scale_box")
            .property("content", WIDGET_NAME)
            .property("stretch", CgValueType.enumOf("user_specified")).required()
            .property("user_specified_scale", FLOAT).forms(CgValueForm.CONSTANT).range(0, null).defaultValue(1.0)
            .register();
    static final CgType WIDGET_RETAINER_BOX = widget("retainer_box")
            .property("content", WIDGET_NAME)
            .property("effect", hard("material"))
            .property("texture_parameter", STRING).defaultValue("Texture")
            .property("blur", FLOAT).forms(CgValueForm.CONSTANT).range(0, null)
            .property("blur_axis", CgValueType.enumOf("both", "horizontal", "vertical")).defaultValue("both")
            .register();
    static final CgType WIDGET_IMAGE = widget("image")
            .property("brush", CgValueType.struct(WIDGET_BRUSH))
            .property("colour_and_opacity", VEC4).forms(CgValueForm.CONSTANT)
            .register();
    static final CgType WIDGET_TEXT_BLOCK = widget("text_block")
            .property("text", STRING)
            .property("style", hard("text_style"))
            .property("colour_and_opacity", VEC4).forms(CgValueForm.CONSTANT)
            .property("justification", CgValueType.enumOf("left", "centre", "right"))
            .property("wrap", FLOAT).forms(CgValueForm.CONSTANT).range(0, null)
            .register();
    static final CgType WIDGET_USER_WIDGET = widget("user_widget")
            .property("widget", hard("widget"))
            .property("colour_and_opacity", VEC4).forms(CgValueForm.CONSTANT)
            .register();

    /** {@code widgets/}: a widget blueprint's tree, its widgets by name ({@code UWidgetTree}). */
    public static final CgType WIDGET = CgTypes.kind("crystalgraphics:widget").folder("widgets").version(1)
            .property("root", WIDGET_NAME)
            .property("widgets", CgValueType.mapOf(WIDGET_NAME, CgValueType.dispatch(WIDGETS)))
            .register();

    static void register() {
    }
}
