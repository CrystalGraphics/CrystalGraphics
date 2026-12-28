// Liquid glass over a blurred and a sharp backdrop: the canvas's pane (CgCanvasBox.backdropFilter), an element.
//     refract -> pick blurred/sharp -> matrix -> luminosity -> matrix -> specular -> noise -> SDF mask
// Acrylic's order, refraction where a lens puts it. Each optional layer is a keyword. The backdrop is read where the
// pixel is, so a pane under any pose reads what is behind it.
//
// The refraction comes from a surface height profile across the bezel (height -> normal -> Snell's law -> offset),
// not from the SDF distance, which gives a bevel rather than a lens. Drawn under ALPHA, straight; the backdrop is a copy
// of the target, already in its encoding. _MainTex, the element's image, is the blurred backdrop.
//
// OVER_PICTURE is a pane in a kept layer, whose picture may be see-through: worked premultiplied, and drawn under
// PREMULTIPLIED over what an ERASES draw left, so it replaces what it covers rather than adding to it.
#domain ui
#include "crystalgraphics:shaders/paint/glass.glsl"
#include "crystalgraphics:shaders/lib/noise.glsl"
#include "crystalgraphics:shaders/lib/color.glsl"
Material { Primitive Element  ColorSpace Target }

Properties {
    _SharpTex  ("Sharp backdrop",   sampler2D) = "white"
    _GridSize     ("The backdrops' size in texels",                  vec2) = (1.0, 1.0)
    // Where the bound target's pixel (0, 0) is in the backdrops' texels: 0 when drawn into the target captured.
    _TargetOffset ("The target's corner in the backdrops",           vec2) = (0.0, 0.0)
    // What it may sample, (u0, v0, u1, v1) bottom-left: what was captured around it, half a texel in.
    _CaptureRect  ("u0,v0,u1,v1", vec4) = (0.0, 0.0, 1.0, 1.0)

    _CornerRadiusX ("Corner Radii X (TL,TR,BR,BL)", vec4) = (0.0, 0.0, 0.0, 0.0)
    _CornerRadiusY ("Corner Radii Y (TL,TR,BR,BL)", vec4) = (0.0, 0.0, 0.0, 0.0)
    _BoxSize       ("Box size, in its own units", vec2) = (0.0, 0.0)

    // The backdrop filter's colour steps (CgBackdropFilter.Plan): a 4x5 matrix as its rows and offsets, the
    // luminosity's colour and amount, a second matrix
    _BeforeR   ("Matrix before, red row",   vec4) = (1.0, 0.0, 0.0, 0.0)
    _BeforeG   ("Matrix before, green row", vec4) = (0.0, 1.0, 0.0, 0.0)
    _BeforeB   ("Matrix before, blue row",  vec4) = (0.0, 0.0, 1.0, 0.0)
    _BeforeOff ("Matrix before, offsets",   vec4) = (0.0, 0.0, 0.0, 0.0)
    _Lum       ("Luminosity colour, amount", vec4) = (0.0, 0.0, 0.0, 0.0)
    _AfterR    ("Matrix after, red row",    vec4) = (1.0, 0.0, 0.0, 0.0)
    _AfterG    ("Matrix after, green row",  vec4) = (0.0, 1.0, 0.0, 0.0)
    _AfterB    ("Matrix after, blue row",   vec4) = (0.0, 0.0, 1.0, 0.0)
    _AfterOff  ("Matrix after, offsets",    vec4) = (0.0, 0.0, 0.0, 0.0)
    // Over a picture: their alpha rows, and what the pane is where the picture holds nothing
    _BeforeA   ("Matrix before, alpha row", vec4) = (0.0, 0.0, 0.0, 1.0)
    _AfterA    ("Matrix after, alpha row",  vec4) = (0.0, 0.0, 0.0, 1.0)
    _Empty       ("The pane where the picture is empty, straight", vec4) = (0.0, 0.0, 0.0, 0.0)
    _FillsEmpty  ("Paints _Empty there (0 leaves it see-through)", float) = 0.0
    _PaneOpacity ("An erase: the pane's opacity", float) = 1.0
    _Bezel      ("Bezel width, in the box's units", float) = 8.0
    _Ior        ("Index of refraction",    float) = 1.5
    _Specular   ("Specular strength",      float) = 0.0
    _Glow       ("Broad glow along the light axis", float) = 0.10
    _EdgeHighlight ("Thin rim band strength",       float) = 0.25
    _EdgeWidth  ("Rim band width, in the box's units", float) = 3.0
    _RimAmbient ("Rim ambient (0 directional, 1 even)", float) = 0.5
    _Chromatic  ("Chromatic aberration",            float) = 0.20
    _Noise      ("Grain amount",           float) = 0.0
    _LightDir   ("Light direction",        vec2)  = (-0.55, -0.83)
}

