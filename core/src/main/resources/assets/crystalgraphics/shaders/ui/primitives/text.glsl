// One text layer on one glyph quad: its coverage times a paint (CgTextBatch), as Slate's GetSdfTextElementColor. The
// `text` engine buffer's file, included after quad's and clip's declarations; MSDF_MODE is the material's own keyword.
//
// A quad's slots, as CgTextBatch writes them:
//   CG_QUAD_COLOR   the layer's colour: the paint's (or white under a gradient or material) times the draw's tint
//                   and the layer's opacity
//   CG_QUAD_CUSTOM0 a gradient fill or outline: (a, b, c, 0), t = a + b*u + c*v over the quad's corners; a material
//                   layer's (u0, v0, du, dv) of the run; 0 for none; a shadow: its kind as a negative w (below)
//   CG_QUAD_STEP    the CgEffectSteps record of a gradient or picture paint, 0 for none
//   CG_QUAD_PAINT_RECT, _ASPECT  how the quad maps onto what that paint spans (CgEffectPaintQuads.map)
//   CG_QUAD_CUSTOM1 (width in atlas texels, align, ring, pxRange); pxRange negative for a stencil step, whose material
//                   decides its coverage (CgEffect.Step.stencil, Unreal's bMaterialIsStencil)
//                   align: 0 centred, 1 outside, 2 inside; + 3 for a round join      @see CgEffect.Align, Join
//                   ring:  1 draws the ring alone (an outline over a fill); 0 the grown glyph
//                   pxRange: the range the glyph's own atlas band was made at        @see CgMsdfAtlasConfig#WIDE_PX_RANGE
//   CG_QUAD_CUSTOM2 atlas texels per unit (an em of text, a picture's local unit): a fill's size fade
//                   (CgTextGamma) and every step's CgUiInput.distance; 0 for neither
// A width in texels is stretched with the glyph by an anisotropic transform.
//
// A shadow's -kind in custom0.w; its opacity is the colour's alpha:
//   kind  mode    custom0                            custom1                                      quad
//   -1    field   (0, 0, sigmaTexels)                (strokeTexels, align, spreadTexels, pxRange) glyph, offset
//   -2    field   (offsetU, offsetV, sigmaTexels)    (strokeTexels, align, spreadTexels, pxRange) glyph
//   -3    bitmap  (unused)                           (unused)                                     the cell
//   -7    field   (1 highlight 0 shadow, 0, softenTexels) (sizeTexels, strokeGrow, strokeWidth, pxRange) glyph
//   -8    field   (halfOffsetU, halfOffsetV, sigmaTexels) (invert, mtsdf, 0, pxRange)              glyph
//   -4    either  (invSixSigmaU, invSixSigmaV, 0)    inset rect (L, T, R, B)                      rect + 3 sigma
//   -5    either  (offsetU, offsetV, invSixSigmaU)   (invSixSigmaV, spreadU, spreadV, 0)          the rect
// -4 and -5 sample nothing and are tested first. @see CgTextShadowPlan
//
// A picture glyph (an emoji) is -6 in custom0.w, bitmap mode, over a premultiplied colour atlas: custom1.x 1 draws its
// own colours (the surface's, Effect.primitive), 0 its silhouette in the colour (a sharp shadow). Coverage is its alpha.
// A -1 with a sigma blurs from the field (a picture's shadow, CgPictureEffects); text blurs with a cell (-3) instead.

#include "crystalgraphics:shaders/ui/primitives/texel.glsl"
#include "crystalgraphics:shaders/ui/primitives/rect_blur.glsl"
#include "crystalgraphics:shaders/ui/primitives/text_gamma.glsl"
#include "crystalgraphics:shaders/paint/gradient.glsl"

// Fragment-only: derivatives. Guarded by the stages that cannot have them.
#if !defined(CG_VERTEX_STAGE) && !defined(CG_COMPUTE_STAGE)

/** A material layer's 0 to 1 across the whole text (Slate's font-material UVs); a shadow's from its paint rect. */
vec2 cg_text_run_uv(vec2 param) {
    return CG_QUAD_CUSTOM0.w < 0.0 ? CG_QUAD_PAINT_RECT.xy + param * CG_QUAD_PAINT_RECT.zw
                                   : CG_QUAD_CUSTOM0.xy + param * CG_QUAD_CUSTOM0.zw;
}

