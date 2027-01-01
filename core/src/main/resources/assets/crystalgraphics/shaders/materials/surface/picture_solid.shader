// A solid quad's picture (CgQuadComponent.solid): picture.shader, but cut where it is clear and writing depth elsewhere.
// Its outline is the canvas box's (lib/sdf.glsl), covered per screen pixel: a picture's own edge is only as fine as
// its texels.
#domain surface
Material { BlendMode AlphaComposite  ShadingModel Unlit  Faces Both  ClipDepth On  MaskClip 0.01 }

Properties {
    _Picture ("What the canvas painted, premultiplied", sampler2D) = "black"
    _BoxSize ("The quad's size, in its units", vec2) = (1.0, 1.0)
    _CornerRadius ("How round its corners are, in its units", float) = 0.0
}

#include "crystalgraphics:shaders/lib/sdf.glsl"

struct v2f { vec2 uv; };

void vertex(inout CgVertex v, out v2f o) {
    o.uv = cg_TexCoord0;
}

void surface(in v2f i, inout CgSurface s) {
    // A render target's row 0 is its bottom; the quad's v runs from its top
    vec4 c = texture(_Picture, vec2(i.uv.x, 1.0 - i.uv.y));
    float d = sdf_rounded_box((i.uv - 0.5) * _BoxSize, _BoxSize * 0.5, _CornerRadius);
    // The ramp half a pixel inside the outline: nothing past the quad is rasterized to fade into
    float cover = sdf_coverage(d + 0.5 * fwidth(d));
    s.emissive = c.rgb * cover;
    s.opacity = c.a * cover;
    s.opacityMask = c.a * cover;
}
