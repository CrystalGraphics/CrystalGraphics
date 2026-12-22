// SVG's filter primitives that read their neighbours, make a picture or change its space: feTurbulence,
// feConvolveMatrix, feDisplacementMap, feMorphology, feComponentTransfer, feComposite arithmetic, the lighting
// primitives, feTile, feImage, a primitive subregion's crop and the sRGB / linearRGB conversion. _Mode picks one; the
// numbers each reads are laid out in CgFilterGraph, and _Data holds what is too long for them: a noise lattice, a
// kernel, a table. Colours are premultiplied.
#domain ui
Material { Primitive Element }

Properties {
    _Map   ("A second input, or a picture", sampler2D) = "black"
    _Data  ("Long numbers, one a texel, 256 a row", sampler2D) = "black"
    _Mode  ("See surface()", float) = 0
    _Units ("A texel's step in the filter's units: a b c d of x' = ax + cy, y' = bx + dy", vec4) = (1, 0, 0, 1)
    _Origin ("The picture's top-left in the filter's units, and the size of what is drawn in texels", vec4) = (0, 0, 1, 1)
    _A  ("First numbers", vec4) = (0, 0, 0, 0)
    _B  ("Second numbers", vec4) = (0, 0, 0, 0)
    _C0 ("Third numbers", vec4) = (0, 0, 0, 0)
    _C1 ("Fourth numbers", vec4) = (0, 0, 0, 0)
    _C2 ("Fifth numbers", vec4) = (0, 0, 0, 0)
    _K0 ("Sixth numbers", vec4) = (0, 0, 0, 0)
}

// Texels are the result's: a blur hands on a smaller picture, which stands for the same area
vec2 cg_f_size() { return _Origin.zw; }

// The picture at texel t (y down), edge texels repeated
vec4 cg_f_fetch(sampler2D tex, vec2 t) {
    vec2 size = cg_f_size();
    t = clamp(t, vec2(0.5), size - 0.5);
    return textureLod(tex, vec2(t.x, size.y - t.y) / size, 0.0);
}

vec4 cg_f_unpremultiply(vec4 c) { return c.a > 1e-5 ? vec4(c.rgb / c.a, c.a) : vec4(0.0); }

float cg_f_d(int n) { return texelFetch(_Data, ivec2(n & 255, n >> 8), 0).r; }

vec3 cg_f_toLinear(vec3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), c));
}

vec3 cg_f_toSrgb(vec3 c) {
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), c));
}

// The texel a point of the filter's units falls on
vec2 cg_f_texelAt(vec2 p) { return inverse(mat2(_Units.xy, _Units.zw)) * (p - _Origin.xy); }

// ---- feTurbulence: the spec's reference code (Perlin noise over a seeded lattice), as Skia runs it ----
// _Data: 256 lattice entries, then gradient[channel][i][0..1] at 256 + (channel * 256 + i) * 2
float cg_f_noise2(int ch, vec2 v, bool stitch, ivec4 wrap) {
    float t = v.x + 4096.0;
    int bx0 = int(t), bx1 = bx0 + 1;
    float rx0 = t - float(int(t)), rx1 = rx0 - 1.0;
    t = v.y + 4096.0;
    int by0 = int(t), by1 = by0 + 1;
    float ry0 = t - float(int(t)), ry1 = ry0 - 1.0;
    if (stitch) {
        if (bx0 >= wrap.x) bx0 -= wrap.z;
        if (bx1 >= wrap.x) bx1 -= wrap.z;
        if (by0 >= wrap.y) by0 -= wrap.w;
        if (by1 >= wrap.y) by1 -= wrap.w;
    }
    bx0 &= 255; bx1 &= 255; by0 &= 255; by1 &= 255;
    int i = int(cg_f_d(bx0)), j = int(cg_f_d(bx1));
    int b00 = int(cg_f_d((i + by0) & 255)), b10 = int(cg_f_d((j + by0) & 255));
    int b01 = int(cg_f_d((i + by1) & 255)), b11 = int(cg_f_d((j + by1) & 255));
    float sx = rx0 * rx0 * (3.0 - 2.0 * rx0), sy = ry0 * ry0 * (3.0 - 2.0 * ry0);
    int base = 256 + ch * 512;
    float u = rx0 * cg_f_d(base + b00 * 2) + ry0 * cg_f_d(base + b00 * 2 + 1);
    float w = rx1 * cg_f_d(base + b10 * 2) + ry0 * cg_f_d(base + b10 * 2 + 1);
    float a = mix(u, w, sx);
    u = rx0 * cg_f_d(base + b01 * 2) + ry1 * cg_f_d(base + b01 * 2 + 1);
    w = rx1 * cg_f_d(base + b11 * 2) + ry1 * cg_f_d(base + b11 * 2 + 1);
    float b = mix(u, w, sx);
    return mix(a, b, sy);
}

