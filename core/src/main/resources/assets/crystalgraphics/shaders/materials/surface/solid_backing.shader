// A solid canvas painting's backing (CgCanvasComponent.solid): draws nothing and writes depth inside its rounded
// outline, so glows and translucents behind the painting are hidden by it.
#domain surface
Material { BlendMode AlphaComposite  ShadingModel Unlit  Faces Both  ClipDepth On  MaskClip 0.5 }

Properties {
    _BoxSize ("The painting's size, in its pixels", vec2) = (1.0, 1.0)
    _CornerRadius ("How round its corners are, in its pixels", float) = 0.0
}

#include "crystalgraphics:shaders/lib/sdf.glsl"

struct v2f { vec2 uv; };

void vertex(inout CgVertex v, out v2f o) {
    o.uv = cg_TexCoord0;
}

void surface(in v2f i, inout CgSurface s) {
    float d = sdf_rounded_box((i.uv - 0.5) * _BoxSize, _BoxSize * 0.5, _CornerRadius);
    s.emissive = vec3(0.0);
    s.opacity = 0.0;
    s.opacityMask = sdf_coverage(d);
}
