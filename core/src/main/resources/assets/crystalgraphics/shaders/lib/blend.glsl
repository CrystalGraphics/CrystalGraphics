#pragma once

// The blend modes that read what is behind: CgBlendMode's, in its order. The first fifteen are W3C Compositing and
// Blending 1's; the rest Photoshop's, as Photocraft computes them (crates/color/src/blend.rs, MIT/Apache-2.0).
//
//   vec4 source = ...;                                   // premultiplied
//   vec4 behind = texelFetch(cg_SceneColor, ivec2(gl_FragCoord.xy), 0);
//   fragColor = cg_blend_behind(source, behind, CG_BLEND_MULTIPLY);   // draw it premultiplied over
//
// The engine writes this into a material drawn under such a CgBlendMode; a shader of its own rarely calls it.

#define CG_BLEND_MULTIPLY 0
#define CG_BLEND_OVERLAY 1
#define CG_BLEND_DARKEN 2
#define CG_BLEND_LIGHTEN 3
#define CG_BLEND_COLOR_DODGE 4
#define CG_BLEND_COLOR_BURN 5
#define CG_BLEND_HARD_LIGHT 6
#define CG_BLEND_SOFT_LIGHT 7
#define CG_BLEND_DIFFERENCE 8
#define CG_BLEND_EXCLUSION 9
#define CG_BLEND_HUE 10
#define CG_BLEND_SATURATION 11
#define CG_BLEND_COLOR 12
#define CG_BLEND_LUMINOSITY 13
#define CG_BLEND_LINEAR_BURN 14
#define CG_BLEND_LINEAR_DODGE 15
#define CG_BLEND_VIVID_LIGHT 16
#define CG_BLEND_LINEAR_LIGHT 17
#define CG_BLEND_PIN_LIGHT 18
#define CG_BLEND_HARD_MIX 19
#define CG_BLEND_SUBTRACT_COLOUR 20
#define CG_BLEND_DIVIDE 21
#define CG_BLEND_DARKER_COLOR 22
#define CG_BLEND_LIGHTER_COLOR 23

float cg_blend_dodge(float b, float s) {
    if (b <= 0.0) return 0.0;
    return s >= 1.0 ? 1.0 : min(1.0, b / (1.0 - s));
}

float cg_blend_burn(float b, float s) {
    if (b >= 1.0) return 1.0;
    return s <= 0.0 ? 0.0 : 1.0 - min(1.0, (1.0 - b) / s);
}

float cg_blend_hard_light(float b, float s) {
    return s <= 0.5 ? 2.0 * b * s : b + (2.0 * s - 1.0) - b * (2.0 * s - 1.0);
}

float cg_blend_soft_light(float b, float s) {
    if (s <= 0.5) return b - (1.0 - 2.0 * s) * b * (1.0 - b);
    float d = b <= 0.25 ? ((16.0 * b - 12.0) * b + 4.0) * b : sqrt(b);
    return b + (2.0 * s - 1.0) * (d - b);
}

float cg_blend_vivid(float b, float s) {
    if (s <= 0.0) return 0.0;
    if (s >= 1.0) return 1.0;
    return s <= 0.5 ? cg_blend_burn(b, 2.0 * s) : cg_blend_dodge(b, 2.0 * (s - 0.5));
}

float cg_blend_hard_mix(float b, float s) {
    float v;
    if (s <= 0.5) v = b >= 0.9999 ? 1.0 : s <= 0.0 ? 0.0 : 1.0 - min(1.0, (1.0 - b) / (2.0 * s));
    else v = b <= 0.0001 ? 0.0 : s >= 1.0 ? 1.0 : min(1.0, b / (2.0 * (1.0 - s)));
    return v >= 0.499999 ? 1.0 : 0.0;
}

