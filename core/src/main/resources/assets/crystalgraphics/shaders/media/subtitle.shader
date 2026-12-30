// A video's subtitles (CgVideoTexture), over the picture just converted: one premultiplied rectangle of a texture the
// picture's size, drawn where it is in that texture. Row 0 is the top, as the picture's is.
#domain global

RenderState {
    Blend ONE ONE_MINUS_SRC_ALPHA
    DepthTest ALWAYS
    DepthWrite OFF
    Cull OFF
}

Properties {
    _Subtitles ("The rectangles, premultiplied", sampler2D) = "black"
    _Rect ("x, y, width, height of this one, 0 to 1", vec4) = (0, 0, 1, 1)
}

struct v2f { vec2 uv; };

void vertex(out v2f o) {
    int id = CG_VERTEX_ID;
    vec2 corner = vec2(float(id == 1 || id == 4 || id == 5), float(id == 2 || id == 3 || id == 5));
    o.uv = _Rect.xy + corner * _Rect.zw;
    gl_Position = vec4(o.uv * 2.0 - 1.0, 0.0, 1.0);
}

void fragment(in v2f i, out vec4 fragColor) {
    fragColor = texture(_Subtitles, i.uv);
}
