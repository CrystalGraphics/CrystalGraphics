// CgTextDemo's effect materials: a stencil step's paint (CgEffect.Step.stencil) that draws its own edge from the
// shape's distance (CgUiInput.distance, Unreal's Font Signed Distance), on text and on a picture alike. One program,
// its look picked by _Effect, each a material definition with its own value.
//
//   0 flames: an outer glow whose edge noise pushes out and up, white at the shape, red at the tips
//   1 burning: a fill eaten in from its edge, a glowing rim where it burns
//   2 flicker: a stroke whose width trembles along it
#domain ui
#include "crystalgraphics:shaders/lib/noise.glsl"
Material { Primitive Effect }

Properties {
    _Effect ("Which effect: 0 flames, 1 burning, 2 flicker", float) = 0
    _Reach  ("How far the effect reaches from the edge, in the shape's units (an em of text)", float) = 0.18
}

// Coverage of everything inside distance d (+ inside), antialiased over a screen pixel; pxPerUnit = distance.z.
float shape_cover(float d, float pxPerUnit) {
    return clamp(d * pxPerUnit + 0.5, 0.0, 1.0);
}

void surface(in CgUiInput i, inout CgUiSurface s) {
    float t = CG_TIME;
    float d = i.distance.y;                        // the true distance: round at the corners, as flames are
    float px = max(i.distance.z, 1.0e-4);
    float reach = _Reach;
    // Where this fragment stands on the canvas, in the shape's units: continuous from one glyph's quad to the next.
    vec2 canvas = QUAD_DATA(CG_INSTANCE_ID).origin.xy + i.param.x * QUAD_DATA(CG_INSTANCE_ID).right.xy
            + i.param.y * QUAD_DATA(CG_INSTANCE_ID).up.xy;
    vec2 p = canvas / px;
    int effect = int(_Effect + 0.5);
    if (effect == 1) {
        // Burning: the edge eaten inward by noise, charred inside its rim, the rim glowing.
        float n = fbm4(p * 6.0 + vec2(0.0, t * 0.6));
        float edge = d - reach * n;
        float rim = 1.0 - clamp(edge / max(reach * 0.5, 1.0e-4), 0.0, 1.0);
        vec3 glow = mix(vec3(1.0, 0.35, 0.05), vec3(1.0, 0.9, 0.5), rim * rim);
        s.color = vec4(mix(i.color.rgb, glow, rim), i.color.a * shape_cover(edge, px));
    } else if (effect == 2) {
        // Flicker: the stroke's band, its width (custom1.x over custom2: texels over texels per unit) trembling.
        float width = CG_QUAD_CUSTOM1.x / max(CG_QUAD_CUSTOM2, 1.0e-4);
        float n = fbm4(vec2(p.x * 3.0, t * 9.0) + p.y);
        float w = width * (0.55 + 0.9 * n);
        float band = shape_cover(d + w, px) - shape_cover(d, px);
        s.color = vec4(i.color.rgb * (0.8 + 0.4 * n), i.color.a * max(band, 0.0));
    } else {
        // Flames: the glow's edge pushed out by noise rising through it, hottest at the shape.
        vec2 q = vec2(p.x * 4.0, p.y * 3.0 + t * 2.6);
        float n = fbm4(q) * 0.7 + fbm4(q * 2.1 + vec2(0.0, t * 1.7)) * 0.3;
        float edge = d + reach * (0.35 + 1.3 * n);
        float heat = clamp(1.0 + d / max(reach, 1.0e-4), 0.0, 1.0);   // 1 at the shape, 0 a reach out
        vec3 c = mix(vec3(0.55, 0.05, 0.0), vec3(1.0, 0.4, 0.05), smoothstep(0.0, 0.45, heat));
        c = mix(c, vec3(1.0, 0.92, 0.6), smoothstep(0.55, 1.0, heat));
        s.color = vec4(c * i.color.rgb, i.color.a * shape_cover(edge, px) * smoothstep(0.0, 0.25, heat));
    }
}
