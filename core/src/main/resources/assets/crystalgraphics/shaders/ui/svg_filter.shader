// SVG's filter primitives that read their neighbours or make a picture: feTurbulence, feConvolveMatrix,
// feDisplacementMap, feComponentTransfer, feComposite arithmetic and the two lighting primitives. _Mode picks one; the
// numbers each reads are laid out in CgFilterGraph. Colours are premultiplied; the noise is the spec's Perlin sum over a
// hashed lattice, not its seeded table.
#domain ui
Material { Primitive Element }

Properties {
    _Map   ("A second input", sampler2D) = "black"
    _Mode  ("0 turbulence, 1 convolve, 2 displace, 3 transfer, 4 arithmetic, 5 diffuse, 6 specular", float) = 0
    _Units ("A texel's step in the filter's units: a b c d of x' = ax + cy, y' = bx + dy", vec4) = (1, 0, 0, 1)
    _Origin ("The picture's top-left in the filter's units", vec4) = (0, 0, 0, 0)
    _A  ("First numbers", vec4) = (0, 0, 0, 0)
    _B  ("Second numbers", vec4) = (0, 0, 0, 0)
    _C0 ("Third numbers", vec4) = (0, 0, 0, 0)
    _C1 ("Fourth numbers", vec4) = (0, 0, 0, 0)
    _C2 ("Fifth numbers", vec4) = (0, 0, 0, 0)
    _K0 ("Kernel or table, 0", vec4) = (0, 0, 0, 0)
    _K1 ("Kernel or table, 1", vec4) = (0, 0, 0, 0)
    _K2 ("Kernel or table, 2", vec4) = (0, 0, 0, 0)
    _K3 ("Kernel or table, 3", vec4) = (0, 0, 0, 0)
    _K4 ("Kernel or table, 4", vec4) = (0, 0, 0, 0)
    _K5 ("Kernel or table, 5", vec4) = (0, 0, 0, 0)
    _K6 ("Kernel or table, 6", vec4) = (0, 0, 0, 0)
    _K7 ("Kernel or table, 7", vec4) = (0, 0, 0, 0)
}

vec2 cg_f_size() { return vec2(textureSize(_MainTex, 0)); }

// The picture at texel t (y down), edge texels repeated
vec4 cg_f_fetch(sampler2D tex, vec2 t) {
    vec2 size = vec2(textureSize(tex, 0));
    t = clamp(t, vec2(0.5), size - 0.5);
    return textureLod(tex, vec2(t.x, size.y - t.y) / size, 0.0);
}

vec4 cg_f_unpremultiply(vec4 c) { return c.a > 1e-5 ? vec4(c.rgb / c.a, c.a) : vec4(0.0); }

float cg_f_k(int n) {
    vec4 v = n < 4 ? _K0 : n < 8 ? _K1 : n < 12 ? _K2 : n < 16 ? _K3 : n < 20 ? _K4 : n < 24 ? _K5 : n < 28 ? _K6 : _K7;
    int c = n - (n / 4) * 4;
    return c == 0 ? v.x : c == 1 ? v.y : c == 2 ? v.z : v.w;
}

// ---- feTurbulence ----
vec2 cg_f_hash2(vec2 cell, float channel, float seed) {
    vec3 p = vec3(cell, channel * 17.0 + seed);
    p = fract(p * vec3(0.1031, 0.1030, 0.0973));
    p += dot(p, p.yzx + 33.33);
    return normalize(fract((p.xx + p.yz) * p.zy) * 2.0 - 1.0 + 1e-4);
}

float cg_f_noise(vec2 v, float channel, float seed) {
    vec2 i = floor(v), f = v - i;
    vec2 s = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
    float a = dot(cg_f_hash2(i, channel, seed), f);
    float b = dot(cg_f_hash2(i + vec2(1, 0), channel, seed), f - vec2(1, 0));
    float c = dot(cg_f_hash2(i + vec2(0, 1), channel, seed), f - vec2(0, 1));
    float d = dot(cg_f_hash2(i + vec2(1, 1), channel, seed), f - vec2(1, 1));
    return mix(mix(a, b, s.x), mix(c, d, s.x), s.y);
}

