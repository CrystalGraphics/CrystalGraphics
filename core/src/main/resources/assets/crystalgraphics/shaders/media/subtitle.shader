// A video's subtitles (CgVideoTexture), over the picture just converted: a premultiplied rectangle from the top left of
// its texture, put where it belongs in the frame. Row 0 is the top, as the picture's is.
#domain global

RenderState {
    Blend ONE ONE_MINUS_SRC_ALPHA
    DepthTest ALWAYS
    DepthWrite OFF
    Cull OFF
}

Properties {
    _Subtitles ("The rectangle, premultiplied", sampler2D) = "black"
    _Rect ("x, y, width, height within the frame, 0 to 1", vec4) = (0, 0, 1, 1)
    _Extent ("How much of the texture the rectangle is", vec4) = (1, 1, 0, 0)
}

struct v2f { vec2 uv; };

void vertex(out v2f o) {
    int id = CG_VERTEX_ID;
    vec2 corner = vec2(float(id == 1 || id == 4 || id == 5), float(id == 2 || id == 3 || id == 5));
    o.uv = corner * _Extent.xy;
    gl_Position = vec4((_Rect.xy + corner * _Rect.zw) * 2.0 - 1.0, 0.0, 1.0);
}

void fragment(in v2f i, out vec4 fragColor) {
    fragColor = texture(_Subtitles, i.uv);
}