Keywords {
    WITH_REFRACTION ("Refracts the backdrop through its bezel", switched)
    WITH_CHROMATIC ("Splits the refraction by colour", switched)
    WITH_SPECULAR ("A rim and glow along the light", switched)
    WITH_NOISE ("Grain", switched)
    OVER_PICTURE ("Over a kept picture, premultiplied", switched)
    ERASES ("Over a picture: erases what the pane replaces", switched)
}

// The backdrop's colour at a point in its texels: what shows, its alpha read over a kept picture alone (another
// target's is whatever its owner left). Mirrored once at the sampleable rect, as Chromium extends a backdrop:
// clamping smeared the edge's last column across the bezel; folding more than once striped it.
vec2 cg_backdropUv(vec2 px) {
    vec2 b = px / _GridSize;
    vec2 lo = _CaptureRect.xy;
    vec2 size = max(_CaptureRect.zw - lo, vec2(1e-6));
    vec2 t = clamp((b - lo) / size, -1.0, 2.0);
    return lo + (1.0 - abs(mod(t, 2.0) - 1.0)) * size;
}

// One lens tap: sharp at the bezel, where the refraction is, blurred in the interior.
vec4 cg_lensTap(vec2 px, float edge) {
    vec2 b = cg_backdropUv(px);
    return mix(texture(_SharpTex, b), texture(_MainTex, b), smoothstep(0.0, 1.0, edge));
}

