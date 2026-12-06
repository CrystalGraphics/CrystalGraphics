// CgFilter.bend: _MainTex's rectangular frame, of _Widths a side, bent round its rect's rounded corners. Straight sides
// are read where they are. In a corner a pixel of the curved ring reads the same depth into the square frame, as far
// round the frame's L as it is round the curve; what lies inside the inner curve reads what lies inside the frame.
// All in the top-left corner's terms, the others mirrored into it.
#domain ui
Material { Primitive Element }

Properties {
    _Units ("A texel's step in the rect's units: a b c d of x' = ax + cy, y' = bx + dy", vec4) = (1, 0, 0, 1)
    _Origin ("The picture's top-left in the rect's units, then the rect's size", vec4) = (0, 0, 1, 1)
    _TopRadii ("Top-left x y, top-right x y", vec4) = (0, 0, 0, 0)
    _BottomRadii ("Bottom-right x y, bottom-left x y", vec4) = (0, 0, 0, 0)
    _Widths ("Top, right, bottom, left", vec4) = (0, 0, 0, 0)
}

// Where p, inside the corner zone c, reads the square frame; and what the rounded edge covers of it.
vec2 cg_bend_corner(vec2 p, vec2 r, vec2 w, vec2 c, float texel, out float coverage) {
    coverage = 1.0;
    if (p.x < r.x && p.y < r.y) {
        vec2 u = r - p;
        float k0 = length(u / r), k1 = length(u / (r * r));
        coverage = clamp(0.5 - k0 * (k0 - 1.0) / max(k1, 1e-6) / texel, 0.0, 1.0);
    }
    // The ray from the zone's inner corner through p: p at 1, the rounded edge at outer, the inner curve at inner
    vec2 v = max(c - p, vec2(1e-4));
    float outer = min(c.x / v.x, c.y / v.y);
    vec2 hit = c - v * outer;
    if (hit.x < r.x && hit.y < r.y) {
        vec2 a = (c - r) / r, d = -v / r;
        float A = dot(d, d), B = 2.0 * dot(a, d), C = dot(a, a) - 1.0;
        outer = (-B + sqrt(max(B * B - 4.0 * A * C, 0.0))) / (2.0 * A);
    }
    float inner = r.x > w.x && r.y > w.y ? 1.0 / length(v / (r - w)) : min((c.x - w.x) / v.x, (c.y - w.y) / v.y);
    float s = atan(v.y / c.y, v.x / c.x) / 1.5707963;
    float total = c.x + c.y, corner = c.y / total;
    vec2 edge = s < corner ? vec2(0.0, c.y - s * total) : vec2(s * total - c.y, 0.0);
    vec2 within = s < corner ? vec2(w.x, mix(c.y, w.y, s / max(corner, 1e-6)))
            : vec2(mix(w.x, c.x, (s - corner) / max(1.0 - corner, 1e-6)), w.y);
    vec2 q = inner > 1.0 ? mix(within, c, 1.0 - 1.0 / inner)
            : mix(edge, within, clamp((outer - 1.0) / max(outer - inner, 1e-6), 0.0, 1.0));
    // Half a texel in, so the frame's own outer edge does not fade a second time
    return max(q, vec2(0.5 * texel));
}

void surface(in CgUiInput i, inout CgUiSurface s) {
    vec2 picture = vec2(textureSize(_MainTex, 0));
    vec2 px = vec2(i.uv.x, 1.0 - i.uv.y) * picture;
    mat2 units = mat2(_Units.xy, _Units.zw);
    vec2 at = _Origin.xy + units * px;
    vec2 size = _Origin.zw;
    float texel = sqrt(abs(determinant(units)));
    float coverage = 1.0;
    vec2 to = at;
    // Each corner in turn: its radii, the widths of its two sides, and whether it is mirrored across and down
    for (int k = 0; k < 4; k++) {
        bool right = k == 1 || k == 2, bottom = k >= 2;
        vec2 r = k == 0 ? _TopRadii.xy : k == 1 ? _TopRadii.zw : k == 2 ? _BottomRadii.xy : _BottomRadii.zw;
        if (r.x <= 0.0 || r.y <= 0.0) continue;
        vec2 w = vec2(right ? _Widths.y : _Widths.w, bottom ? _Widths.z : _Widths.x);
        vec2 c = max(r, w);
        vec2 p = vec2(right ? size.x - at.x : at.x, bottom ? size.y - at.y : at.y);
        if (p.x >= c.x || p.y >= c.y) continue;
        vec2 q = cg_bend_corner(p, r, w, c, texel, coverage);
        to = vec2(right ? size.x - q.x : q.x, bottom ? size.y - q.y : q.y);
        break;
    }
    vec2 read = inverse(units) * (to - _Origin.xy);
    s.color = textureLod(_MainTex, vec2(read.x, picture.y - read.y) / picture, 0.0) * coverage;
    s.premultiplied = true;
}
