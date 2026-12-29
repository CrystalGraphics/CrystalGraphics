package com.crystalgraphics.api.canvas;

import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.font.CgGlyphKey;
import com.crystalgraphics.api.font.CgGlyphPlacement;
import com.crystalgraphics.api.texture.CgSampler;
import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.api.texture.CgTextures;
import com.crystalgraphics.svg.SvgPicture;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.media.image.CgImage;
import com.crystalgraphics.media.image.gpu.CgImageTexture;
import com.crystalgraphics.gpu.resource.CgTexture2D;
import com.crystalgraphics.gpu.resource.CgTexture2DArray;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.render.CgFrameClock;
import com.crystalgraphics.render.CgRenderer;
import com.crystalgraphics.render.graph.CgComputePass;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.render.ui.effect.CgAlphaDistanceField;
import com.crystalgraphics.render.ui.effect.CgPictureFieldKernels;
import com.crystalgraphics.text.atlas.CgGlyphAtlas;

import javax.annotation.Nullable;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Pictures' silhouettes as distance fields, for drawing a picture's outline, glows and shadows
 * ({@code CgCanvas.pictureEffects}). Every field is built on the GPU from the texture the picture is drawn from, by a
 * kernel at the frame's end ({@code CgPictureFieldKernels}), and placed in an atlas of its own, so a picture never takes
 * a glyph's place.
 *
 * <pre>{@code
 * int size = canvas.deviceSize(w, h);                     // how big it is drawn, in pixels
 * int reach = canvas.deviceLength(style.reach());         // how far its effect reaches past it, in pixels
 * CgPictureField field = CgPictureFields.of("mymod:textures/gui/icon.png", size, reach);   // null until built
 * if (field == null) canvas.loading();
 * else canvas.pictureEffects(field, x, y, w, h, style, tint, false);           // what draws under the picture
 *
 * CgPictureField heart = CgPictureFields.of(sheet, 16, 0, 16, 16, size, reach);  // a region of a texture you draw from
 * CgPictureField icon = CgPictureFields.of(svg, size, reach);                    // an SVG's shape, drawn then built
 * CgPictureField party = CgPictureFields.of(gif, 0, 0, 0, 0, true, size, reach); // a CgImage: the frame showing now
 * canvas.pictureEffects(radar, x, y, 64, 64, 1f, GLOWING, 0xFFFFFFFF, false);  // a CgPicture: its field is found for you
 * }</pre>
 *
 * <ul>
 *   <li>Asked on any thread; never waits. A field asked for in a frame is built after it and draws from the next.</li>
 *   <li>A picture that will not load (the missing texture) has no field: null, logged once, and not
 *       {@link #building}.</li>
 *   <li>An animated {@code CgImage} has a field a frame, each built once, at most {@link #MAX_FRAME_TEXELS} a side;
 *       a streamed one has one, built again as its frame moves.</li>
 *   <li>A {@code CgPicture}'s field is built again when its version moves, into the same place: the last one draws
 *       until then. At most {@link #BUILDS_PER_FRAME} builds a frame.</li>
 *   <li>A field is built at the size it is drawn ({@code size}, the picture's long side on screen in pixels, rounded up
 *       to a step of a half octave), so its edges hold at any zoom. Asked for larger than it was built, it is built
 *       again at the new size, the last one drawing until then; asked smaller, the larger one draws. At most
 *       {@link #MAX_TEXELS}: a picture drawn larger stretches its field.</li>
 *   <li>Its range covers the effect's {@code reach} on screen: an effect reaches half the range past the edge, and the
 *       range is as small as that allows, since the field holds 8 bits a texel and a smaller range is a finer step.
 *       Asked to reach further, the field is built again.</li>
 *   <li>A file's coverage is sampled as its texture draws: bilinearly, or by its nearest pixel where the texture's
 *       sampler is nearest, so pixel art keeps its square steps.</li>
 *   <li>A blurred shadow or glow is a cell of its own beside the field ({@link #shadow}): the silhouette grown and
 *       blurred, as CSS's {@code drop-shadow} is, so two edges' light adds in a corner. A field's distance alone
 *       creases there.</li>
 * </ul>
 */
public final class CgPictureFields {

    private static final Logger LOGGER = Logger.getLogger(CgPictureFields.class.getName());

    /** The most texels a picture's long side becomes in its field. */
    public static final int MAX_TEXELS = 512;
    /** The fewest: a picture drawn smaller still keeps a field this size. */
    public static final int MIN_TEXELS = 16;
    /** The least range in texels: an effect reaches half of it past the picture's edge. */
    public static final float RANGE = 48f;
    /** The most: an effect reaching further on screen is cut off there. */
    public static final float MAX_RANGE = 384f;
    /** Builds a frame at most; the rest wait for the next. */
    public static final int BUILDS_PER_FRAME = 32;
    /** The most texels a side of one frame of an animation: it holds a field a frame. */
    public static final int MAX_FRAME_TEXELS = 256;
    /** Pixels an SVG is drawn at for its field, per field texel each way: its coverage then averages 4 x 4. */
    private static final int SVG_SAMPLES = 4;

    // Threads: every map, the queue and each entry's fields are guarded by the class's lock
    /** By the immutable image or document a field is of: the entry goes with it. */
    private static final Map<Object, Entry> BY_IDENTITY = new WeakHashMap<>();
    /** By a texture's region: the textures a picture is drawn from are kept by their caches for the session. */
    private static final Map<Region, Entry> BY_REGION = new HashMap<>();
    /** A picture handle's fields, a region and filtering each: they go with the handle. */
    private static final Map<CgImage, Map<ImageRegion, ImageFields>> BY_IMAGE = new WeakHashMap<>();
    private static final ArrayDeque<Entry> QUEUE = new ArrayDeque<>();
    /** Each field's shadow cells, by their quantised shape: kept while the field is, built again with a new one. */
    private static final Map<CgPictureField, Map<ShadowKey, ShadowCell>> SHADOWS = new WeakHashMap<>();
    private static final ArrayDeque<ShadowCell> SHADOW_QUEUE = new ArrayDeque<>();
    private static long serial;
    @Nullable private static CgGlyphAtlas atlas;
    @Nullable private static CgRecording recording;
    @Nullable private static CgCanvas svgCanvas;

    private CgPictureFields() {
    }

    /**
     * {@code path}'s field, from its shared texture ({@code CgTextures.of(path)}), for the picture drawn {@code size}
     * pixels on its long side under an effect reaching {@code reach} pixels past it; null until built or if it failed.
     */
    @Nullable
    public static CgPictureField of(String path, int size, int reach) {
        return of(CgTextures.of(path), 0, 0, 0, 0, size, reach);
    }

    /** A region of {@code path}, in the file's own pixels: {@link #of(CgTexture, int, int, int, int, int, int)} of its texture. */
    @Nullable
    public static CgPictureField of(String path, int x, int y, int w, int h, int size, int reach) {
        return of(CgTextures.of(path), x, y, w, h, size, reach);
    }

    /**
     * The field of a region of {@code texture}, in its own pixels from its row 0 down, as a file loads: a sprite in a
     * sheet, a picture's region. A zero width or height is the whole texture. Pass the texture the picture is drawn
     * from, so nothing is loaded twice and its coverage is sampled as it draws. {@code size} is the picture's long side
     * as drawn and {@code reach} how far its effect reaches past it, both in pixels ({@code CgCanvas.deviceSize},
     * {@code CgCanvas.deviceLength} of {@code CgEffect.reach}).
     *
     * <pre>{@code
     * CgPictureField heart = CgPictureFields.of(icons, 16, 0, 16, 16, canvas.deviceSize(32, 32),
     *         canvas.deviceLength(GLOWING.reach()));
     * if (heart == null && CgPictureFields.building(icons, 16, 0, 16, 16)) canvas.loading();
     * }</pre>
     *
     * <ul>
     *   <li>A region past the texture's edge is clipped to it; one wholly outside it has no field, logged once.</li>
     * </ul>
     */
    @Nullable
    public static CgPictureField of(CgTexture texture, int x, int y, int w, int h, int size, int reach) {
        Region region = new Region(texture, x, y, w, h);
        synchronized (CgPictureFields.class) {
            Entry e = BY_REGION.get(region);
            if (e == null) BY_REGION.put(region, e = new Entry(new WeakReference<>(region), region.toString()));
            return e.wanted(0L, texels(size), range(reach));
        }
    }

    /** Whether {@link #of(CgTexture, int, int, int, int, int, int)}'s null means "draw it again later" rather than "no field". */
    public static boolean building(CgTexture texture, int x, int y, int w, int h) {
        synchronized (CgPictureFields.class) {
            Entry e = BY_REGION.get(new Region(texture, x, y, w, h));
            return e != null && e.building();
        }
    }

    /**
     * The field of the frame {@code image} shows now, from its region {@code (x, y, w, h)} in the file's own pixels (a
     * zero width or height is the whole picture), drawn {@code size} pixels on its long side under an effect reaching
     * {@code reach} past it. Every frame of an animation is asked for at once and built once; until the one showing is
     * built, the last one answered draws.
     *
     * <pre>{@code
     * CgPictureField field = CgPictureFields.of(party, 0, 0, 0, 0, true, canvas.deviceSize(w, h),
     *         canvas.deviceLength(GLOWING.reach()));
     * if (CgPictureFields.building(party, 0, 0, 0, 0, true, canvas.deviceSize(w, h))) canvas.loading();
     * if (field != null) canvas.pictureEffects(field, x, y, w, h, GLOWING, 0xFFFFFFFF, false);
     * }</pre>
     *
     * <ul>
     *   <li>Pass the {@code size} the picture is drawn at: its field is cut from the same decoded size it draws.</li>
     *   <li>{@code smooth} false reads it by its nearest pixel, as a pixelated draw does.</li>
     *   <li>Null while it decodes, and for a picture that failed ({@code image.error()}).</li>
     * </ul>
     */
    @Nullable
    public static CgPictureField of(CgImage image, int x, int y, int w, int h, boolean smooth, int size, int reach) {
        if (image.error() != null) return null;
        CgImage at = image.sized(size, size);
        if (!at.ready()) return null;
        int frame = at.currentFrame();
        synchronized (CgPictureFields.class) {
            ImageFields fields = fields(at, image, new ImageRegion(x, y, w, h, smooth));
            if (fields.version != at.version()) fields.reset(at);
            int texels = Math.min(texels(size), fields.entries.length > 1 || fields.streamed ? MAX_FRAME_TEXELS : MAX_TEXELS);
            float range = range(reach);
            CgPictureField now;
            if (fields.streamed) {
                now = fields.entries[0].wanted(frame, texels, range);
            } else {
                frame = Math.min(frame, fields.entries.length - 1);
                now = fields.entries[frame].wanted(0L, texels, range);
                // Every other frame once, and again when asked larger or reaching further
                if (texels > fields.texels || range > fields.range) {
                    fields.texels = Math.max(fields.texels, texels);
                    fields.range = Math.max(fields.range, range);
                    for (Entry each : fields.entries) each.wanted(0L, fields.texels, fields.range);
                }
            }
            int shown = fields.streamed ? 0 : frame;
            if (now != null) fields.last = fields.entries[shown];
            else if (fields.last != null) now = fields.last.wanted(fields.last.wantedVersion, fields.texels, fields.range);
            return now;
        }
    }

    /**
     * Whether the frame {@code image} shows now has no field of its own yet but will: draw it again. Takes what
     * {@link #of(CgImage, int, int, int, int, boolean, int, int)} took.
     */
    public static boolean building(CgImage image, int x, int y, int w, int h, boolean smooth, int size) {
        if (image.error() != null) return false;
        CgImage at = image.sized(size, size);
        if (!at.ready()) return true;
        int frame = at.currentFrame();
        synchronized (CgPictureFields.class) {
            Map<ImageRegion, ImageFields> regions = BY_IMAGE.get(at);
            ImageFields fields = regions == null ? null : regions.get(new ImageRegion(x, y, w, h, smooth));
            if (fields == null) return false;
            Entry e = fields.entries[fields.streamed ? 0 : Math.min(frame, fields.entries.length - 1)];
            if (e.failed) return false;
            return e.field == null || fields.streamed && e.builtVersion != frame;
        }
    }

    private static ImageFields fields(CgImage at, CgImage file, ImageRegion region) {
        Map<ImageRegion, ImageFields> regions = BY_IMAGE.computeIfAbsent(at, k -> new HashMap<>());
        ImageFields fields = regions.get(region);
        if (fields == null) {
            regions.put(region, fields = new ImageFields(region, file.width(), file.height()));
            fields.reset(at);
        }
        return fields;
    }

    /**
     * The field of a picture already on the GPU, its texture and region as {@code image} has them, at its producer's
     * {@code version}: built again whenever the version moves. Null until its first build; after that the last field
     * built, while a newer one waits. {@code CgCanvas.pictureEffects(CgPicture, ...)} asks it for you. Its field is as
     * many texels as the image has pixels: a producer draws it at the size it shows.
     *
     * <pre>{@code
     * CgPicture.Image image = picture.image(pw, ph, scale);
     * CgPictureField field = image == null ? null : CgPictureFields.of(image, picture.version(), reach);
     * }</pre>
     *
     * <ul>
     *   <li>Null for {@link CgPicture.Image#MISSING}: a failed picture has no silhouette.</li>
     *   <li>Kept while {@code image} is: a producer makes a new image when its texture or region changes.</li>
     * </ul>
     */
    @Nullable
    public static CgPictureField of(CgPicture.Image image, long version, int reach) {
        if (image == CgPicture.Image.MISSING || image.texture == null) return null;
        synchronized (CgPictureFields.class) {
            Entry e = BY_IDENTITY.get(image);
            if (e == null) BY_IDENTITY.put(image, e = new Entry(new WeakReference<>(image), "a picture"));
            return e.wanted(version, 0, range(reach));
        }
    }

    /**
     * The field of an SVG document's shape, drawn by the canvas and then built: an icon's, drawn {@code size} pixels on
     * its long side. Null until built. Its colours play no part, and a monochrome icon's widened stroke
     * ({@code CgBrush.flat}) is not in it.
     *
     * <pre>{@code
     * CgPictureField field = CgPictureFields.of(icon, canvas.deviceSize(w, h), canvas.deviceLength(GLOWING.reach()));
     * if (field == null && CgPictureFields.building(icon)) canvas.loading();
     * }</pre>
     */
    @Nullable
    public static CgPictureField of(SvgPicture svg, int size, int reach) {
        if (svg.isEmpty() || svg.width() <= 0f || svg.height() <= 0f) return null;
        synchronized (CgPictureFields.class) {
            Entry e = BY_IDENTITY.get(svg);
            if (e == null) BY_IDENTITY.put(svg, e = new Entry(new WeakReference<>(svg), "an SVG"));
            return e.wanted(0L, texels(size), range(reach));
        }
    }

    /** Whether {@code svg}'s field is still to be built: a null from {@link #of(SvgPicture, int, int)} means "draw it again later". */
    public static boolean building(SvgPicture svg) {
        synchronized (CgPictureFields.class) {
            Entry e = BY_IDENTITY.get(svg);
            return e != null && e.building();
        }
    }

    /**
     * {@code field}'s shadow or glow blurred: the silhouette grown by {@code spread}, blurred by a Gaussian of
     * {@code sigma}, and for an {@code inset} one the space outside it moved by its offset and cut by the picture's
     * edge less {@code clip} (an outline's inner part, as text's inset cells are). All lengths in field texels. Null until built, at the frame's end; draw the step from the field meanwhile.
     *
     * <pre>{@code
     * float t = texelsPerLocal;
     * CgPictureShadow cell = CgPictureFields.shadow(field, false, step.spread() * t, step.blur() * t, 0f, 0f, 0f);
     * }</pre>
     *
     * <ul>
     *   <li>Any thread. Each ask stamps the cell as used in the atlas, so a cell drawn every frame is never evicted.</li>
     *   <li>Spread is kept to an eighth of a texel, sigma and offset to a quarter: a dragged blur builds a cell a step.</li>
     * </ul>
     */
    @Nullable
    public static CgPictureShadow shadow(CgPictureField field, boolean inset, float spread, float sigma, float offsetX,
                                         float offsetY, float clip) {
        return shadow(field, new ShadowKey(inset, Math.round(Math.max(0f, spread) * 8f),
                Math.round(Math.max(0f, sigma) * 4f), inset ? Math.round(offsetX * 4f) : 0,
                inset ? Math.round(offsetY * 4f) : 0, inset ? Math.round(Math.max(0f, clip) * 8f) : 0, false));
    }

    /**
     * An outer shadow with the shape's own place cut out of it, for a shadow drawn moved by {@code (offsetX, offsetY)}
     * texels: as {@link #shadow}, and it shows nothing through a see-through picture.
     *
     * <pre>{@code
     * CgPictureShadow cell = CgPictureFields.knockoutShadow(field, spread, sigma, offsetX, offsetY);
     * }</pre>
     */
    @Nullable
    public static CgPictureShadow knockoutShadow(CgPictureField field, float spread, float sigma, float offsetX,
                                                 float offsetY) {
        return shadow(field, new ShadowKey(false, Math.round(Math.max(0f, spread) * 8f),
                Math.round(Math.max(0f, sigma) * 4f), Math.round(offsetX * 4f), Math.round(offsetY * 4f), 0, true));
    }

    @Nullable
    private static CgPictureShadow shadow(CgPictureField field, ShadowKey key) {
        synchronized (CgPictureFields.class) {
            ShadowCell c = SHADOWS.computeIfAbsent(field, f -> new HashMap<>()).get(key);
            if (c == null) {
                SHADOWS.get(field).put(key, c = new ShadowCell(field, key));
                c.queued = true;
                SHADOW_QUEUE.add(c);
                return null;
            }
            if (c.built == null) return null;
            CgGlyphPlacement now = atlas().get(c.atlasKey(), CgFrameClock.frameIndex());
            if (now == null) {
                c.built = null;   // evicted: built again
                if (!c.queued) {
                    c.queued = true;
                    SHADOW_QUEUE.add(c);
                }
                return null;
            }
            return c.built;
        }
    }

    /**
     * Builds the fields asked for since the last call, at most {@link #BUILDS_PER_FRAME}, in one recording executed now.
     * Called once a frame by the engine's frame tick, on the render thread; never by anyone else.
     */
    public static void buildQueued() {
        CgPictureFieldKernels.runChecks();
        Entry[] batch;
        synchronized (CgPictureFields.class) {
            if (QUEUE.isEmpty() && SHADOW_QUEUE.isEmpty()) return;
            if (!CgPictureFieldKernels.ready()) {
                CgPictureFieldKernels.precache();   // the canvas's collector names them; a run that skipped it waits here
                return;
            }
            int n = Math.min(BUILDS_PER_FRAME, QUEUE.size());
            batch = new Entry[n];
            for (int i = 0; i < n; i++) batch[i] = QUEUE.poll();
        }
        if (recording == null) recording = new CgRecording();
        CgRecording rec = recording;
        rec.reset();
        CgPictureFieldKernels.Source[] sources = new CgPictureFieldKernels.Source[batch.length];
        CgAlphaDistanceField.Size[] sizes = new CgAlphaDistanceField.Size[batch.length];
        CgGlyphPlacement[] places = new CgGlyphPlacement[batch.length];
        boolean[] failed = new boolean[batch.length];
        float[] ranges = new float[batch.length];
        int[] built = new int[batch.length];
        // An SVG is drawn first, into a texture of this recording, before the pass that reads it opens
        for (int i = 0; i < batch.length; i++) {
            Object of = batch[i].of.get();
            int texels = batch[i].wantedTexels;
            if (of instanceof Frame f) {
                sources[i] = f.source();
                if (sources[i] == null) continue;   // not decoded, or gone: asked again when drawn
            }
            CgPictureFieldKernels.Source src = of instanceof Frame ? sources[i]
                    : of instanceof Region r ? r.source()
                    : of instanceof CgPicture.Image im ? source(im)
                    : of instanceof SvgPicture svg ? drawn(rec, svg, texels) : null;
            if (src == null) {
                failed[i] = of != null;
                continue;
            }
            if (texels <= 0) texels = Math.min(MAX_TEXELS, Math.max(src.width(), src.height()));
            float range = batch[i].wantedRange;
            CgAlphaDistanceField.Size size = CgAlphaDistanceField.Size.of(src.width(), src.height(), texels, range);
            CgGlyphPlacement p = batch[i].place(size, range);
            if (p == null) continue;
            sources[i] = src;
            sizes[i] = size;
            ranges[i] = range;
            built[i] = texels;
            places[i] = p;
        }
        // Every cell placed before the page is imported: a placement that grows the atlas replaces its texture
        ShadowCell[] shadows = takeShadows();
        CgGlyphPlacement[] cells = new CgGlyphPlacement[shadows.length];
        for (int i = 0; i < shadows.length; i++) {
            CgPictureField f = shadows[i].field;
            if (CgGlyphAtlas.texture(f.placement().atlasId()) == null) continue;   // the field's page is gone
            int margin = shadows[i].key.margin(f.pad());
            cells[i] = placeIn(shadows[i].atlasKey(), f.width() + 2 * margin, f.height() + 2 * margin,
                    f.placement().pxRange());
        }
        CgGraphTexture page = null;
        for (CgGlyphPlacement p : places) if (page == null && p != null) page = page(p);
        for (CgGlyphPlacement p : cells) if (page == null && p != null) page = page(p);
        CgComputePass run = rec.compute("crystalgraphics.pictureFields");
        int records = 0;
        for (int i = 0; i < batch.length; i++) {
            if (sources[i] == null) continue;
            CgPictureFieldKernels.record(run, sources[i], sizes[i], ranges[i], page, places[i].atlasPageIndex(),
                    places[i].atlasLeft(), places[i].atlasTop());
            records++;
        }
        run.end();
        CgPictureShadow[] made = new CgPictureShadow[shadows.length];
        for (int i = 0; i < shadows.length; i++) {
            if (cells[i] == null) continue;
            ShadowCell c = shadows[i];
            int margin = c.key.margin(c.field.pad());
            CgPictureFieldKernels.recordShadow(rec, page, c.field, c.key.decoded(), margin, cells[i]);
            made[i] = new CgPictureShadow(cells[i], margin);
            records++;
        }
        if (records > 0) CgRenderer.executeNow(rec);
        synchronized (CgPictureFields.class) {
            for (int i = 0; i < batch.length; i++) batch[i].landed(sizes[i], places[i], built[i], ranges[i], failed[i]);
            for (int i = 0; i < shadows.length; i++) {
                if (made[i] == null) SHADOW_QUEUE.add(shadows[i]);   // no room or no page yet: tried again next frame
                else {
                    shadows[i].built = made[i];   // a rebuild keeps drawing the last until this lands
                    shadows[i].queued = false;
                }
            }
        }
    }

    /**
     * The texels a picture drawn {@code size} pixels on its long side takes: rounded up to a step of a half octave
     * (16, 23, 32, 45, 64, 91, 128 ...), so a picture zooming builds a few fields, not one a frame; 0 for none given.
     */
    static int texels(int size) {
        if (size <= 0) return 0;
        if (size >= MAX_TEXELS) return MAX_TEXELS;
        double step = Math.max(0, Math.ceil(2 * Math.log((double) size / MIN_TEXELS) / Math.log(2) - 1e-9));
        return Math.min(MAX_TEXELS, (int) Math.round(MIN_TEXELS * Math.pow(2, step / 2)));
    }

    /**
     * The range a field takes for an effect reaching {@code reach} pixels past the picture: twice that and two pixels
     * of antialiasing, rounded up to a step of a half octave from {@link #RANGE} (48, 68, 96, 136 ...), at most
     * {@link #MAX_RANGE}.
     */
    static float range(int reach) {
        float want = 2f * (Math.max(0, reach) + 2);
        if (want <= RANGE) return RANGE;
        double step = Math.ceil(2 * Math.log(want / RANGE) / Math.log(2) - 1e-9);
        return (float) Math.min(MAX_RANGE, Math.round(RANGE * Math.pow(2, step / 2)));
    }

    /** The atlas's pages as this recording's texture, as they are once every placement is made. */
    private static CgGraphTexture page(CgGlyphPlacement p) {
        return CgGraphTexture.imported("pictureFields", CgTextures.target("pictureFields", CgGlyphAtlas.texture(p.atlasId()), null));
    }

    /** Queues every built shadow cell of {@code field} to be built again in place: its silhouette changed. Lock held. */
    private static void rebuildShadows(CgPictureField field) {
        Map<ShadowKey, ShadowCell> cells = SHADOWS.get(field);
        if (cells == null) return;
        for (ShadowCell c : cells.values()) {
            if (c.built != null && !c.queued) {
                c.queued = true;
                SHADOW_QUEUE.add(c);
            }
        }
    }

    /** The queued shadow cells, at most {@link #BUILDS_PER_FRAME}, of fields still in the atlas. */
    private static synchronized ShadowCell[] takeShadows() {
        int n = Math.min(BUILDS_PER_FRAME, SHADOW_QUEUE.size());
        ShadowCell[] out = new ShadowCell[n];
        for (int i = 0; i < n; i++) out[i] = SHADOW_QUEUE.poll();
        return out;
    }

    /** A shadow cell's shape, quantised: spread and an inset's cut in eighths of a texel, sigma and its offset in quarters. */
    private record ShadowKey(boolean inset, int spread, int sigma, int offsetX, int offsetY, int clip,
                             boolean knockout) {

        CgPictureFieldKernels.Shadow decoded() {
            return new CgPictureFieldKernels.Shadow(inset, spread / 8f, sigma / 4f, offsetX / 4f, offsetY / 4f, clip / 8f,
                    knockout);
        }

        /** Texels past the field's rect an outer blur needs where its padding is too narrow: three sigma and the spread. */
        int margin(int pad) {
            return inset ? 0 : Math.max(0, (int) Math.ceil(3f * sigma / 4f + spread / 8f) + 1 - pad);
        }
    }

    /** One shadow cell: what it is of, its shape, and once built, where. */
    private static final class ShadowCell {
        final CgPictureField field;
        final ShadowKey key;
        final String name = "picture-shadow:" + serial++;
        @Nullable CgPictureShadow built;
        boolean queued;

        ShadowCell(CgPictureField field, ShadowKey key) {
            this.field = field;
            this.key = key;
        }

        CgGlyphKey atlasKey() {
            int m = key.margin(field.pad());
            return new CgGlyphKey(new CgFontKey(name, CgFontStyle.REGULAR,
                    (field.width() + 2 * m) * 4096 + field.height() + 2 * m), 0, true);
        }
    }

    /** {@code image}'s region in its texture, and the picture over white where it is a matted pair. */
    @Nullable
    private static CgPictureFieldKernels.Source source(CgPicture.Image image) {
        CgTexture t = image.texture;
        if (t == null) return null;
        CgPictureFieldKernels.Source src = CgPictureFieldKernels.Source.region(t, t.getWidth(), t.getHeight(), image.u0,
                image.v0, image.u1, image.v1);
        return src != null && image.white != null ? src.matted(image.white) : src;
    }

    /** {@code svg} drawn into a texture of {@code rec}, its long side {@link #SVG_SAMPLES} pixels a field texel. */
    private static CgPictureFieldKernels.Source drawn(CgRecording rec, SvgPicture svg, int texels) {
        float fit = (texels > 0 ? texels : 96) * SVG_SAMPLES / Math.max(svg.width(), svg.height());
        int w = Math.max(1, Math.round(svg.width() * fit)), h = Math.max(1, Math.round(svg.height() * fit));
        CgGraphTexture target = CgGraphTexture.transientTexture("pictureFields.svg",
                CgTextureDesc.of(w, h, CgFormat.RGBA8_UNORM));
        if (svgCanvas == null) svgCanvas = new CgCanvas();
        svgCanvas.begin(rec, target, CgLoad.CLEAR, CgCamera.screen(w, h), 1f);
        // Scaled here, as canvas.svg never scales an unsized file
        svgCanvas.scale(w / svg.width(), h / svg.height());
        svgCanvas.svg(svg, 0f, 0f, svg.width(), svg.height());
        svgCanvas.end();
        // A canvas leaves its top row last, as GL does (CgKeptLayer's pictures)
        return CgPictureFieldKernels.Source.of(target, 0, h - 1, 1, -1, w, h);
    }

    /** Drops every field and the atlas: at the engine's teardown, beside the font registry's. */
    public static synchronized void releaseAll() {
        BY_IDENTITY.clear();
        BY_REGION.clear();
        BY_IMAGE.clear();
        QUEUE.clear();
        SHADOWS.clear();
        SHADOW_QUEUE.clear();
        recording = null;
        svgCanvas = null;
        if (atlas != null) {
            atlas.delete();
            atlas = null;
        }
    }

    /** A region of a texture, in its pixels from row 0; zero width or height for all of it. */
    private record Region(CgTexture texture, int x, int y, int w, int h) {

        /** The region clipped to the texture; null for a missing texture or one wholly outside it. */
        @Nullable
        CgPictureFieldKernels.Source source() {
            if (texture instanceof CgTexture2D t && t.isMissing()) return null;
            int tw = texture.getWidth(), th = texture.getHeight();
            boolean whole = w <= 0 || h <= 0;
            int x0 = whole ? 0 : Math.max(0, x), y0 = whole ? 0 : Math.max(0, y);
            int x1 = whole ? tw : Math.min(tw, x + w), y1 = whole ? th : Math.min(th, y + h);
            if (x1 <= x0 || y1 <= y0) return null;
            CgPictureFieldKernels.Source src = CgPictureFieldKernels.Source.of(texture, x0, y0, 1, 1, x1 - x0, y1 - y0);
            return texture.sampler().filter() == CgSampler.Filter.NEAREST ? src.nearest() : src;
        }

        @Override
        public String toString() {
            return texture + (w > 0 && h > 0 ? " at " + x + "," + y + " " + w + "x" + h : "");
        }
    }

    private record ImageRegion(int x, int y, int w, int h, boolean smooth) {
    }

    /** One handle's fields over one region: an entry a frame, or one for a streamed animation. Lock held. */
    private static final class ImageFields {
        final ImageRegion region;
        final int fileWidth, fileHeight;
        int version = -1;
        boolean streamed;
        /** What the entries are of, held here while the entries hold it weakly. */
        Frame[] frames;
        Entry[] entries;
        /** The size and reach every frame has been asked at. */
        int texels;
        float range;
        /** The entry last answered, drawn while the one showing is built. */
        @Nullable Entry last;

        ImageFields(ImageRegion region, int fileWidth, int fileHeight) {
            this.region = region;
            this.fileWidth = fileWidth;
            this.fileHeight = fileHeight;
        }

        void reset(CgImage at) {
            version = at.version();
            streamed = at.stream() != null;
            int count = streamed ? 1 : Math.max(1, at.count());
            frames = new Frame[count];
            entries = new Entry[count];
            WeakReference<CgImage> image = new WeakReference<>(at);
            for (int i = 0; i < count; i++) {
                frames[i] = new Frame(image, region, fileWidth, fileHeight, streamed ? -1 : i);
                entries[i] = new Entry(new WeakReference<>(frames[i]), at.name() + " frame " + i);
            }
            texels = 0;
            range = 0;
            last = null;
        }
    }

    /** A frame's pixels in its picture's texture array; {@code layer} -1 for whatever a streamed one shows. */
    private record Frame(WeakReference<CgImage> image, ImageRegion region, int fileWidth, int fileHeight, int layer) {

        @Nullable
        CgPictureFieldKernels.Source source() {
            CgImage at = image.get();
            if (at == null) return null;
            CgImageTexture kept = CgImageTexture.of(at);
            CgTexture texture = kept.texture();
            if (texture == null) return null;
            int shown = layer >= 0 ? layer : kept.layer();
            float sx = (float) at.decodedWidth() / Math.max(1, fileWidth);
            float sy = (float) at.decodedHeight() / Math.max(1, fileHeight);
            boolean whole = region.w <= 0 || region.h <= 0;
            int x0 = whole ? 0 : Math.max(0, Math.round(region.x * sx));
            int y0 = whole ? 0 : Math.max(0, Math.round(region.y * sy));
            int x1 = whole ? at.decodedWidth() : Math.min(at.decodedWidth(), Math.round((region.x + region.w) * sx));
            int y1 = whole ? at.decodedHeight() : Math.min(at.decodedHeight(), Math.round((region.y + region.h) * sy));
            if (x1 <= x0 || y1 <= y0 || shown >= ((CgTexture2DArray) texture).getDepth()) return null;
            CgPictureFieldKernels.Source src = CgPictureFieldKernels.Source.of(texture, x0, y0, 1, 1, x1 - x0, y1 - y0)
                    .layer(shown);
            return region.smooth ? src : src.nearest();
        }
    }

    /** One picture's field: queued when asked for at a new version, placed and built at the frame's end. */
    private static final class Entry {
        /** What it is of: the map's key, held weakly here too. */
        final WeakReference<Object> of;
        final String what;
        final String name = "picture:" + serial++;
        @Nullable CgPictureField field;
        /** Its cell's key in the atlas, once placed. */
        @Nullable CgGlyphKey key;
        long builtVersion = Long.MIN_VALUE, wantedVersion = Long.MIN_VALUE;
        /** The texels its field is wanted at, the largest asked for (0: its own size), and those it was built at. */
        int wantedTexels, builtTexels;
        /** The range wanted, the largest asked for, and the one it was built at. */
        float wantedRange = RANGE, builtRange;
        boolean queued, failed;

        Entry(WeakReference<Object> of, String what) {
            this.of = of;
            this.what = what;
        }

        /**
         * Asked for at {@code version}, {@code texels} and {@code range}: queued if that is not what was built, or
         * larger. The class's lock is held.
         */
        @Nullable
        CgPictureField wanted(long version, int texels, float range) {
            if (failed) return null;
            wantedVersion = version;
            wantedTexels = Math.max(wantedTexels, texels);
            wantedRange = Math.max(wantedRange, range);
            // The lookup also marks the cell as drawn, so the atlas evicts what is not
            if (field != null && (CgGlyphAtlas.texture(field.placement().atlasId()) == null
                    || atlas().get(key, CgFrameClock.frameIndex()) == null)) field = null;
            if (!queued && (field == null || builtVersion != version || builtTexels < wantedTexels
                    || builtRange < wantedRange)) {
                queued = true;
                QUEUE.add(this);
            }
            return field;
        }

        boolean building() {
            return !failed && field == null;
        }

        /** Its cell, placed at the size its field takes; null if the atlas has no room. Render thread. */
        @Nullable
        CgGlyphPlacement place(CgAlphaDistanceField.Size size, float range) {
            key = new CgGlyphKey(new CgFontKey(name, CgFontStyle.REGULAR, size.width() * 4096 + size.height()),
                    0, true);
            CgGlyphPlacement p = placeIn(key, size.width(), size.height(), range);
            if (p == null) LOGGER.log(Level.WARNING, "a picture's silhouette draws nothing: the picture atlas is full");
            return p;
        }

        /** Its build executed, or skipped (no placement), or failed (no picture). The class's lock is held. */
        void landed(@Nullable CgAlphaDistanceField.Size size, @Nullable CgGlyphPlacement p, int texels, float range,
                    boolean noPicture) {
            queued = false;
            if (noPicture) {
                failed = true;
                LOGGER.log(Level.WARNING, "a picture's silhouette draws nothing: " + what + " did not load");
                return;
            }
            if (size == null || p == null) return;
            builtVersion = wantedVersion;
            builtTexels = texels;
            builtRange = range;
            if (field == null || field.placement() != p) field = new CgPictureField(p, size.pad(), size.width(), size.height());
            else rebuildShadows(field);   // the same cell drawn again: its blurs follow, the last of each drawn meanwhile
        }
    }

    /** {@code key}'s cell, placed now if the atlas has none, for a kernel to fill. */
    @Nullable
    private static synchronized CgGlyphPlacement placeIn(CgGlyphKey key, int w, int h, float range) {
        long frame = CgFrameClock.frameIndex();
        CgGlyphAtlas a = atlas();
        CgGlyphPlacement p = a.get(key, frame);
        if (p != null) return p;
        // Plane bounds are the field's own texels, top down: the picture is the field less its padding
        return a.allocateMsdf(key, null, w, h, 0f, 0f, 0f, h, w, 0f, w, h, range, frame);
    }

    private static synchronized CgGlyphAtlas atlas() {
        if (atlas == null) {
            atlas = CgGlyphAtlas.createForRegistry(1024, 1024, CgGlyphAtlas.Type.MTSDF, 2, CgGlyphAtlas.DEFAULT_MAX_PAGES);
        }
        return atlas;
    }
}