/** The glyph's signed distance at uv, 0.5 on its edge, more inside: a distance-field atlas's median. */
float cg_text_distance(sampler2DArray atlas, vec2 uv, float atlasLayer) {
    vec3 f = texture(atlas, vec3(uv, atlasLayer)).rgb;
    return max(min(f.r, f.g), min(max(f.r, f.g), f.b));
}

/** Whether this quad's step is a stencil one: its material's alpha is its coverage (CgEffect.Step.stencil). */
bool cg_text_stencil() {
    return CG_QUAD_CUSTOM1.w < 0.0 && CG_QUAD_CUSTOM0.w > -3.5;
}

// A shadow's or glow's falloff v through its step's contour and noise (CgContour, CgEffect.Step.noise); param is the
// quad's corner. Called where every shadow kind ends, before an inner one's clip.
float cg_text_falloff(float v, vec2 param, sampler2D ramps) {
    if (CG_QUAD_STEP <= 0) return v;
    vec4 f = EFFECT_STEP_DATA(CG_QUAD_STEP).falloff;
    vec4 more = EFFECT_STEP_DATA(CG_QUAD_STEP).light;
    // Lit from the centre, then spent over the Range: Photoshop's contour(min(v / range, 1))
    if ((int(more.z) & 2) != 0) v = 1.0 - v;
    if (more.x > 0.0 && more.x < 1.0) v = min(v / more.x, 1.0);
    if (f.x > 0.0) {
        vec2 row = vec2(255.0 / 256.0, 0.5 / 256.0);
        float c;
        if (f.z > 0.5) {
            float w = fwidth(v) * 0.25;
            c = 0.25 * (texture(ramps, vec2(clamp(v - 1.5 * w, 0.0, 1.0) * row.x + row.y, f.x)).r
                    + texture(ramps, vec2(clamp(v - 0.5 * w, 0.0, 1.0) * row.x + row.y, f.x)).r
                    + texture(ramps, vec2(clamp(v + 0.5 * w, 0.0, 1.0) * row.x + row.y, f.x)).r
                    + texture(ramps, vec2(clamp(v + 1.5 * w, 0.0, 1.0) * row.x + row.y, f.x)).r);
        } else {
            c = texture(ramps, vec2(clamp(v, 0.0, 1.0) * row.x + row.y, f.x)).r;
        }
        // An outer one ends where its falloff did, whatever the curve says at 0: Photocraft's glow_reach_edge, full at
        // 0.12 of the coverage
        v = f.w > 0.5 ? min(c, max(clamp(v / 0.12, 0.0, 1.0), v)) : c;
    }
    if (f.y > 0.0 && v > 0.0) {
        // Photocraft's effect noise (paint.rs, MIT/Apache-2.0) and its hash, on a pixel grid fixed to the quad
        uvec2 at = uvec2(ivec2(floor(param / max(fwidth(param), vec2(1.0e-6)))));
        uint h = at.x * 0x8da6b343u ^ at.y * 0xd8163841u ^ 0x9e3779b9u;
        h ^= h >> 15;
        h *= 0x2c1b3c6du;
        h ^= h >> 12;
        float n = float(h & 0xffffu) / 65536.0;
        if (v >= 0.95) v = clamp(v * (1.0 + (n - 0.5) * 2.0 * f.y), 0.0, 1.0);
        else if (n < min(1.0, f.y * (1.0 - v) * (0.22 + 0.024 / v))) v = 0.0;
        else v = clamp(v * (1.0 + 2.0 * f.y * n), 0.0, 1.0);
    }
    return v;
}

// How steep a bevel is where the signed distance is d texels (positive inside), up the way d rises: Photocraft's height
// profiles (bevel.rs, MIT/Apache-2.0) differentiated. Smooth is the tent-blurred edge, whose slope falls from depth at
// the edge; a chisel is a flat facet of half the depth.
float cg_text_bevel_slope(float d, float size, float style, bool smooth_) {
    bool both = style > 1.5 && style < 3.5;                  // emboss, pillow: half in, half out
    float width = both ? size * 0.5 : size;
    float away = style > 0.5 && style < 1.5 ? -d : both ? abs(d) : d;
    if (away < -0.5 || away >= width) return 0.0;
    float slope = smooth_ ? 1.0 - max(away, 0.0) / width : 0.5 * clamp(width - away, 0.0, 1.0);
    return style > 2.5 && style < 3.5 && d < 0.0 ? -slope : slope;
}

