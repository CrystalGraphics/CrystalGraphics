// A watch party's screen the world lights, as a printed poster is.
#domain surface
Material { ShadingModel WorldLit  Faces Both }

Properties {
    _MainTex ("The video", sampler2D) = "black"
}

struct v2f { vec2 uv; };

void vertex(inout CgVertex v, out v2f o) {
    o.uv = cg_TexCoord0.xy;
}

void surface(in v2f i, inout CgSurface s) {
    s.baseColor = texture(_MainTex, i.uv).rgb;
}
