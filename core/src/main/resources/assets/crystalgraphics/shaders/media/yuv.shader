// A decoded video frame's planes to RGBA (CgVideoTexture), once a new frame is shown. Matrix, range and depth are in
// the rows; a sample of more than 8 bits is two bytes, low first, which filtering keeps exact.
#domain global

RenderState {
    Blend OFF
    DepthTest ALWAYS
    DepthWrite OFF
    Cull OFF
}

Properties {
    _Luma ("Y", sampler2D) = "black"
    _Cb ("U, or U and V in turn", sampler2D) = "black"
    _Cr ("V", sampler2D) = "black"
    _Alpha ("A", sampler2D) = "white"
    _RowR ("R = dot(xyz, yuv) + w", vec4) = (1, 0, 0, 0)
    _RowG ("G", vec4) = (1, 0, 0, 0)
    _RowB ("B", vec4) = (1, 0, 0, 0)
    _Layout ("x wide samples, y interleaved chroma, z alpha, w alpha's scale", vec4) = (0, 0, 0, 1)
    _Siting ("Where chroma is sampled from, in texture units; z transfer, w 1 for BT.2020 primaries", vec4) = (0, 0, 0, 0)
    _Shape ("x quarter turns clockwise, y interlaced, z one line of the stored picture", vec4) = (0, 0, 0, 0)
}

struct v2f { vec2 uv; };

void vertex(out v2f o) {
    vec2 corner = vec2(float((CG_VERTEX_ID & 1) << 1), float(CG_VERTEX_ID & 2));
    // Unflipped: planes hold the top row first, and so must the picture, as a loaded image does
    // Which stored texel each shown one is, turned clockwise
    if (_Shape.x > 2.5) o.uv = vec2(1.0 - corner.y, corner.x);
    else if (_Shape.x > 1.5) o.uv = 1.0 - corner;
    else if (_Shape.x > 0.5) o.uv = vec2(corner.y, 1.0 - corner.x);
    else o.uv = corner;
    gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
}

// A sample as its stored number: 0-255, or 0-65535 where wide
float sample_one(sampler2D plane, vec2 uv) {
    vec2 t = texture(plane, uv).rg;
    return _Layout.x > 0.5 ? (t.r + t.g * 256.0) * 255.0 : t.r * 255.0;
}

vec2 sample_pair(vec2 uv) {
    vec4 t = texture(_Cb, uv);
    return _Layout.x > 0.5 ? (t.rb + t.ga * 256.0) * 255.0 : t.rg * 255.0;
}

// SMPTE ST 2084, to nits
vec3 pq_to_nits(vec3 v) {
    vec3 p = pow(max(v, 0.0), vec3(1.0 / 78.84375));
    return 10000.0 * pow(max(p - 0.8359375, 0.0) / (18.8515625 - 18.6875 * p), vec3(1.0 / 0.1593017578125));
}

// ARIB STD-B67 to nits on a 1000 nit display (BT.2100's OOTF)
vec3 hlg_to_nits(vec3 v) {
    vec3 scene = mix(v * v / 3.0, (exp((v - 0.55991073) / 0.17883277) + 0.28466892) / 12.0, step(0.5, v));
    float luma = dot(scene, vec3(0.2627, 0.6780, 0.0593));
    return 1000.0 * scene * pow(max(luma, 1e-6), 0.2);
}

// HDR to an sRGB picture: BT.2390's knee on the largest channel, so hues hold, with SDR white at 203 nits
vec3 tone_map(vec3 nits) {
    vec3 c = nits / 203.0;
    if (_Siting.w > 0.5) {
        c = mat3(1.6605, -0.1246, -0.0182, -0.5876, 1.1329, -0.1006, -0.0728, -0.0083, 1.1187) * c;
    }
    float peak = max(max(c.r, c.g), max(c.b, 1e-6));
    float knee = 0.75;
    if (peak > knee) {
        float mapped = knee + (1.0 - knee) * (1.0 - exp((knee - peak) / (1.0 - knee)));
        c *= mapped / peak;
    }
    c = clamp(c, 0.0, 1.0);
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(0.0031308, c));
}

void fragment(in v2f i, out vec4 fragColor) {
    vec2 chroma = i.uv + _Siting.xy;
    vec3 yuv;
    yuv.x = sample_one(_Luma, i.uv);
    if (_Shape.y > 0.5) {
        // Woven fields comb where things moved: a line unlike both neighbours the same way is blended with them
        float above = sample_one(_Luma, i.uv - vec2(0.0, _Shape.z));
        float below = sample_one(_Luma, i.uv + vec2(0.0, _Shape.z));
        float comb = (yuv.x - above) * (yuv.x - below) * _Layout.w * _Layout.w;
        if (comb > 0.0016) yuv.x = 0.5 * yuv.x + 0.25 * (above + below);
    }
    if (_Layout.y > 0.5) yuv.yz = sample_pair(chroma);
    else yuv.yz = vec2(sample_one(_Cb, chroma), sample_one(_Cr, chroma));
    vec3 rgb = vec3(dot(_RowR.xyz, yuv) + _RowR.w, dot(_RowG.xyz, yuv) + _RowG.w, dot(_RowB.xyz, yuv) + _RowB.w);
    if (_Siting.z > 1.5) rgb = tone_map(hlg_to_nits(clamp(rgb, 0.0, 1.0)));
    else if (_Siting.z > 0.5) rgb = tone_map(pq_to_nits(clamp(rgb, 0.0, 1.0)));
    float alpha = _Layout.z > 0.5 ? sample_one(_Alpha, i.uv) * _Layout.w : 1.0;
    fragColor = vec4(clamp(rgb, 0.0, 1.0), alpha);
}