// The distance a bevel shades by: the true one where the field keeps it (MTSDF, custom0.y), else the median
float cg_text_bevel_field(sampler2DArray atlas, vec2 uv, float atlasLayer) {
    vec4 f = texture(atlas, vec3(uv, atlasLayer));
    return CG_QUAD_CUSTOM0.y > 0.5 ? f.a : max(min(f.r, f.g), min(max(f.r, f.g), f.b));
}

// A bevel's lit or unlit side on this fragment: the field's gradient says which way the slope faces, the profile how
// steep, the step's light how it shades (Photocraft's bevel_maps). A rotated element turns its light with it.
float cg_text_bevel(sampler2DArray atlas, vec2 uv, float atlasLayer, vec2 param, float pxRange, float screenPxRange,
                    float shapeCoverage, sampler2D ramps) {
    vec4 light = EFFECT_STEP_DATA(CG_QUAD_STEP).light;
    vec4 bevel = EFFECT_STEP_DATA(CG_QUAD_STEP).bevel;
    float style = bevel.x, size = max(CG_QUAD_CUSTOM1.x, 1.0e-3), soften = CG_QUAD_CUSTOM0.z;
    float grow = CG_QUAD_CUSTOM1.y, stroke = CG_QUAD_CUSTOM1.z;
    float texelsPerPx = pxRange / max(screenPxRange, 1.0e-6);
    // The gradient is taken over a radius that rounds corners: wider for a smooth bevel, and by soften
    // And never under a couple of the field's 8-bit steps, or a chisel's flat face is streaked by them
    float r = max(max(texelsPerPx, soften), bevel.y > 0.5 ? size * 0.25 : 0.0);
    r = max(r, max(pxRange / 16.0, 1.0));
    vec2 texel = r / vec2(textureSize(atlas, 0).xy);
    vec2 way = sign(vec2(dFdx(uv.x) * dFdx(param.x) + dFdy(uv.x) * dFdy(param.x),
                         dFdx(uv.y) * dFdx(param.y) + dFdy(uv.y) * dFdy(param.y)));
    float d = (cg_text_bevel_field(atlas, uv, atlasLayer) - 0.5) * pxRange + grow;
    vec2 g = vec2(cg_text_bevel_field(atlas, uv + vec2(texel.x * way.x, 0.0), atlasLayer)
                        - cg_text_bevel_field(atlas, uv - vec2(texel.x * way.x, 0.0), atlasLayer),
                  cg_text_bevel_field(atlas, uv + vec2(0.0, texel.y * way.y), atlasLayer)
                        - cg_text_bevel_field(atlas, uv - vec2(0.0, texel.y * way.y), atlasLayer));
    vec4 cell = CG_QUAD_UV_RECT;
    if (any(lessThan(uv - texel, cell.xy)) || any(greaterThan(uv + texel, cell.zw))) g = vec2(0.0);
    float len = length(g);
    float slope = len < 1.0e-5 ? 0.0 : cg_text_bevel_slope(d, size, style, bevel.y > 0.5) * light.w;
    vec2 row = vec2(255.0 / 256.0, 0.5 / 256.0);
    if (bevel.w > 0.0 && slope != 0.0) {
        // The profile's contour bends the height, so the slope is scaled by the curve's own where the height is
        float h = clamp((style > 0.5 && style < 1.5 ? size + d : d) / size, 0.0, 1.0);
        slope *= (texture(ramps, vec2(clamp(h + 0.02, 0.0, 1.0) * row.x + row.y, bevel.w)).r
                - texture(ramps, vec2(clamp(h - 0.02, 0.0, 1.0) * row.x + row.y, bevel.w)).r) * 25.0;
    }
    // Across a face the distance rises by the whole 2r between the taps. On a ridge, where two sides meet, it barely
    // rises and its direction is noise: the slope flattens there instead
    float face = smoothstep(0.7 * r / pxRange, 1.3 * r / pxRange, len);
    vec3 n = normalize(vec3(-(len < 1.0e-5 ? vec2(0.0) : g / len) * slope * face, 1.0));
    float shade = dot(n, light.xyz);
    if (bevel.z > 0.0) shade = texture(ramps, vec2(clamp(shade, 0.0, 1.0) * row.x + row.y, bevel.z)).r;
    float k = shade - light.z;
    float side = CG_QUAD_CUSTOM0.x > 0.5 ? clamp(k / max(1.0 - light.z, 1.0e-3), 0.0, 1.0)
                                         : clamp(-k / max(light.z, 1.0e-3), 0.0, 1.0);
    // Where it shows: inside the shape, outside it within the size, both, or the stroke's band
    float within = clamp((size + d) * screenPxRange / pxRange + 0.5, 0.0, 1.0);
    float region;
    if (style < 0.5) region = shapeCoverage;
    else if (style < 1.5) region = (1.0 - shapeCoverage) * within;
    else if (style < 3.5) region = max(shapeCoverage, clamp((size * 0.5 + d) * screenPxRange / pxRange + 0.5, 0.0, 1.0));
    else {
        float inner = clamp((d - stroke) * screenPxRange / pxRange + 0.5, 0.0, 1.0);
        region = max(clamp(d * screenPxRange / pxRange + 0.5, 0.0, 1.0) - inner, 0.0);
    }
    return side * region;
}