float cg_blend_channel(float b, float s, int mode) {
    switch (mode) {
        case CG_BLEND_MULTIPLY: return b * s;
        case CG_BLEND_OVERLAY: return cg_blend_hard_light(s, b);
        case CG_BLEND_DARKEN: return min(b, s);
        case CG_BLEND_LIGHTEN: return max(b, s);
        case CG_BLEND_COLOR_DODGE: return cg_blend_dodge(b, s);
        case CG_BLEND_COLOR_BURN: return cg_blend_burn(b, s);
        case CG_BLEND_HARD_LIGHT: return cg_blend_hard_light(b, s);
        case CG_BLEND_SOFT_LIGHT: return cg_blend_soft_light(b, s);
        case CG_BLEND_DIFFERENCE: return abs(b - s);
        case CG_BLEND_EXCLUSION: return b + s - 2.0 * b * s;
        case CG_BLEND_LINEAR_BURN: return max(0.0, b + s - 1.0);
        case CG_BLEND_LINEAR_DODGE: return min(1.0, b + s);
        case CG_BLEND_VIVID_LIGHT: return cg_blend_vivid(b, s);
        case CG_BLEND_LINEAR_LIGHT: return clamp(b + 2.0 * s - 1.0, 0.0, 1.0);
        case CG_BLEND_PIN_LIGHT: return s <= 0.5 ? min(b, 2.0 * s) : max(b, 2.0 * s - 1.0);
        case CG_BLEND_HARD_MIX: return cg_blend_hard_mix(b, s);
        case CG_BLEND_SUBTRACT_COLOUR: return max(0.0, b - s);
        case CG_BLEND_DIVIDE: return s <= 0.0 ? (b <= 0.0 ? 0.0 : 1.0) : min(1.0, b / s);
        default: return s;
    }
}

float cg_blend_lum(vec3 c) {
    return dot(c, vec3(0.3, 0.59, 0.11));
}

vec3 cg_blend_set_lum(vec3 c, float l) {
    c += l - cg_blend_lum(c);
    float at = cg_blend_lum(c);
    float low = min(c.r, min(c.g, c.b)), high = max(c.r, max(c.g, c.b));
    if (low < 0.0) c = at + (c - at) * at / (at - low);
    if (high > 1.0) c = at + (c - at) * (1.0 - at) / (high - at);
    return c;
}

float cg_blend_sat(vec3 c) {
    return max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b));
}

vec3 cg_blend_set_sat(vec3 c, float s) {
    float low = min(c.r, min(c.g, c.b)), high = max(c.r, max(c.g, c.b));
    return high > low ? (c - low) * s / (high - low) : vec3(0.0);
}

// B(Cb, Cs) of straight colours. A value past 1 (a float target) is read as 1.
vec3 cg_blend_rgb(vec3 b, vec3 s, int mode) {
    b = clamp(b, 0.0, 1.0);
    s = clamp(s, 0.0, 1.0);
    switch (mode) {
        case CG_BLEND_HUE: return cg_blend_set_lum(cg_blend_set_sat(s, cg_blend_sat(b)), cg_blend_lum(b));
        case CG_BLEND_SATURATION: return cg_blend_set_lum(cg_blend_set_sat(b, cg_blend_sat(s)), cg_blend_lum(b));
        case CG_BLEND_COLOR: return cg_blend_set_lum(s, cg_blend_lum(b));
        case CG_BLEND_LUMINOSITY: return cg_blend_set_lum(b, cg_blend_lum(s));
        case CG_BLEND_DARKER_COLOR: return cg_blend_lum(s) < cg_blend_lum(b) ? s : b;
        case CG_BLEND_LIGHTER_COLOR: return cg_blend_lum(s) > cg_blend_lum(b) ? s : b;
        default:
            return vec3(cg_blend_channel(b.r, s.r, mode), cg_blend_channel(b.g, s.g, mode),
                        cg_blend_channel(b.b, s.b, mode));
    }
}

// The premultiplied colour to draw premultiplied over `behind`, both premultiplied, so that the pixel comes out as the
// compositing formula's: s (1 - ab) + b (1 - as) + as ab B(Cb, Cs). Nothing where the source covers nothing.
vec4 cg_blend_behind(vec4 source, vec4 behind, int mode) {
    if (source.a <= 0.0) return source;
    vec3 cs = source.rgb / source.a;
    vec3 cb = behind.a > 0.0 ? behind.rgb / behind.a : vec3(0.0);
    return vec4(source.rgb * (1.0 - behind.a) + source.a * behind.a * cg_blend_rgb(cb, cs, mode), source.a);
}