vec4 cg_f_turbulence(vec2 at) {
    vec2 freq = _A.xy;
    int octaves = int(_A.z);
    bool fractal = _A.w > 0.5, stitch = _B.y > 0.5;
    vec4 tile = _C0;
    ivec4 wrap = ivec4(0);
    if (stitch) {
        if (freq.x != 0.0) {
            float lo = floor(tile.z * freq.x) / tile.z, hi = ceil(tile.z * freq.x) / tile.z;
            freq.x = freq.x / lo < hi / freq.x ? lo : hi;
        }
        if (freq.y != 0.0) {
            float lo = floor(tile.w * freq.y) / tile.w, hi = ceil(tile.w * freq.y) / tile.w;
            freq.y = freq.y / lo < hi / freq.y ? lo : hi;
        }
        int w = int(tile.z * freq.x + 0.5), h = int(tile.w * freq.y + 0.5);
        wrap = ivec4(int(tile.x * freq.x + 4096.0) + w, int(tile.y * freq.y + 4096.0) + h, w, h);
    }
    vec4 sum = vec4(0.0);
    for (int ch = 0; ch < 4; ch++) {
        vec2 p = at * freq;
        ivec4 wr = wrap;
        float ratio = 1.0, total = 0.0;
        for (int o = 0; o < 24; o++) {
            if (o >= octaves) break;
            float n = cg_f_noise2(ch, p, stitch, wr);
            total += (fractal ? n : abs(n)) / ratio;
            p *= 2.0;
            ratio *= 2.0;
            if (stitch) wr = ivec4(2 * wr.x - 4096, 2 * wr.y - 4096, wr.z * 2, wr.w * 2);
        }
        sum[ch] = clamp(fractal ? (total + 1.0) * 0.5 : total, 0.0, 1.0);
    }
    return vec4(sum.rgb * sum.a, sum.a);
}

