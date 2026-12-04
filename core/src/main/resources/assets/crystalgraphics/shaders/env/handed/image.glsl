// Which layer of a picture's 2D array shows. Handed to a program whose source names CG_IMAGE_FRAME, which then binds
// _cg_timeline<name> beside every sampler2DArray property <name>.
//
//   CG_IMAGE_FRAME(_Flames)                          the frame showing now, as the canvas shows it
//   CG_IMAGE_FRAME_AT(_Flames, CG_TIME - spawnTime)  the frame so many seconds after its first: a particle's own age
//
//   vec4 c = texture(_Flames, vec3(uv, CG_IMAGE_FRAME(_Flames)));
//
// The timeline (CgImageTexture): texel 0 = (frames, plays, each frame's ms where all are equal, one play's ms),
// texel 1 = (the frame showing now), then each frame's start in ms. A texture bound by hand reads frame 0.
#ifndef CG_ENV_IMAGE_INCLUDED
#define CG_ENV_IMAGE_INCLUDED

float cg_imageFrame(sampler2D timeline) {
    return texelFetch(timeline, ivec2(1, 0), 0).x;
}

float cg_imageFrameAt(sampler2D timeline, float seconds) {
    vec4 head = texelFetch(timeline, ivec2(0, 0), 0);
    int count = int(head.x + 0.5);
    if (count <= 1 || seconds <= 0.0) return 0.0;
    int plays = int(head.y + 0.5);
    float total = head.w;
    // Past the last frame's start of the last play, a finite one holds it
    float ms = floor(seconds * 1000.0 + 0.05);
    float lastStart = texelFetch(timeline, ivec2(count + 1, 0), 0).x;
    if (plays > 0 && ms >= total * float(plays) - (total - lastStart)) return float(count - 1);
    float t = mod(ms, total);
    if (head.z > 0.0) return min(floor(t / head.z), float(count - 1));
    int lo = 0, hi = count - 1;
    // At most 256 frames are resident, so 9 halvings
    for (int n = 0; n < 9 && lo < hi; n++) {
        int mid = (lo + hi + 1) / 2;
        if (texelFetch(timeline, ivec2(2 + mid, 0), 0).x <= t) lo = mid;
        else hi = mid - 1;
    }
    return float(lo);
}

#define CG_IMAGE_FRAME(name) cg_imageFrame(_cg_timeline##name)
#define CG_IMAGE_FRAME_AT(name, seconds) cg_imageFrameAt(_cg_timeline##name, seconds)

#endif
