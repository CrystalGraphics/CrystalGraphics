// CgUiElements' record, read by vertex pulling: element n is vertices 6n..6n+5 of its draw, two triangles over its
// rect grown by a pixel so its edge ramp fits. Included after the `element` engine buffer's declaration, every stage.
// The record: CgInstanceKind.ELEMENT, whose fields and flags must agree with these.
#pragma once

#include "crystalgraphics:shaders/lib/sdf.glsl"
#include "crystalgraphics:shaders/ui/primitives/rect_blur.glsl"
#include "crystalgraphics:shaders/paint/grid.glsl"

// Fill kinds, flags & 15. CgUiElements.FILL_*.
#define CG_ELEMENT_COLOR 0
#define CG_ELEMENT_TEXTURE 1
#define CG_ELEMENT_MASK 2
#define CG_ELEMENT_GRADIENT 3
#define CG_ELEMENT_SHADOW 4
#define CG_ELEMENT_INSET_SHADOW 5
#define CG_ELEMENT_GRID 6
// An image whose enlarged texels stay sharp (CgUiElements.FILL_CRISP)
#define CG_ELEMENT_CRISP 7
// Bits above the kind. CgUiElements.FLAG_*.
#define CG_ELEMENT_ROUNDED 16
#define CG_ELEMENT_BORDER 32
#define CG_ELEMENT_PREMULTIPLIED 64
#define CG_ELEMENT_CHECKER 128
// A path's element: coverage is its raster's alpha at uv, and its paint frame stands in the radii (CgUiElements.paintFrame)
#define CG_ELEMENT_COVERAGE 256
// Sides that meet another piece of the same brush: no ramp, no pad (CgUiElements.FLAG_HARD_*)
#define CG_ELEMENT_HARD_LEFT 512
#define CG_ELEMENT_HARD_TOP 1024
#define CG_ELEMENT_HARD_RIGHT 2048
#define CG_ELEMENT_HARD_BOTTOM 4096
// An image or mask from _MainArray's layer, the record's paint
#define CG_ELEMENT_ARRAY 8192
// uv by the target's pixel, uvRect its offset and scale (CgUiElements.FLAG_SCREEN_UV)
#define CG_ELEMENT_SCREEN_UV 16384
// The rect drawn whole, past the box the surface measures in: borderColor is that box (CgUiElements.open)
#define CG_ELEMENT_OPEN 32768

// The record's units per canvas unit, in its upper flag bits (CgUiElements.unit).
float cg_element_unit(uint flags) {
    float unit = unpackHalf2x16(flags >> 16u).x;
    return unit > 0.0 ? unit : 1.0;
}

// Per side, left, top, right, bottom: 1 where the side is hard.
vec4 cg_element_hard(uint flags) {
    return vec4((flags & uint(CG_ELEMENT_HARD_LEFT)) != 0u ? 1.0 : 0.0, (flags & uint(CG_ELEMENT_HARD_TOP)) != 0u ? 1.0 : 0.0,
            (flags & uint(CG_ELEMENT_HARD_RIGHT)) != 0u ? 1.0 : 0.0, (flags & uint(CG_ELEMENT_HARD_BOTTOM)) != 0u ? 1.0 : 0.0);
}

#ifdef CG_VERTEX_STAGE
// The element this vertex belongs to, and its corner of the rect, (0,0) (1,0) (1,1) (0,0) (1,1) (0,1).
#define CG_ELEMENT_INDEX (CG_BASE_INSTANCE + CG_VERTEX_ID / 6)
vec2 cg_element_corner() {
    int v = CG_VERTEX_ID % 6;
    return vec2(v == 1 || v == 2 || v == 4 ? 1.0 : 0.0, v == 2 || v == 4 || v == 5 ? 1.0 : 0.0);
}
#endif

#define CG_ELEMENT(n) ELEMENT_DATA(n)

vec4 cg_element_unpack(uint argb) {
    return vec4(float((argb >> 16) & 255u), float((argb >> 8) & 255u), float(argb & 255u), float(argb >> 24)) / 255.0;
}

// The pad, in the element's units, its quad is grown by on each side: a window pixel under its node's scale.
float cg_element_pad(float node) {
    return 1.0 / max(cg_spatial_scale(node), 1e-4);
}