vec4 cg_f_turbulence(vec2 at) {
    vec2 freq = _A.xy;
    int octaves = int(_A.z);
    bool fractal = _A.w > 0.5;
    vec4 sum = vec4(0.0);
    for (int ch = 0; ch < 4; ch++) {
        vec2 p = at * freq;
        float ratio = 1.0, total = 0.0;
        for (int o = 0; o < 8; o++) {
            if (o >= octaves) break;
            float n = cg_f_noise(p, float(ch), _B.x);
            total += (fractal ? n : abs(n)) / ratio;
            p *= 2.0;
            ratio *= 2.0;
        }
        float v = fractal ? (total + 1.0) * 0.5 : total;
        sum[ch] = clamp(v, 0.0, 1.0);
    }
    // The result is unpremultiplied
    return vec4(sum.rgb * sum.a, sum.a);
}

// ---- feConvolveMatrix ----
vec4 cg_f_convolve(vec2 t) {
    int ox = int(_A.x), oy = int(_A.y);
    float divisor = _A.z, bias = _A.w;
    int tx = int(_B.x), ty = int(_B.y), edge = int(_B.z);
    bool keepAlpha = _B.w > 0.5;
    vec2 size = cg_f_size();
    vec4 sum = vec4(0.0);
    for (int y = 0; y < 5; y++) {
        if (y >= oy) break;
        for (int x = 0; x < 5; x++) {
            if (x >= ox) break;
            // The kernel is applied rotated half a turn: the spec's convolution
            float k = cg_f_k((oy - 1 - y) * ox + (ox - 1 - x));
            vec2 q = t + vec2(float(x - tx), float(y - ty));
            vec4 c;
            if (edge == 2 && (q.x < 0.0 || q.y < 0.0 || q.x > size.x || q.y > size.y)) c = vec4(0.0);
            else if (edge == 1) c = cg_f_fetch(_MainTex, mod(q, size));
            else c = cg_f_fetch(_MainTex, q);
            if (keepAlpha) c = cg_f_unpremultiply(c);
            sum += c * k;
        }
    }
    sum = sum / divisor;
    if (keepAlpha) {
        float a = cg_f_fetch(_MainTex, t).a;
        return vec4(clamp(sum.rgb + bias, 0.0, 1.0) * a, a);
    }
    sum += vec4(bias);
    sum = clamp(sum, 0.0, 1.0);
    return vec4(min(sum.rgb, vec3(sum.a)), sum.a);
}

// ---- feDisplacementMap ----
float cg_f_channel(vec4 c, int which) {
    return which == 0 ? c.r : which == 1 ? c.g : which == 2 ? c.b : c.a;
}

vec4 cg_f_displace(vec2 t) {
    vec4 map = cg_f_unpremultiply(cg_f_fetch(_Map, t));
    vec2 shift = _A.x * vec2(cg_f_channel(map, int(_A.y)) - 0.5, cg_f_channel(map, int(_A.z)) - 0.5);
    mat2 units = mat2(_Units.xy, _Units.zw);
    return cg_f_fetch(_MainTex, t + inverse(units) * shift);
}

// ---- feComponentTransfer ----
float cg_f_table(int base, int count, float v, bool discrete) {
    if (count <= 0) return v;
    if (discrete) return cg_f_k(base + min(int(floor(v * float(count))), count - 1));
    float p = v * float(count - 1);
    int k = min(int(floor(p)), count - 2);
    if (count == 1) return cg_f_k(base);
    return mix(cg_f_k(base + k), cg_f_k(base + k + 1), p - float(k));
}