void surface(in CgUiInput i, inout CgUiSurface s) {
    // param is unclamped: the SDF cuts past the box.
    vec2 halfSize = _BoxSize * 0.5;
    vec2 localPos = (i.param - 0.5) * _BoxSize;
    // The box's units per target pixel, each screen axis: its pose at this pixel. Inverted, it carries the lens's
    // offset from the box's units into pixels.
    mat2 unitsPerPx = mat2(dFdx(localPos), dFdy(localPos));
    // Rotated, its edge filters over a pixel and a half, as a rotated image's does
    bool rotated = abs(unitsPerPx[0].y) + abs(unitsPerPx[1].x)
            > 1.0e-4 * (abs(unitsPerPx[0].x) + abs(unitsPerPx[1].y));
    float ramp = rotated ? 1.5 : 1.0;
    float det = determinant(unitsPerPx);
    mat2 pxPerUnit = abs(det) > 1e-12 ? inverse(unitsPerPx) : mat2(0.0);
    vec2 px = gl_FragCoord.xy + _TargetOffset;
    float dist = sdf_rounded_box(localPos, halfSize, _CornerRadiusX, _CornerRadiusY);
    // Exactly one pixel of ramp, not sdf_coverage's two: glass replaces what is behind it, and a softer edge
    // let the unblurred backdrop bleed through every straight edge's last row.
    float coverage = clamp(0.5 - dist / (max(fwidth(dist), 1e-4) * ramp), 0.0, 1.0);

    // A target pixel in the box's units: the floors below are a pixel whatever the box is measured in.
    float unitPx = max(length(fwidth(localPos)), 1e-6);

    // The lens's surface: the box with every corner rounded at least a bezel wide. Under the box's own corners the
    // band reached the medial axis, where the nearest edge switches and the normal flips: a crease down each
    // diagonal. The outline and the rim keep the box's corners.
    float bezel = max(unitPx, _Bezel);
    float most = min(halfSize.x, halfSize.y);
    vec4 lensRx = min(max(_CornerRadiusX, vec4(bezel)), vec4(most));
    vec4 lensRy = min(max(_CornerRadiusY, vec4(bezel)), vec4(most));
    float lensDist = sdf_rounded_box(localPos, halfSize, lensRx, lensRy);

    // 0 at the boundary, 1 where the glass goes flat. No bezel is no rim: frosted to the edge.
    float edge  = _Bezel > 0.0 ? clamp(-lensDist / bezel, 0.0, 1.0) : 1.0;

    vec2 disp = vec2(0.0, 0.0);
    vec2 grad = vec2(0.0, 0.0);
    float slope = 0.0;

#if defined(WITH_REFRACTION) || defined(WITH_SPECULAR)
    grad = cg_sdfGradient(localPos, halfSize, lensRx, lensRy, 0.5 * unitPx);
    // The normal's tilt by central difference, clamped: at x = 0 it is unbounded.
    const float d = 0.02;
    slope = (cg_glassHeight(edge + d) - cg_glassHeight(edge - d)) / (2.0 * d);
    slope = min(slope, 8.0);
#endif

#ifdef WITH_REFRACTION
    // Snell's law for a ray perpendicular to the backdrop: theta1 = atan(slope), the offset tan(theta1 - theta2)
    // over the bezel's thickness. Zero where the glass is flat.
    float theta1 = atan(slope);
    float theta2 = asin(clamp(sin(theta1) / max(1.0, _Ior), -1.0, 1.0));
    float shift  = tan(theta1 - theta2) * bezel;
    disp = pxPerUnit * (grad * shift);
#endif

#ifdef WITH_CHROMATIC
    // Three taps at three displacement scales, one channel each: each wavelength refracts by its own angle. Red
    // bends most, blue least.
    vec4 red = cg_lensTap(px + disp * (1.0 + 0.20 * _Chromatic), edge);
    vec4 green = cg_lensTap(px + disp * (1.0 + 0.10 * _Chromatic), edge);
    vec4 blue = cg_lensTap(px + disp, edge);
    vec4 c = vec4(red.r, green.g, blue.b, (red.a + green.a + blue.a) / 3.0);
#else
    vec4 c = cg_lensTap(px + disp, edge);
#endif

    bool linearScene = CG_LINEAR_SCENE;
#ifdef OVER_PICTURE
    float held = clamp(c.a, 0.0, 1.0);
    if (linearScene) c.rgb = linear_to_srgb(max(c.rgb / max(c.a, 1e-4), vec3(0.0))) * c.a;
    c = cg_glassColorPremultiplied(c, _BeforeR, _BeforeG, _BeforeB, _BeforeA, _BeforeOff, _Lum,
                                   _AfterR, _AfterG, _AfterB, _AfterA, _AfterOff);
#else
    // The colour work in sRGB, as a browser composites, so a look reads the same on the screen and in the linear HDR
    // scene; the blur stays linear. Tinted in linear light, a 12% white pane came out 38% white.
    if (linearScene) c.rgb = linear_to_srgb(max(c.rgb, vec3(0.0)));

    // The filter's colour steps: a saturate, contrast or tint is a matrix, Fluent's luminosity between them
    c.rgb = cg_glassColor(c.rgb, _BeforeR, _BeforeG, _BeforeB, _BeforeOff, _Lum, _AfterR, _AfterG, _AfterB, _AfterOff);
#endif

#ifdef WITH_SPECULAR
    // Symmetric about the light axis, |dot|: light entering one edge leaves through the opposite one. One-sided
    // lighting reads as an embossed button.
    float proj = abs(dot(grad, normalize(_LightDir + vec2(1e-6, 0.0))));

    // Two terms, the thin rim dominant (0.25 against 0.10): a broad term alone reads as bloom.
    float glow = _Glow * pow(proj, 1.5) * (1.0 - edge);

    // 1 at the boundary, 0 one band in; in the box's units, whatever the bezel.
    float band = clamp(1.0 + dist / max(0.5 * unitPx, _EdgeWidth), 0.0, 1.0);

    // The rim is an ambient floor plus the directional pair: proj alone is 0 at the corners perpendicular to the
    // light, and the outline vanished there. _RimAmbient 0 is fully directional, 1 an even hairline.
    float rimLight = mix(pow(proj, 1.5), 1.0, clamp(_RimAmbient, 0.0, 1.0));
    float rim  = _EdgeHighlight * band * rimLight;

    c.rgb += vec3(glow + rim) * _Specular;
#endif

#ifdef WITH_NOISE
    // Grain: over a flat backdrop it is what reads as a material, and it breaks up banding.
    c.rgb += (hash12(gl_FragCoord.xy) - 0.5) * _Noise;
#endif

    // Half a level of noise either way, as gradients have: a wide blur is a shallow ramp, which an 8-bit target bands
    float dither = (hash12(gl_FragCoord.xy + 17.0) - 0.5) / 255.0;
#ifdef OVER_PICTURE
    dither *= c.a;
#endif
    c.rgb += dither;

    // The quad's colour tints rgb; its alpha scales the pane.
    c.rgb *= i.color.rgb;
    // Held to 0..1, as the screen's 8-bit target holds it: saturation above 1 and the highlight pass white, which the
    // HDR scene keeps and the post chain rolls toward white and blooms.
#ifdef OVER_PICTURE
    // Where the picture holds nothing, its fallback: the glass by how much is held there
    if (_FillsEmpty > 0.5) {
        c = mix(vec4(_Empty.rgb * _Empty.a, _Empty.a), vec4(c.rgb / max(c.a, 1e-4), 1.0), held);
    }
    c = clamp(c, 0.0, 1.0);
    if (linearScene) c.rgb = srgb_to_linear(clamp(c.rgb / max(c.a, 1e-4), 0.0, 1.0)) * c.a;
#ifdef ERASES
    // With the pane drawn over it after, what was there is left at 1 - its coverage: nothing to erase where it is opaque
    float covers = coverage * _PaneOpacity;
    float over = covers * c.a * i.color.a;
    s.color = vec4(0.0, 0.0, 0.0, max(covers - over, 0.0) / max(1.0 - over, 1e-4));
    s.coverage = 1.0;
#else
    s.color = c * i.color.a;
    s.coverage = coverage;
#endif
    s.premultiplied = true;
#else
    if (linearScene) c.rgb = srgb_to_linear(clamp(c.rgb, 0.0, 1.0));
    s.color = vec4(c.rgb, i.color.a);
    s.coverage = coverage;
    s.premultiplied = false;
#endif
}