// How much of a copy of the shape, blurred by sigma texels, covers uv; nothing past the glyph's cell
float cg_text_satin_copy(sampler2DArray atlas, vec2 uv, float atlasLayer, float pxRange, float sigma) {
    vec4 cell = CG_QUAD_UV_RECT;
    if (any(lessThan(uv, cell.xy)) || any(greaterThan(uv, cell.zw))) return 0.0;
    vec4 f = texture(atlas, vec3(uv, atlasLayer));
    float d = ((CG_QUAD_CUSTOM1.y > 0.5 ? f.a : max(min(f.r, f.g), min(max(f.r, f.g), f.b))) - 0.5) * pxRange;
    return 0.5 * (1.0 + rect_blur_erf(d / (sigma * 1.41421356)));
}

// The step's flags: 1 precise, 2 from the centre, 4 knocks out
int cg_text_flags() {
    return CG_QUAD_STEP > 0 ? int(EFFECT_STEP_DATA(CG_QUAD_STEP).light.z) : 0;
}

/**
 * The step's coverage on this fragment, and in distance the shape's for a material (CgUiInput.distance: signed and
 * true distance in units, screen pixels per unit, this coverage), as Slate's GetFontSignedDistanceData. No discard:
 * it runs before the material, which may take derivatives.
 */
