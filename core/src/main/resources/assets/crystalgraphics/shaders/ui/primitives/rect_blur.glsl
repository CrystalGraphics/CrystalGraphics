// A Gaussian-blurred rectangle's coverage, analytically. Ported from Skia Graphite (BSD-3-Clause, THIRD-PARTY.md):
// $rect_blur_coverage_fn (sksl_graphite_frag.sksl), AnalyticBlurMask::MakeRect, skgpu::CreateIntegralTable.
//
//
// A rounded rect's is Graphite's too: $analytic_rrect_blur_coverage_fn and $eval_corner, the rect's blur with each
// corner's cut-away taken off by four-point Gauss-Legendre quadrature. Within a level of 255 of a true Gaussian while
// the blur is wide beside the radius, and about ten at worst where it is narrow.
//
// Changed: a corner may be cut straight, both its radii negative, whose indent is a line. And the integral table is evaluated as its function, T(t) = 0.5 * (erf((3 - 6t) / sqrt(2)) + 1), since a second
// sampler would split the batch; erf is Abramowitz and Stegun 7.1.26 (error 1.5e-7, below the table's 8 bits).
// Coordinates are the rect's own space: the text shadow passes the quad's unit parameter, sigma per axis.
#pragma once

#if !defined(CG_VERTEX_STAGE) && !defined(CG_COMPUTE_STAGE)
float rect_blur_erf(float x) {
    float s = sign(x);
    float a = abs(x);
    float t = 1.0 / (1.0 + 0.3275911 * a);
    float y = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t
                    + 0.254829592) * t * exp(-a * a);
    return s * y;
}

// The integral table's value at t: 1 at and inside the inset edge, 0 six sigma past it.
float rect_blur_integral(float t) {
    if (t <= 0.0) return 1.0;
    if (t >= 1.0) return 0.0;
    return 0.5 * (rect_blur_erf((3.0 - 6.0 * t) * 0.70710678) + 1.0);
}

// $rect_blur_coverage_fn. rect is the blurred rect INSET by three sigma (L, T, R, B); invSixSigma is per axis.
float rect_blur_coverage(vec2 coords, vec4 rect, vec2 invSixSigma) {
    float xCoverage;
    float yCoverage;
    if (rect.x <= rect.z && rect.y <= rect.w) {
        // The nearest edge on each axis decides; the inset puts that edge at t = 0.
        vec2 pos = max(rect.xy - coords, coords - rect.zw);
        xCoverage = rect_blur_integral(invSixSigma.x * pos.x);
        yCoverage = rect_blur_integral(invSixSigma.y * pos.y);
    } else {
        // Narrower than six sigma: both edges reach the fragment, so both half-planes are subtracted.
        vec4 d = vec4(rect.xy - coords, coords - rect.zw);
        xCoverage = 1.0 - rect_blur_integral(invSixSigma.x * d.x) - rect_blur_integral(invSixSigma.x * d.z);
        yCoverage = 1.0 - rect_blur_integral(invSixSigma.y * d.y) - rect_blur_integral(invSixSigma.y * d.w);
    }
    return xCoverage * yCoverage;
}

// The Gaussian's CDF at an offset from the pixel, k being 1 / (sigma * sqrt(2)).
float rect_blur_cdf(float offset, float k) {
    return 0.5 + 0.5 * rect_blur_erf(offset * k);
}

