// A canvas's picture, its row 0 at the bottom, turned the way a video's picture is: top row first (CgScreenCopy).
#domain global

RenderState {
    Blend OFF
    DepthTest ALWAYS
    DepthWrite OFF
    Cull OFF
}

Properties {
    _MainTex ("The picture", sampler2D) = "black"
}

struct v2f { vec2 uv; };

void vertex(out v2f o) {
    vec2 corner = vec2(float((CG_VERTEX_ID & 1) << 1), float(CG_VERTEX_ID & 2));
    o.uv = vec2(corner.x, 1.0 - corner.y);
    gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
}

void fragment(in v2f i, out vec4 fragColor) {
    fragColor = vec4(texture(_MainTex, i.uv).rgb, 1.0);
}
