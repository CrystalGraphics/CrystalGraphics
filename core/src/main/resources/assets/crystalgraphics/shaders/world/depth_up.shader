// A view's depth at the size it drew, copied into a larger depth: nearest, no colour, from cg_DepthBuffer. What draws
// after an upscale tests against it (CgCanvasComponent.afterPost).
#domain global
Material { ColorSpace sRGB }

RenderState {
    Blend OFF
    DepthTest ALWAYS
    DepthWrite ON
    ColorMask 0
    Cull OFF
}

struct v2f { vec2 uv; };

void vertex(out v2f o) {
    vec2 p = vec2(float((CG_VERTEX_ID & 1) << 2) - 1.0, float((CG_VERTEX_ID & 2) << 1) - 1.0);
    o.uv = p * 0.5 + 0.5;
    gl_Position = vec4(p, 0.0, 1.0);
}

void fragment(in v2f i, out vec4 fragColor) {
    fragColor = vec4(0.0);
    ivec2 size = textureSize(cg_DepthBuffer, 0);
    gl_FragDepth = texelFetch(cg_DepthBuffer, min(ivec2(i.uv * vec2(size)), size - 1), 0).r;
}