// $eval_corner: what one rounded corner takes off the rect's blur, to be added to it. In the top left corner's terms:
// the arc indents in +x from left and sweeps +y from top; the caller reflects pos and cdfLeft for the others. Both radii
// negative: a line in the arc's place.
float rrect_blur_corner(vec2 pos, float top, float left, float rx, float ry, float cdfLeft, float k, float reach) {
    bool cut = rx < 0.0;
    rx = abs(rx);
    ry = abs(ry);
    float yStart = top - pos.y;
    float yEnd = yStart + ry;
    float yLo = yStart, yHi = yEnd, cdfLo, cdfHi;
    if (yStart < -reach) {
        yLo = -reach;
        cdfLo = 0.0;
    } else {
        cdfLo = rect_blur_cdf(yStart, k);
    }
    if (yEnd > reach) {
        yHi = reach;
        cdfHi = 1.0;
    } else {
        cdfHi = rect_blur_cdf(yEnd, k);
    }
    if (cdfHi - cdfLo < 0.001) return 0.0;
    // Where the arc passes within the blur's reach of pos: its indent runs from rx at yStart to 0 at yEnd
    float dist = pos.x - left;
    float indentLo = max(0.0, dist - reach), indentHi = min(rx, dist + reach);
    if (indentLo >= indentHi) return 0.0;
    float dyNear = 0.0, dyFar = ry;
    if (indentHi < rx) {
        float t = (rx - indentHi) / rx;
        dyNear = ry * (cut ? t : 1.0 - sqrt(max(0.0, 1.0 - t * t)));
    }
    if (indentLo > 0.0) {
        float t = (rx - indentLo) / rx;
        dyFar = ry * (cut ? t : 1.0 - sqrt(max(0.0, 1.0 - t * t)));
    }
    float lo = yStart + dyNear, cdfFrom;
    if (lo < yLo) {
        lo = yLo;
        cdfFrom = cdfLo;
    } else {
        cdfFrom = rect_blur_cdf(lo, k);
    }
    float hi = yStart + dyFar, cdfTo;
    if (hi > yHi) {
        hi = yHi;
        cdfTo = cdfHi;
    } else {
        cdfTo = rect_blur_cdf(hi, k);
    }
    // Rows where the arc is past the reach: the edge there is wholly to the right of it
    float result = max(cdfFrom - cdfLo, 0.0) * (cdfLeft - 1.0);
    float range = cdfTo - cdfFrom;
    if (range < 0.001) return result;
    const vec4 nodes = vec4(-0.8611363, -0.3399810, 0.3399810, 0.8611363);
    const vec4 weights = vec4(0.3478548, 0.6521452, 0.6521452, 0.3478548);
    float centre = 0.5 * (lo + hi), halfLength = 0.5 * (hi - lo);
    float edge = 0.0, total = 0.0;
    for (int i = 0; i < 4; i++) {
        float y = centre + halfLength * nodes[i];
        float dy = y - yStart;
        float indent = rx - rx / ry * (cut ? dy : sqrt(max(0.0, dy * (2.0 * ry - dy))));
        float w = exp(-(y * k) * (y * k)) * weights[i];
        edge += w * rect_blur_cdf(left + indent - pos.x, k);
        total += w;
    }
    if (total >= 0.001) result += range * (cdfLeft - edge / total);
    return result;
}

// A rounded rect's blurred coverage at p, the rect centred on 0: radii per corner, top-left, top-right, bottom-right,
// bottom-left, horizontal in rx and vertical in ry, no two corners overlapping. sigma > 0.
float rrect_blur_coverage(vec2 p, vec2 halfSize, vec4 rx, vec4 ry, float sigma) {
    float k = 1.0 / (sigma * 1.41421356);
    float reach = floor(ceil(6.0 * sigma) / 2.0);
    float l = -halfSize.x, t = -halfSize.y, r = halfSize.x, b = halfSize.y;
    float cl = rect_blur_cdf(l - p.x, k), cr = rect_blur_cdf(r - p.x, k);
    float v = (cr - cl) * (rect_blur_cdf(b - p.y, k) - rect_blur_cdf(t - p.y, k));
    if (rx.x != 0.0 && ry.x != 0.0) v += rrect_blur_corner(p, t, l, rx.x, ry.x, cl, k, reach);
    if (rx.y != 0.0 && ry.y != 0.0) v += rrect_blur_corner(vec2(2.0 * r - p.x, p.y), t, r, rx.y, ry.y, 1.0 - cr, k, reach);
    if (rx.z != 0.0 && ry.z != 0.0) v += rrect_blur_corner(2.0 * vec2(r, b) - p, b, r, rx.z, ry.z, 1.0 - cr, k, reach);
    if (rx.w != 0.0 && ry.w != 0.0) v += rrect_blur_corner(vec2(p.x, 2.0 * b - p.y), b, l, rx.w, ry.w, cl, k, reach);
    return clamp(v, 0.0, 1.0);
}

// An outer shadow of a rect; insetRect is already inset by three sigma.
float rect_shadow_outer(vec2 param, vec2 invSixSigma, vec4 insetRect) {
    return rect_blur_coverage(param, insetRect, invSixSigma);
}

// An inset shadow of the unit rect: the canvas outside a hole shrunk by the spread and moved by the offset.
// A zero invSixSigma on both axes is no blur, and the hole is its sharp rect.
float rect_shadow_inset(vec2 param, vec2 offset, vec2 invSixSigma, vec2 spread) {
    vec4 hole = vec4(spread + offset, vec2(1.0) - spread + offset);
    float holeCoverage;
    if (invSixSigma.x <= 0.0 || invSixSigma.y <= 0.0) {
        vec2 inside = step(hole.xy, param) * step(param, hole.zw);
        holeCoverage = inside.x * inside.y;
    } else {
        vec2 threeSigma = 0.5 / invSixSigma;
        holeCoverage = rect_blur_coverage(param, vec4(hole.xy + threeSigma, hole.zw - threeSigma), invSixSigma);
    }
    return 1.0 - holeCoverage;
}
#endif