#if !defined(CG_VERTEX_STAGE) && !defined(CG_COMPUTE_STAGE)
// Where a linear tap at t, in texels, reads each texel sharp and blends two over the one screen pixel their edge
// crosses. From one texel a pixel down it is t itself, so a picture scaled past its own size never jumps.
vec2 cg_element_crisp(vec2 t) {
    vec2 px = min(vec2(length(vec2(dFdx(t.x), dFdy(t.x))), length(vec2(dFdx(t.y), dFdy(t.y)))), vec2(1.0));
    vec2 seam = floor(t + 0.5);
    return seam + clamp((t - seam) / max(px, vec2(1e-5)), -0.5, 0.5);
}

// A shadow shape's coverage at p (the shape centred on 0), blurred by a Gaussian of sigma: rect_blur.glsl's. With no
// blur, its edge antialiased over ramp. An empty shape covers nothing.
float cg_element_shadow(vec2 p, vec2 halfSize, vec4 rx, vec4 ry, float sigma, bool rounded, float ramp) {
    if (halfSize.x <= 0.0 || halfSize.y <= 0.0) return 0.0;
    if (sigma < 0.05) return sdf_coverage(sdf_rounded_box(p, halfSize, rx, ry), ramp);
    return rrect_blur_coverage(p, halfSize, rounded ? rx : vec4(0.0), rounded ? ry : vec4(0.0), sigma);
}

// Four corners' radii packed as a record's radii are: horizontal into rx, vertical into ry.
void cg_element_radii(uvec4 halves, out vec4 rx, out vec4 ry) {
    vec2 tl = unpackHalf2x16(halves.x), tr = unpackHalf2x16(halves.y);
    vec2 br = unpackHalf2x16(halves.z), bl = unpackHalf2x16(halves.w);
    rx = vec4(tl.x, tr.x, br.x, bl.x);
    ry = vec4(tl.y, tr.y, br.y, bl.y);
}

// The corners w (each corner's width beside it) inside a box's: a cut one, negative, loses CgCornerRadii.CUT_INSET of it.
vec4 cg_element_inset(vec4 r, vec4 w) {
    return mix(max(r - w, vec4(0.0)), min(r + w * 0.58578644, vec4(0.0)), vec4(lessThan(r, vec4(0.0))));
}

// The border colour of the side p lies in, the colours top, right, bottom, left and the widths left, top, right,
// bottom; that side's width into width. A corner splits as CSS splits it, on the line from its outer to its inner
// corner: a side with no width takes no pixel of it. Past its corner, a side does not reach along an edge with no
// border, whose antialiasing would show its colour: rx and ry are the corners' radii, the width 0 there.
vec4 cg_element_side(uvec4 colors, vec4 w, vec2 p, vec2 halfSize, vec4 rx, vec4 ry, out float width) {
    // Which of two opposite sides: the box splits between them in proportion to their widths, so a top border wider
    // than half the box, with none below, reaches past the middle
    bool isLeft = w.z <= 0.0 ? w.x > 0.0 || p.x < 0.0 : (halfSize.x + p.x) * w.z < (halfSize.x - p.x) * w.x;
    bool isTop = w.w <= 0.0 ? w.y > 0.0 || p.y < 0.0 : (halfSize.y + p.y) * w.w < (halfSize.y - p.y) * w.y;
    float dx = isLeft ? halfSize.x + p.x : halfSize.x - p.x;
    float dy = isTop ? halfSize.y + p.y : halfSize.y - p.y;
    float wx = isLeft ? w.x : w.z;
    float wy = isTop ? w.y : w.w;
    bool topOrBottom = wx <= 0.0 || (wy > 0.0 && dy * wx < dx * wy);
    width = topOrBottom ? wy : wx;
    float cornerX = abs(p.y < 0.0 ? (p.x < 0.0 ? rx.x : rx.y) : (p.x < 0.0 ? rx.w : rx.z));
    float cornerY = abs(p.y < 0.0 ? (p.x < 0.0 ? ry.x : ry.y) : (p.x < 0.0 ? ry.w : ry.z));
    if (topOrBottom ? wx <= 0.0 && dy > max(wy, cornerY) : wy <= 0.0 && dx > max(wx, cornerX)) width = 0.0;
    uint c = topOrBottom ? (isTop ? colors.x : colors.z) : (isLeft ? colors.w : colors.y);
    return cg_element_unpack(c);
}
#endif
