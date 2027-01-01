// A watch party's screen that glows: the video's own colours, in daylight and at night.
#domain surface
Material { ShadingModel Unlit  Faces Both }

Properties {
    _MainTex ("The video", sampler2D) = "black"
}

struct v2f { vec2 uv; };

void vertex(inout CgVertex v, out v2f o) {
    // The scene's quad already runs its v down, as a picture's rows do
    o.uv = cg_TexCoord0.xy;
}

void surface(in v2f i, inout CgSurface s) {
    s.emissive = texture(_MainTex, i.uv).rgb;
}
