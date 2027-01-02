// The curve record's macros (CgCurveRecords): included after the `curve` engine buffer's declaration (CgEngineBufferRegistry), every stage.
// Fragment-only code guards with `#if !defined(CG_VERTEX_STAGE) && !defined(CG_COMPUTE_STAGE)`.
#pragma once

// One record, two readings by its flags (stroke.glsl reads them):
//   * stroke (default): p0/p1/p2 a quadratic Bezier's control points, color0/color1 its gradient, widths its start and
//     end half-widths, flags a cap a end;
//   * fill (CG_STROKE_FLAG_FILL): p0/p1/p2 a triangle, color0 its colour, widths.x its corner radius.
// Every macro reads in both stages, since a stroke is an SDF evaluated per pixel; CG_CURVE_WORLD_POS is vertex-only.
// The quad drawn is the points' hull padded by cg_curve_pad, so the CPU writes no bounds.
//
//   Vertex:    gl_Position = cg_ProjMatrix * vec4(CG_CURVE_WORLD_POS, 1.0);
//   Fragment:  float t; float d = sdf_bezier(i.posXy, CG_CURVE_P0.xy, CG_CURVE_P1.xy, CG_CURVE_P2.xy, t);
//              float halfW = mix(CG_CURVE_WIDTHS.x, CG_CURVE_WIDTHS.y, t);
//
// The points are in the record's spatial node's space, read in the pass's target through the palette (palette.glsl);
// a width grows with the node's scale.
#define CG_CURVE_NODE (CURVE_DATA(CG_INSTANCE_ID).node)
// In the node's root space (cg_spatial_root): the target's pixels, or a plane's units. A world stroke is never on a plane.
#define CG_CURVE_P0 cg_curve_point(CG_CURVE_NODE, CURVE_DATA(CG_INSTANCE_ID).p0)
#define CG_CURVE_P1 cg_curve_point(CG_CURVE_NODE, CURVE_DATA(CG_INSTANCE_ID).p1)
#define CG_CURVE_P2 cg_curve_point(CG_CURVE_NODE, CURVE_DATA(CG_INSTANCE_ID).p2)
#define CG_CURVE_COLOR0 (CURVE_DATA(CG_INSTANCE_ID).color0)
#define CG_CURVE_COLOR1 (CURVE_DATA(CG_INSTANCE_ID).color1)
#define CG_CURVE_WIDTHS cg_curve_widths(CG_CURVE_NODE, CURVE_DATA(CG_INSTANCE_ID).widths, CURVE_DATA(CG_INSTANCE_ID).flags)
// Its own opacity times its effect group's, as CG_QUAD_OPACITY.
#define CG_CURVE_OPACITY ((1.0 - CURVE_DATA(CG_INSTANCE_ID).fade) * cg_effect_opacity(CG_CURVE_NODE))
#define CG_CURVE_FEATHER (CURVE_DATA(CG_INSTANCE_ID).feather)
#define CG_CURVE_FLAGS (CURVE_DATA(CG_INSTANCE_ID).flags)
// A fill's linear gradient (origin.xy, dir.xy), t = dot(p - origin, dir) running 0..1 from color0 to color1; read only
// under CG_STROKE_FLAG_GRADIENT.
#define CG_CURVE_GRADIENT cg_curve_gradient(CG_CURVE_NODE, CURVE_DATA(CG_INSTANCE_ID).gradient)

// A world stroke (CgCurveRecords.FLAG_WORLD): p0 and p2 are points the pass's camera sees, its width stays in target
// pixels, and its quad carries their depth. FLAG_LINEAR: it writes linear light.
bool cg_curve_is_world(float flags) {
    return (int(flags + 0.5) & 32768) != 0;
}
bool cg_curve_is_linear(float flags) {
    return (int(flags + 0.5) & 65536) != 0;
}