// ---- feConvolveMatrix: _Data holds the kernel, row-major ----
vec4 cg_f_convolve(vec2 t) {
    // SvgFilter.MAX_KERNEL
    int ox = min(int(_A.x), 64);
    int oy = min(int(_A.y), 64);
    float divisor = _A.z, bias = _A.w;
    int tx = int(_B.x), ty = int(_B.y), edge = int(_B.z);
    bool keepAlpha = _B.w > 0.5;
    vec2 size = cg_f_size();
    vec4 sum = vec4(0.0);
    for (int y = 0; y < oy; y++) {
        for (int x = 0; x < ox; x++) {
            // The kernel is applied rotated half a turn: the spec's convolution
            float k = cg_f_d((oy - 1 - y) * ox + (ox - 1 - x));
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
    sum = clamp(sum + vec4(bias), 0.0, 1.0);
    return vec4(min(sum.rgb, vec3(sum.a)), sum.a);
}

// ---- feMorphology: each channel's minimum or maximum over a rectangle, one axis a pass ----
vec4 cg_f_morphology(vec2 t, bool vertical) {
    float radius = vertical ? _A.y : _A.x;
    bool erode = _A.z > 0.5;
    int r = int(min(ceil(radius - 0.5), 256.0));
    vec4 best = cg_f_fetch(_MainTex, t);
    for (int k = 1; k <= 256; k++) {
        if (k > r) break;
        vec2 d = vertical ? vec2(0.0, float(k)) : vec2(float(k), 0.0);
        vec4 a = cg_f_fetch(_MainTex, t + d), b = cg_f_fetch(_MainTex, t - d);
        // A texel off the picture is transparent: eroding reaches it, dilating does not
        vec2 size = cg_f_size();
        if (erode) {
            if (any(lessThan(t + d, vec2(0.0))) || any(greaterThan(t + d, size))) a = vec4(0.0);
            if (any(lessThan(t - d, vec2(0.0))) || any(greaterThan(t - d, size))) b = vec4(0.0);
            best = min(best, min(a, b));
        } else {
            best = max(best, max(a, b));
        }
    }
    return best;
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

// ---- feComponentTransfer: _Data holds the tables one after another, _K0 where each starts ----
float cg_f_table(int base, int count, float v, bool discrete) {
    if (count <= 0) return v;
    if (discrete) return cg_f_d(base + min(int(floor(v * float(count))), count - 1));
    if (count == 1) return cg_f_d(base);
    float p = v * float(count - 1);
    int k = min(int(floor(p)), count - 2);
    return mix(cg_f_d(base + k), cg_f_d(base + k + 1), p - float(k));
}

float cg_f_transfer(int ch, float v) {
    int type = int(ch == 0 ? _A.x : ch == 1 ? _A.y : ch == 2 ? _A.z : _A.w);
    int count = int(ch == 0 ? _B.x : ch == 1 ? _B.y : ch == 2 ? _B.z : _B.w);
    int base = int(ch == 0 ? _K0.x : ch == 1 ? _K0.y : ch == 2 ? _K0.z : _K0.w);
    vec3 abc = ch == 0 ? _C0.xyz : ch == 1 ? vec3(_C0.w, _C1.xy) : ch == 2 ? vec3(_C1.zw, _C2.x) : _C2.yzw;
    if (type == 1) return cg_f_table(base, count, v, false);
    if (type == 2) return cg_f_table(base, count, v, true);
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
    // One of the picture's own texels: less, and a smaller picture's slope would show its texels
    vec2 texel = max(cg_f_size() / vec2(textureSize(_MainTex, 0)), vec2(1.0));
    float a[9];
    for (int y = 0; y < 3; y++) for (int x = 0; x < 3; x++) a[y * 3 + x] = cg_f_fetch(_MainTex, t + texel * vec2(float(x - 1), float(y - 1))).a;
    vec2 slope = 0.25 / texel * vec2((a[2] + 2.0 * a[5] + a[8]) - (a[0] + 2.0 * a[3] + a[6]),
            (a[6] + 2.0 * a[7] + a[8]) - (a[0] + 2.0 * a[1] + a[2]));
    // The height is in the filter's units, so the slope is too: the same bevel at any size on screen, as Skia's
    vec3 n = normalize(vec3(-scale * (slope * inverse(mat2(_Units.xy, _Units.zw))), 1.0));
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
    vec2 t = vec2(i.uv.x, 1.0 - i.uv.y) * cg_f_size();
    vec2 at = _Origin.xy + mat2(_Units.xy, _Units.zw) * t;
    // 0 turbulence, 1 convolve, 2 displace, 3 transfer, 4 arithmetic, 5 diffuse, 6 specular, 7 convert, 8 crop, 9 tile,
    // 10 image, 11 morphology across, 12 morphology down
    int mode = int(_Mode + 0.5);
    vec4 c;
    if (mode == 0) c = cg_f_turbulence(at);
    else if (mode == 1) c = cg_f_convolve(t);
    else if (mode == 2) c = cg_f_displace(t);
    else if (mode == 3) c = cg_f_componentTransfer(t);
    else if (mode == 4) c = cg_f_arithmetic(t);
    else if (mode == 7) {
        c = cg_f_unpremultiply(cg_f_fetch(_MainTex, t));
        c.rgb = _A.x > 0.5 ? cg_f_toLinear(c.rgb) : cg_f_toSrgb(c.rgb);
        c.rgb *= c.a;
    } else if (mode == 8) {
        c = at.x >= _A.x && at.y >= _A.y && at.x < _A.x + _A.z && at.y < _A.y + _A.w ? cg_f_fetch(_MainTex, t) : vec4(0.0);
    } else if (mode == 9) {
        vec2 p = _A.xy + mod(at - _A.xy, max(_A.zw, vec2(1e-4)));
        c = cg_f_fetch(_MainTex, cg_f_texelAt(p));
    } else if (mode == 10) {
        vec2 uv = (at - _A.xy) / max(_A.zw, vec2(1e-4));
        c = uv.x >= 0.0 && uv.y >= 0.0 && uv.x < 1.0 && uv.y < 1.0 ? texture(_Map, uv) : vec4(0.0);
        if (_B.y > 0.5) c = cg_f_unpremultiply(c);
        if (_B.x > 0.5) c.rgb = cg_f_toLinear(c.rgb);
        c.rgb *= c.a;
    } else if (mode == 11) c = cg_f_morphology(t, false);
    else if (mode == 12) c = cg_f_morphology(t, true);
    else c = cg_f_lighting(t, at);
    s.color = c;
    s.premultiplied = true;
}
