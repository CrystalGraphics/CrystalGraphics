// CgPalette: each spatial node's affine into the recording's root space and back, each effect node's opacity, and the
// pass's own map from root space into its target (PALETTE_PASS_DATA, one record). Brought in by `quad`, `curve` and
// `clip`, every stage.
//
// A record's `node` packs spatial + 4096 * effect (CgPalette.pack); node 0 is the target's own space at opacity 1, never
// read. An exact integer below 2^24, so int() reads it back; adding 0.5 would round past 2^23.
#pragma once

int cg_node_spatial(float node) {
    return int(node) & 4095;
}

int cg_node_effect(float node) {
    return int(node) >> 12;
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
    vec3 p0 = PALETTE_PASS_DATA(0).toTarget0.xyz, p1 = PALETTE_PASS_DATA(0).toTarget1.xyz;
    r0 = vec3(p0.x * n0.x + p0.y * n1.x, p0.x * n0.y + p0.y * n1.y, p0.x * n0.z + p0.y * n1.z + p0.z);
    r1 = vec3(p1.x * n0.x + p1.y * n1.x, p1.x * n0.y + p1.y * n1.y, p1.x * n0.z + p1.y * n1.z + p1.z);
}

// A point of the node's space, in the target's.
vec3 cg_spatial_point(float node, vec3 p) {
    vec3 r0, r1;
    cg_spatial_rows(cg_node_spatial(node), r0, r1);
    return vec3(r0.x * p.x + r0.y * p.y + r0.z, r1.x * p.x + r1.y * p.y + r1.z, p.z);
}

// A direction of the node's space, in the target's: the affine without its translation.
vec3 cg_spatial_vector(float node, vec3 v) {
    vec3 r0, r1;
    cg_spatial_rows(cg_node_spatial(node), r0, r1);
    return vec3(r0.x * v.x + r0.y * v.y, r1.x * v.x + r1.y * v.y, v.z);
}

// A gradient direction dir, read as t = dot(p - origin, dir), for points mapped through the node: the inverse
// transpose of its affine, so t is the same at the same point.
vec2 cg_spatial_covector(float node, vec2 dir) {
    vec3 r0, r1;
    cg_spatial_rows(cg_node_spatial(node), r0, r1);
    float det = r0.x * r1.y - r0.y * r1.x;
    return vec2(r1.y * dir.x - r1.x * dir.y, -r0.y * dir.x + r0.x * dir.y) / det;
}

// What the node scales a length by: a stroke's width under it.
float cg_spatial_scale(float node) {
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
float cg_effect_opacity(float node) {
    int e = cg_node_effect(node);
    return e == 0 ? 1.0 : PALETTE_DATA(e).effect.x;
}

#if !defined(CG_VERTEX_STAGE) && !defined(CG_COMPUTE_STAGE)
// gl_FragCoord in spatial node s's own space: into root space through the pass's record, then the node's inverse.
vec2 cg_spatial_from_fragment(int s) {
    vec3 frag = vec3(gl_FragCoord.xy, 1.0);
    vec3 root = vec3(dot(PALETTE_PASS_DATA(0).fromFragment0.xyz, frag), dot(PALETTE_PASS_DATA(0).fromFragment1.xyz, frag), 1.0);
    if (s == 0) return root.xy;
    return vec2(dot(PALETTE_DATA(s).fromRoot0.xyz, root), dot(PALETTE_DATA(s).fromRoot1.xyz, root));
}
#endif
