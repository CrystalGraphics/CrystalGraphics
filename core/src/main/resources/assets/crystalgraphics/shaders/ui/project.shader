// CgCanvas.projectedLayer: _MainTex, a flat picture, shown through a perspective. i.uv is the pixel in the target's
// units; _Row0 to _Row2 take it back to the picture's 0..1, and their third value is positive in front of the eye.
#domain ui
Material { Primitive Element }

Properties {
    _Row0 ("Inverse placement, first row", vec4) = (1, 0, 0, 0)
    _Row1 ("Inverse placement, second row", vec4) = (0, 1, 0, 0)
    _Row2 ("Inverse placement, third row; w is the opacity", vec4) = (0, 0, 1, 1)
}

void surface(in CgUiInput i, inout CgUiSurface s) {
    vec3 p = vec3(i.uv, 1.0);
    vec3 q = vec3(dot(_Row0.xyz, p), dot(_Row1.xyz, p), dot(_Row2.xyz, p));
    vec2 t = q.xy / max(q.z, 1e-9);
    // The picture's own edges, antialiased where the perspective puts them
    vec2 inside = min(t, 1.0 - t) / max(fwidth(t), vec2(1e-6));
    float coverage = clamp(min(inside.x, inside.y) + 0.5, 0.0, 1.0) * step(1e-9, q.z);
    s.color = texture(_MainTex, clamp(vec2(t.x, 1.0 - t.y), 0.0, 1.0)) * coverage * _Row2.w;
    s.premultiplied = true;
}