float cg_f_transfer(int ch, float v) {
    int type = int(ch == 0 ? _A.x : ch == 1 ? _A.y : ch == 2 ? _A.z : _A.w);
    int count = int(ch == 0 ? _B.x : ch == 1 ? _B.y : ch == 2 ? _B.z : _B.w);
    vec3 abc = ch == 0 ? _C0.xyz : ch == 1 ? vec3(_C0.w, _C1.xy) : ch == 2 ? vec3(_C1.zw, _C2.x) : _C2.yzw;
    if (type == 1) return cg_f_table(ch * 8, count, v, false);
    if (type == 2) return cg_f_table(ch * 8, count, v, true);
    if (type == 3) return abc.x * v + abc.y;
    if (type == 4) return abc.x * pow(v, abc.y) + abc.z;
    return v;
}

vec4 cg_f_componentTransfer(vec2 t) {
    vec4 c = cg_f_unpremultiply(cg_f_fetch(_MainTex, t));
    vec4 r = clamp(vec4(cg_f_transfer(0, c.r), cg_f_transfer(1, c.g), cg_f_transfer(2, c.b), cg_f_transfer(3, c.a)), 0.0, 1.0);
    return vec4(r.rgb * r.a, r.a);
}

// ---- feComposite arithmetic ----
vec4 cg_f_arithmetic(vec2 t) {
    vec4 i1 = cg_f_fetch(_MainTex, t), i2 = cg_f_fetch(_Map, t);
    vec4 r = clamp(_A.x * i1 * i2 + _A.y * i1 + _A.z * i2 + vec4(_A.w), 0.0, 1.0);
    return vec4(min(r.rgb, vec3(r.a)), r.a);
}

// ---- lighting ----
vec4 cg_f_lighting(vec2 t, vec2 at) {
    float scale = _A.w;
    float a[9];
    for (int y = 0; y < 3; y++) for (int x = 0; x < 3; x++) a[y * 3 + x] = cg_f_fetch(_MainTex, t + vec2(float(x - 1), float(y - 1))).a;
    float gx = -scale * 0.25 * ((a[2] + 2.0 * a[5] + a[8]) - (a[0] + 2.0 * a[3] + a[6]));
    float gy = -scale * 0.25 * ((a[6] + 2.0 * a[7] + a[8]) - (a[0] + 2.0 * a[1] + a[2]));
    vec3 n = normalize(vec3(gx, gy, 1.0));
    float type = _B.x;
    vec3 light;
    vec3 color = _C0.rgb;
    if (type < 0.5) {
        light = vec3(cos(_C1.x) * cos(_C1.y), sin(_C1.x) * cos(_C1.y), sin(_C1.y));
    } else {
        vec3 surface = vec3(at, scale * a[4]);
        light = normalize(_C1.xyz - surface);
        if (type > 1.5) {
            vec3 s = normalize(_C2.xyz - _C1.xyz);
            float minus = -dot(light, s);
            if (minus <= 0.0 || (_K0.y > -1.0 && minus < _K0.y)) color = vec3(0.0);
            else color *= pow(minus, _K0.x);
        }
    }
    if (_A.x < 0.5) {
        float k = _A.y * max(dot(n, light), 0.0);
        return vec4(clamp(color * k, 0.0, 1.0), 1.0);
    }
    vec3 h = normalize(light + vec3(0.0, 0.0, 1.0));
    float k = _A.y * pow(max(dot(n, h), 0.0), _A.z);
    vec3 rgb = clamp(color * k, 0.0, 1.0);
    float alpha = max(rgb.r, max(rgb.g, rgb.b));
    return vec4(rgb, alpha);
}

void surface(in CgUiInput i, inout CgUiSurface s) {
    vec2 size = vec2(textureSize(_MainTex, 0));
    vec2 t = vec2(i.uv.x, 1.0 - i.uv.y) * size;
    vec2 at = _Origin.xy + mat2(_Units.xy, _Units.zw) * t;
    int mode = int(_Mode + 0.5);
    vec4 c;
    if (mode == 0) c = cg_f_turbulence(at);
    else if (mode == 1) c = cg_f_convolve(t);
    else if (mode == 2) c = cg_f_displace(t);
    else if (mode == 3) c = cg_f_componentTransfer(t);
    else if (mode == 4) c = cg_f_arithmetic(t);
    else c = cg_f_lighting(t, at);
    s.color = c;
    s.premultiplied = true;
}
