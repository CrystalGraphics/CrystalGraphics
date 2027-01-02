// CgPalette: each spatial node's affine into the recording's root space and back, each effect node's opacity, and the
// pass's own map from root space into its target (PALETTE_PASS_DATA, one record). Brought in by `quad`, `curve` and
// `clip`, every stage.
//
// A record's `node` packs spatial | effect << 16 (CgPalette.pack); node 0 is the target's own space at opacity 1, never
// read.
//
// A node may stand on a plane in the world (toRoot0.w, 1-based into PALETTE_PLANE_DATA): its root space is the plane's
// own 2D units, and cg_spatial_point answers the world point. The 2D space everything is measured in, on either, is
// cg_spatial_root's: a fragment takes it from a varying on a plane, from gl_FragCoord on a screen.
#pragma once

int cg_node_spatial(uint node) {
    return int(node & 65535u);
}

int cg_node_effect(uint node) {
    return int(node >> 16u);
}

// Spatial node s's affine into the pass's target: the pass's map after the node's, as two rows (a c tx), (b d ty).
void cg_spatial_rows(int s, out vec3 r0, out vec3 r1) {
    // Node 0 is the target's own space
    if (s == 0) {
        r0 = vec3(1.0, 0.0, 0.0);
        r1 = vec3(0.0, 1.0, 0.0);
        return;
    }
    vec3 n0 = PALETTE_DATA(s).toRoot0.xyz, n1 = PALETTE_DATA(s).toRoot1.xyz;
    if (PALETTE_DATA(s).toRoot0.w > 0.5) {
        r0 = n0;
        r1 = n1;
        return;
    }
    vec3 p0 = PALETTE_PASS_DATA(0).toTarget0.xyz, p1 = PALETTE_PASS_DATA(0).toTarget1.xyz;
    r0 = vec3(p0.x * n0.x + p0.y * n1.x, p0.x * n0.y + p0.y * n1.y, p0.x * n0.z + p0.y * n1.z + p0.z);
    r1 = vec3(p1.x * n0.x + p1.y * n1.x, p1.x * n0.y + p1.y * n1.y, p1.x * n0.z + p1.y * n1.z + p1.z);
}

// The node's plane, 1-based; 0 on a screen.
int cg_node_plane(uint node) {
    int s = cg_node_spatial(node);
    return s == 0 ? 0 : int(PALETTE_DATA(s).toRoot0.w);
}

// A point of the node's space in its root's 2D units: the target's pixels, or a plane's own.
vec2 cg_spatial_root(uint node, vec2 p) {
    vec3 r0, r1;
    cg_spatial_rows(cg_node_spatial(node), r0, r1);
    return vec2(r0.x * p.x + r0.y * p.y + r0.z, r1.x * p.x + r1.y * p.y + r1.z);
}

// A root point where the pass's camera sees it: unchanged on a screen, out in the world on a plane.
vec3 cg_spatial_lift(uint node, vec3 root) {
    int k = cg_node_plane(node);
    if (k == 0) return root;
    return PALETTE_PLANE_DATA(k - 1).origin.xyz + root.x * PALETTE_PLANE_DATA(k - 1).u.xyz
            + root.y * PALETTE_PLANE_DATA(k - 1).v.xyz;
}

// A point of the node's space, where the pass's camera sees it.
vec3 cg_spatial_point(uint node, vec3 p) {
    return cg_spatial_lift(node, vec3(cg_spatial_root(node, p.xy), p.z));
}

// A direction of the node's space, likewise: without the translation.
vec3 cg_spatial_vector(uint node, vec3 v) {
    vec3 r0, r1;
    cg_spatial_rows(cg_node_spatial(node), r0, r1);
    vec3 d = vec3(r0.x * v.x + r0.y * v.y, r1.x * v.x + r1.y * v.y, v.z);
    int k = cg_node_plane(node);
    if (k == 0) return d;
    return d.x * PALETTE_PLANE_DATA(k - 1).u.xyz + d.y * PALETTE_PLANE_DATA(k - 1).v.xyz;
}

// Target pixels a plane unit covers at a root point, on the shorter of its two axes: 1 on a screen, whose root units
// are pixels. camera is the view and projection.
float cg_spatial_pixels(uint node, vec2 root, mat4 camera, vec2 resolution) {
    if (cg_node_plane(node) == 0) return 1.0;
    vec4 o = camera * vec4(cg_spatial_lift(node, vec3(root, 0.0)), 1.0);
    vec4 x = camera * vec4(cg_spatial_lift(node, vec3(root + vec2(1.0, 0.0), 0.0)), 1.0);
    vec4 y = camera * vec4(cg_spatial_lift(node, vec3(root + vec2(0.0, 1.0), 0.0)), 1.0);
    if (o.w <= 1e-4 || x.w <= 1e-4 || y.w <= 1e-4) return 1.0;
    vec2 at = o.xy / o.w;
    return max(min(length((x.xy / x.w - at) * resolution), length((y.xy / y.w - at) * resolution)) * 0.5, 1e-3);
}

// A gradient direction dir, read as t = dot(p - origin, dir), for points mapped through the node: the inverse
// transpose of its affine, so t is the same at the same point.
vec2 cg_spatial_covector(uint node, vec2 dir) {
    vec3 r0, r1;
    cg_spatial_rows(cg_node_spatial(node), r0, r1);
    float det = r0.x * r1.y - r0.y * r1.x;
    return vec2(r1.y * dir.x - r1.x * dir.y, -r0.y * dir.x + r0.x * dir.y) / det;
}

// What the node scales a length by: a stroke's width under it.
float cg_spatial_scale(uint node) {
    vec3 r0, r1;
    cg_spatial_rows(cg_node_spatial(node), r0, r1);
    return sqrt(abs(r0.x * r1.y - r0.y * r1.x));
}

// Whether node s is turned or sheared in the target: an edge under it is off the pixel grid.
bool cg_spatial_rotated(int s) {
    vec3 r0, r1;
    cg_spatial_rows(s, r0, r1);
    return r0.y != 0.0 || r1.x != 0.0;
}

// The record's group opacity: what a material that honours effect nodes multiplies by.
float cg_effect_opacity(uint node) {
    int e = cg_node_effect(node);
    return e == 0 ? 1.0 : PALETTE_DATA(e).effect.x;
}

#if !defined(CG_VERTEX_STAGE) && !defined(CG_COMPUTE_STAGE)
// The fragment's root point where it is on a plane, z 1: set by a primitive before anything reads a clip.
vec3 cg_PlanePoint = vec3(0.0);

void cg_plane_fragment(uint node, vec2 root) {
    if (cg_node_plane(node) != 0) cg_PlanePoint = vec3(root, 1.0);
}

// gl_FragCoord in spatial node s's own space: into root space through the pass's record, then the node's inverse.
vec2 cg_spatial_from_fragment(int s) {
    vec3 frag = vec3(gl_FragCoord.xy, 1.0);
    vec3 root = cg_PlanePoint.z > 0.5 ? cg_PlanePoint
            : vec3(dot(PALETTE_PASS_DATA(0).fromFragment0.xyz, frag), dot(PALETTE_PASS_DATA(0).fromFragment1.xyz, frag), 1.0);
    if (s == 0) return root.xy;
    return vec2(dot(PALETTE_DATA(s).fromRoot0.xyz, root), dot(PALETTE_DATA(s).fromRoot1.xyz, root));
}
#endif