#if defined(CG_VERTEX_STAGE)
// The quad along the projected segment, `pad` pixels past it each way; `ends` and `point` in target pixels.
vec4 cg_curve_world_vertex(mat4 camera, vec3 p0, vec3 p1, float pad, vec2 corner, out vec4 ends, out vec2 point) {
    // Toward the eye by 0.025% of the distance, as vanilla layers its block outline: a line on a face would else tie
    vec4 a = camera * vec4(p0 * 0.99975, 1.0), b = camera * vec4(p1 * 0.99975, 1.0);
    ends = vec4(0.0);
    point = vec2(0.0);
    // Cut at the eye: behind it there is no point on the screen
    const float NEAR = 1e-3;
    if (a.w < NEAR && b.w < NEAR) return vec4(0.0, 0.0, 0.0, 1.0);
    if (a.w < NEAR) a = mix(a, b, (NEAR - a.w) / (b.w - a.w));
    if (b.w < NEAR) b = mix(b, a, (NEAR - b.w) / (a.w - b.w));
    vec2 pa = (a.xy / a.w * 0.5 + 0.5) * cg_Resolution, pb = (b.xy / b.w * 0.5 + 0.5) * cg_Resolution;
    float len = length(pb - pa);
    vec2 along = len > 1e-4 ? (pb - pa) / len : vec2(1.0, 0.0);
    float s = mix(-pad, len + pad, corner.x);
    ends = vec4(pa, pb);
    point = pa + along * s + vec2(-along.y, along.x) * (corner.y * 2.0 - 1.0) * pad;
    // Depth over w is linear across the screen, so the ends' own give every pixel's
    float depth = mix(a.z / a.w, b.z / b.w, len > 1e-4 ? s / len : 0.0);
    return vec4(point / cg_Resolution * 2.0 - 1.0, depth, 1.0);
}
#endif

vec3 cg_curve_point(uint node, vec3 p) {
    return vec3(cg_spatial_root(node, p.xy), p.z);
}

// A cell (CgCurveRecords.FLAG_CELL, 256) keeps its fourth corner in widths: a point, not a length.
bool cg_curve_is_cell(float flags) {
    return (int(flags + 0.5) & 256) != 0;
}
vec2 cg_curve_widths(uint node, vec2 widths, float flags) {
    if (cg_curve_is_cell(flags)) return cg_spatial_root(node, widths);
    return widths * cg_spatial_scale(node);
}
vec4 cg_curve_gradient(uint node, vec4 gradient) {
    return vec4(cg_spatial_root(node, gradient.xy), cg_spatial_covector(node, gradient.zw));
}
// How far the stroke reaches past the hull. sqrt(2): a square cap's corner on a diagonal stroke reaches that far along
// one axis of this axis-aligned box. An arrow cap (3, either end) reaches 6 half-widths, CG_STROKE_ARROW_LENGTH: a
// literal here, since this file is read without stroke.glsl, so change both together. A cell pads by one pixel.
float cg_curve_pad(vec2 widths, float feather, float flags) {
    int f = int(flags + 0.5);
    if ((f & 256) != 0) return 1.0;
    bool hasArrowCap = (f & 3) == 3 || ((f >> 2) & 3) == 3;
    float reach = hasArrowCap ? 6.0 : 1.41422;
    return max(widths.x, widths.y) * reach + feather + 1.0;
}
vec3 cg_curve_hull_min(vec3 p0, vec3 p1, vec3 p2, vec2 widths, float flags) {
    vec3 m = min(min(p0, p1), p2);
    if (cg_curve_is_cell(flags)) m = min(m, vec3(widths, p0.z));
    return m;
}
vec3 cg_curve_hull_max(vec3 p0, vec3 p1, vec3 p2, vec2 widths, float flags) {
    vec3 m = max(max(p0, p1), p2);
    if (cg_curve_is_cell(flags)) m = max(m, vec3(widths, p0.z));
    return m;
}
#define CG_CURVE_PAD cg_curve_pad(CG_CURVE_WIDTHS, CG_CURVE_FEATHER, CG_CURVE_FLAGS)
#define CG_CURVE_HULL_MIN (cg_curve_hull_min(CG_CURVE_P0, CG_CURVE_P1, CG_CURVE_P2, CG_CURVE_WIDTHS, CG_CURVE_FLAGS) - vec3(CG_CURVE_PAD, CG_CURVE_PAD, 0.0))
#define CG_CURVE_HULL_MAX (cg_curve_hull_max(CG_CURVE_P0, CG_CURVE_P1, CG_CURVE_P2, CG_CURVE_WIDTHS, CG_CURVE_FLAGS) + vec3(CG_CURVE_PAD, CG_CURVE_PAD, 0.0))
#define CG_CURVE_WORLD_POS (CG_CURVE_HULL_MIN + vec3(CG_VERTEX_CORNER, 0.0) * (CG_CURVE_HULL_MAX - CG_CURVE_HULL_MIN))