float cg_text_coverage(sampler2DArray atlas, vec2 uv, float atlasLayer, vec2 param, vec4 gammaSmall,
                       vec4 gammaLarge, sampler2D ramps, out vec4 distance, out float paintDistance) {
    vec3 uvw = vec3(uv, atlasLayer);
    distance = vec4(0.0, 0.0, 0.0, 1.0);
    paintDistance = 0.0;
    float shadowKind = CG_QUAD_CUSTOM0.w;
    float coverage;
    // -7 is a bevel, which the field path below takes
    if (shadowKind < -5.5 && shadowKind > -6.5) {
        coverage = texture(atlas, uvw).a;
        distance.w = coverage;
        return coverage;
    }
    if (shadowKind < -3.5 && shadowKind > -5.5) {
        coverage = shadowKind > -4.5
                ? rect_shadow_outer(param, CG_QUAD_CUSTOM0.xy, CG_QUAD_CUSTOM1)
                : rect_shadow_inset(param, CG_QUAD_CUSTOM0.xy, vec2(CG_QUAD_CUSTOM0.z, CG_QUAD_CUSTOM1.x),
                                    CG_QUAD_CUSTOM1.yz);
        coverage = cg_text_falloff(coverage, param, ramps);
        distance.w = coverage;
        return coverage;
    }
#ifdef MSDF_MODE
    vec4 fieldSample = texture(atlas, uvw);
    vec3 field = fieldSample.rgb;
    float signedDistance = max(min(field.r, field.g), min(max(field.r, field.g), field.b));

    vec4 strokeParams = CG_QUAD_CUSTOM1;
    float pxRange = abs(strokeParams.w);
    vec2 atlasSize = vec2(textureSize(atlas, 0).xy);

    // The Jacobian, not fwidth, which is wrong under skew and rotation: Skia's GrDistanceFieldA8TextGeoProc.
    vec2 distGrad = vec2(dFdx(signedDistance), dFdy(signedDistance));
    float gradLenSq = dot(distGrad, distGrad);
    distGrad = gradLenSq < 1.0e-8 ? vec2(0.70710678) : distGrad * inversesqrt(gradLenSq);
    vec2 jdx = dFdx(uv) * atlasSize;   // texels crossed per screen px in x
    vec2 jdy = dFdy(uv) * atlasSize;
    vec2 texelStep = vec2(distGrad.x * jdx.x + distGrad.y * jdy.x, distGrad.x * jdx.y + distGrad.y * jdy.y);
    float screenPxRange = max(pxRange / max(length(texelStep), 1.0e-6), 1.0);
    float screenPxDist = screenPxRange * (signedDistance - 0.5);
    float opacity = clamp(screenPxDist + 0.5, 0.0, 1.0);

    if (shadowKind < -7.5) {
        // Photocraft's satin_map (bevel.rs, MIT/Apache-2.0): the difference of two copies shifted apart, through the
        // contour read from its far end, inverted after it, inside the shape
        float sigma = max(CG_QUAD_CUSTOM0.z, 0.75 * pxRange / screenPxRange);
        float m = abs(cg_text_satin_copy(atlas, uv - CG_QUAD_CUSTOM0.xy, atlasLayer, pxRange, sigma)
                - cg_text_satin_copy(atlas, uv + CG_QUAD_CUSTOM0.xy, atlasLayer, pxRange, sigma));
        float contour = CG_QUAD_STEP > 0 ? EFFECT_STEP_DATA(CG_QUAD_STEP).falloff.x : 0.0;
        if (contour > 0.0) {
            m = abs(texture(ramps, vec2((1.0 - m) * 255.0 / 256.0 + 0.5 / 256.0, contour)).r
                    - texture(ramps, vec2(255.5 / 256.0, contour)).r);
        }
        if (CG_QUAD_CUSTOM1.x > 0.5) m = 1.0 - m;
        coverage = m * opacity;
        distance.w = coverage;
        return coverage;
    }
    if (shadowKind < -6.5) {
        coverage = cg_text_bevel(atlas, uv, atlasLayer, param, pxRange, screenPxRange, opacity, ramps);
        distance.w = coverage;
        return coverage;
    }

    // How far past the edge the field reaches, in field units, less a texel of headroom (Skia's SK_DistanceFieldInset)
    // or a screen pixel when minified. @see CgStrokeFieldRangeTest, CgAnisotropicFieldRangeTest
    float reachField = max(0.5 - max(1.0 / max(screenPxRange, 1.0e-6), 1.0 / max(pxRange, 1.0e-6)), 0.0);
    float widthField = strokeParams.x / max(pxRange, 1.0e-6);
    float roundJoin = step(2.5, strokeParams.y);
    float align = strokeParams.y - 3.0 * roundJoin;
    float outward = align < 0.5 ? widthField * 0.5 : align < 1.5 ? widthField : 0.0;
    float inward = widthField - outward;

    // Where this fragment is for a distance gradient: 0 at the edge, 1 at the step's reach, in texels
    float outTexels = (0.5 - fieldSample.a) * pxRange;
    if (shadowKind < -0.5) {
        float sigmaTexels = CG_QUAD_CUSTOM0.z;
        float stepReach = strokeParams.z + 2.0 * sigmaTexels;
        if (stepReach <= 0.0) stepReach = 0.5 * pxRange;
        paintDistance = shadowKind > -1.5 ? (outTexels - outward * pxRange) / stepReach
                : (-outTexels - inward * pxRange) / stepReach;
    } else if (strokeParams.x > 0.0) {
        paintDistance = (outTexels + inward * pxRange) / max(strokeParams.x, 1.0e-6);
    } else {
        paintDistance = -outTexels / (0.5 * pxRange);
    }

    if (shadowKind < -0.5) {
        float spreadField = strokeParams.z / max(pxRange, 1.0e-6);
        if (shadowKind > -1.5) {
            // Outer: the glyph (with its outline's outer edge, outlined) grown by the spread along the true distance.
            float edge = roundJoin > 0.5 && outward > 0.0 ? screenPxRange * (fieldSample.a - 0.5) : screenPxDist;
            coverage = clamp(edge + min(outward, reachField) * screenPxRange + 0.5, 0.0, 1.0);
            float outerSigmaTexels = CG_QUAD_CUSTOM0.z;
            if (outerSigmaTexels > 0.0) {
                // Blurred: a Gaussian past the grown edge from the true distance, as the inset hole's, with half a
                // screen pixel of antialiasing added in quadrature.
                float grownTexels = (fieldSample.a - 0.5 + min(outward + spreadField, reachField)) * pxRange;
                float aaTexels = 0.5 * pxRange / max(screenPxRange, 1.0e-6);
                float sigma = sqrt(outerSigmaTexels * outerSigmaTexels + aaTexels * aaTexels);
                coverage = (cg_text_flags() & 1) != 0 ? clamp(1.0 + grownTexels / (2.0 * sigma), 0.0, 1.0)
                        : 0.5 * (1.0 + rect_blur_erf(grownTexels / (sigma * 1.41421356)));
            } else if (spreadField > 0.0) {
                float grown = min(outward + spreadField, reachField);
                coverage = max(coverage, clamp(screenPxRange * (fieldSample.a - 0.5) + grown * screenPxRange + 0.5,
                                               0.0, 1.0));
            }
            coverage = cg_text_falloff(coverage, param, ramps);
            if ((cg_text_flags() & 4) != 0) {
                // The shape erases what lies under it
                vec2 under = uv + CG_QUAD_CUSTOM0.xy;
                vec4 cellRect = CG_QUAD_UV_RECT;
                if (all(greaterThanEqual(under, cellRect.xy)) && all(lessThanEqual(under, cellRect.zw))) {
                    float shape = cg_text_distance(atlas, under, atlasLayer) - 0.5;
                    coverage *= 1.0 - clamp(screenPxRange * shape + 0.5, 0.0, 1.0);
                }
            }
        } else {
            // Inset: inside the glyph (less its outline's inner part), the canvas outside a hole of the glyph shrunk
            // by the outline and spread, seen through the offset.
            float clipCoverage = clamp(screenPxDist - min(inward, reachField) * screenPxRange + 0.5, 0.0, 1.0);
            vec2 holeUv = uv - CG_QUAD_CUSTOM0.xy;
            vec4 cellRect = CG_QUAD_UV_RECT;
            float holeCoverage = 0.0;
            if (all(greaterThanEqual(holeUv, cellRect.xy)) && all(lessThanEqual(holeUv, cellRect.zw))) {
                vec4 holeField = texture(atlas, vec3(holeUv, atlasLayer));
                float shrink = min(inward + spreadField, reachField);
                float holeSigmaTexels = CG_QUAD_CUSTOM0.z;
                if (holeSigmaTexels > 0.0) {
                    // A blurred hole: a Gaussian past the shrunk edge from the true distance, with half a screen
                    // pixel of antialiasing added in quadrature.
                    float holeTexels = (holeField.a - 0.5 - shrink) * pxRange;
                    float aaTexels = 0.5 * pxRange / max(screenPxRange, 1.0e-6);
                    float holeSigma = sqrt(holeSigmaTexels * holeSigmaTexels + aaTexels * aaTexels);
                    holeCoverage = (cg_text_flags() & 1) != 0 ? clamp(holeTexels / (2.0 * holeSigma), 0.0, 1.0)
                            : 0.5 * (1.0 + rect_blur_erf(holeTexels / (holeSigma * 1.41421356)));
                } else {
                    float holeDistance = spreadField > 0.0 ? holeField.a
                            : max(min(holeField.r, holeField.g), min(max(holeField.r, holeField.g), holeField.b));
                    holeCoverage = clamp(screenPxRange * (holeDistance - 0.5) - shrink * screenPxRange + 0.5, 0.0, 1.0);
                }
            }
            coverage = clipCoverage * cg_text_falloff(1.0 - holeCoverage, param, ramps);
        }
    } else if (strokeParams.x > 0.0) {
        // An outline: the grown glyph, or the ring alone over a fill, as a difference of coverages so a sub-pixel ring
        // fades rather than flickers. A round join's outer edge reads the true distance (MTSDF alpha), which rounds
        // a corner the median mitres.
        float outerDist = roundJoin > 0.5 && outward > 0.0 ? screenPxRange * (fieldSample.a - 0.5) : screenPxDist;
        float ringOuter = clamp(outerDist + min(outward, reachField) * screenPxRange + 0.5, 0.0, 1.0);
        float ringInner = clamp(screenPxDist - min(inward, reachField) * screenPxRange + 0.5, 0.0, 1.0);
        coverage = strokeParams.z > 0.5 ? max(ringOuter - ringInner, 0.0) : ringOuter;
    } else {
        // A fill. The em on screen: texels per em over texels per screen pixel, from the Jacobian's area.
        float emPx = CG_QUAD_CUSTOM2 / sqrt(max(abs(jdx.x * jdy.y - jdx.y * jdy.x), 1.0e-8));
        coverage = text_gamma_fill(opacity, emPx, gammaSmall, gammaLarge, u_TextGammaSmall, u_TextGammaLarge,
                                   u_TextGammaRamp);
    }
    float texelsPerUnit = CG_QUAD_CUSTOM2;
    if (texelsPerUnit > 0.0) {
        float unitsPerTexel = 1.0 / texelsPerUnit;
        distance.xyz = vec3((signedDistance - 0.5) * pxRange * unitsPerTexel, (fieldSample.a - 0.5) * pxRange * unitsPerTexel,
                            screenPxRange / pxRange * texelsPerUnit);
    }
#else
    if (shadowKind < -2.5) {
        // A shadow cell: bilinear by hand, half a texel inside its rect, since the atlas samples nearest.
        vec2 cellSize = vec2(textureSize(atlas, 0).xy);
        vec4 cellRect = CG_QUAD_UV_RECT;
        vec2 halfTexel = 0.5 / cellSize;
        vec2 st = clamp(uv, cellRect.xy + halfTexel, cellRect.zw - halfTexel) * cellSize - 0.5;
        vec2 base = floor(st);
        vec2 weight = st - base;
        float c00 = texture(atlas, vec3((base + vec2(0.5, 0.5)) / cellSize, atlasLayer)).r;
        float c10 = texture(atlas, vec3((base + vec2(1.5, 0.5)) / cellSize, atlasLayer)).r;
        float c01 = texture(atlas, vec3((base + vec2(0.5, 1.5)) / cellSize, atlasLayer)).r;
        float c11 = texture(atlas, vec3((base + vec2(1.5, 1.5)) / cellSize, atlasLayer)).r;
        coverage = cg_text_falloff(mix(mix(c00, c10, weight.x), mix(c01, c11, weight.x), weight.y), param, ramps);
    } else {
        vec2 bitmapSize = vec2(textureSize(atlas, 0).xy);
        vec2 bdx = dFdx(uv) * bitmapSize;
        vec2 bdy = dFdy(uv) * bitmapSize;
        // A nearest-sampled bitmap glyph not drawn texel for texel (rotated, or moved or scaled by a node the compositor
        // moves) takes the texel filter (canvas/primitives/texel.glsl): nearest drops or doubles a column per glyph, so
        // each letter steps on its own while the scale animates, and jumps whole pixels while it slides.
        bool oneToOne = all(lessThan(abs(vec4(abs(bdx.x) - 1.0, bdx.y, bdy.x, abs(bdy.y) - 1.0)), vec4(1.0e-4)));
        // Text at rest has each fragment on a texel's centre; a slide by part of a pixel takes it off
        bool onTexel = all(lessThan(abs(fract(uv * bitmapSize) - 0.5), vec2(0.02)));
        float bitmap = CG_QUAD_EDGE_ROTATED || !oneToOne
                ? cg_texel_aa_sample(atlas, uvw, CG_QUAD_UV_RECT, CG_QUAD_EDGE_FILTER).r
                // A filter one pixel wide is bilinear, held inside the glyph: its neighbour in the atlas touches it
                : onTexel ? texture(atlas, uvw).r : cg_texel_aa_sample(atlas, uvw, CG_QUAD_UV_RECT, 1.0).r;
        float emPx = CG_QUAD_CUSTOM2 / sqrt(max(abs(bdx.x * bdy.y - bdx.y * bdy.x), 1.0e-8));
        coverage = text_gamma_fill(bitmap, emPx, gammaSmall, gammaLarge, u_TextGammaSmall, u_TextGammaLarge,
                                   u_TextGammaRamp);
    }
#endif
    distance.w = coverage;
    return coverage;
}

