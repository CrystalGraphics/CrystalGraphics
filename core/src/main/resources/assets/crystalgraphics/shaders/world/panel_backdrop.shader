#domain surface
#include "crystalgraphics:shaders/lib/color.glsl"
// A world widget's picture, begun with what is behind it: each of its points looked up where the camera sees it.
Material { BlendMode Opaque  ShadingModel Unlit  Faces Both  DepthTest Off  SceneColorMargin 1.0 }

Properties {
    _Hx ("Screen x over the panel, homogeneous", vec4) = (1.0, 0.0, 0.0, 0.0)
    _Hy ("Screen y over the panel, homogeneous", vec4) = (0.0, 1.0, 0.0, 0.0)
    _Hw ("The divisor", vec4) = (0.0, 0.0, 1.0, 0.0)
}

struct v2f { vec2 uv; };

void vertex(inout CgVertex v, out v2f o) {
    o.uv = cg_TexCoord0;
}

void surface(in v2f i, inout CgSurface s) {
    vec3 p = vec3(i.uv, 1.0);
    vec2 screen = vec2(dot(_Hx.xyz, p), dot(_Hy.xyz, p)) / dot(_Hw.xyz, p);
    // The scene is linear light; the picture is composited as CSS composites, in sRGB
    s.emissive = linear_to_srgb(CG_SCENE_COLOR(screen).rgb);
}