/**
 * A step on this fragment, premultiplied: paint (straight alpha) under coverage k, inside the box's clip. Discards
 * what it covers nothing of.
 */
vec4 cg_text_write(vec4 paint, float k, float boxClip) {
    float a = paint.a * k;
    if (a <= (1.0 / 255.0)) discard;
    vec4 color = vec4(paint.rgb * a, a) * boxClip;
    // A world label's depth pass writes its solid core alone (CgTextBatch.drawCapturedDepth).
    if (color.a < u_TextCut.x) discard;
    return color;
}

// The step's gradient or picture at this fragment, straight alpha; white for a plain step. param is the quad's corner.
vec4 cg_text_step_paint(vec2 param, float paintDistance, sampler2D ramps, sampler2DArray pattern,
                        float patternFrame) {
    vec4 paint = EFFECT_STEP_DATA(CG_QUAD_STEP).paint;
    if (paint.x < 0.5) return vec4(1.0);
    vec4 geo = EFFECT_STEP_DATA(CG_QUAD_STEP).geometry;
    vec4 extra = EFFECT_STEP_DATA(CG_QUAD_STEP).extra;
    vec4 rect = CG_QUAD_PAINT_RECT;
    if (paint.x > 2.5) {
        vec2 st = rect.xy + param * rect.zw;
        if (paint.y > 0.5) {
            vec2 p = st - extra.xy;
            float c = cos(geo.z), s = sin(geo.z);
            st = fract(vec2(c * p.x + s * p.y, c * p.y - s * p.x) / geo.xy);
        }
        vec4 texel = texture(pattern, vec3(st, patternFrame));
        // A vector tile is premultiplied, as the canvas drew it; every other picture is straight
        if (paint.z > 0.5 && texel.a > 0.0) texel.rgb /= texel.a;
        return texel;
    }
    float t = paintDistance;
    if (paint.x < 1.5) {
        int shape = int(paint.z + 0.5);
        if (shape == CG_GRADIENT_LINEAR || shape == CG_GRADIENT_REFLECTED || shape == CG_GRADIENT_TWO_POINT) {
            t = rect.x + rect.y * param.x + rect.z * param.y;
            if (shape == CG_GRADIENT_REFLECTED) t = abs(2.0 * t - 1.0);
        } else {
            vec2 st = rect.xy + param * rect.zw;
            if (shape == CG_GRADIENT_RADIAL) t = cg_gradient_radial_t(st, geo.xy, geo.zw);
            else if (shape == CG_GRADIENT_DIAMOND) t = cg_gradient_diamond_t(st, geo.xy, geo.zw);
            else {
                vec2 box = vec2(CG_QUAD_PAINT_ASPECT, 1.0);
                t = cg_gradient_conic_t(st * box, geo.xy * box, geo.z / 360.0);
            }
        }
    }
    float jitter = EFFECT_STEP_DATA(CG_QUAD_STEP).light.y;
    // A distance gradient's place scattered per pixel: Photoshop's glow Jitter. A bevel's record keeps its light here,
    // and its paint is a colour
    if (jitter > 0.0 && paint.x > 1.5) t = clamp(t + (hash12(gl_FragCoord.xy) - 0.5) * 2.0 * jitter, 0.0, 1.0);
    t = cg_gradient_spread(t, extra.x, extra.y, int(paint.w + 0.5));
    vec4 colour = texture(ramps, vec2(clamp(t, 0.0, 1.0), paint.y));
    if (extra.z > 0.5) colour.rgb += (hash12(gl_FragCoord.xy) - 0.5) / 255.0;
    return colour;
}

#endif
