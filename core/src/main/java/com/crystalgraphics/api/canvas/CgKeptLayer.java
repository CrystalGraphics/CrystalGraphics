package com.crystalgraphics.api.canvas;

import java.util.Arrays;

import javax.annotation.Nullable;

import org.joml.Matrix3f;

import com.crystalgraphics.render.graph.CgExecutor;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgRecording;

/**
 * A picture kept across frames: what is drawn in its walk lands in a texture of its own, and a frame that does not
 * change it composites the picture and records nothing for it. A window, a panel, a minimised window's preview. DWM's
 * redirection surface, ported from CrystalGUI's {@code Surface}.
 *
 * <pre>{@code
 * static final CgKeptLayer WINDOW = new CgKeptLayer().reserve(1280, 800);    // once, kept: it owns its texture
 *
 * try (CgKeptLayer.Walk walk = canvas.kept(WINDOW, x, y, w, h, revision)) {  // composited when it closes
 *     if (walk.draws()) {                    // false: its picture stands and nothing is recorded for it
 *         ... draw the window's contents ...
 *         walk.damage(cx, cy, 2, 18);        // only what changed; damage nothing for the whole picture
 *     }
 * }
 * canvas.thumbnail(WINDOW, tx, ty, 160, 100);   // its picture elsewhere, filtered down
 * }</pre>
 *
 * <ul>
 *   <li><b>Held</b> while the revision you pass and the size in device pixels stay as the last walk drew them. A move by
 *       translation is held: the picture lands at the new place, on whole device pixels.</li>
 *   <li><b>Drawn whole</b> the first time, after a resize and after {@link #invalidate}; otherwise only what the walk
 *       damages executes. Draw everything the picture holds on every walk that draws: the damage only limits where
 *       it lands.</li>
 *   <li>Glass inside a walk filters what this layer's picture holds under it, never what is behind the layer. Damage
 *       that reaches what a pane reads grows over all of it, so the pane and what is behind it are drawn again together.
 *       Where the picture holds nothing a pane is its {@code CgBackdropFilter.fallback}, or see-through
 *       ({@link #seeThrough}).</li>
 *   <li>A canvas frees a layer nobody asked for in 300 frames, unless {@link #keep}; the next ask draws it whole.
 *       {@link #delete} at a context's teardown.</li>
 *   <li>One canvas walks it at a time. Another may composite it meanwhile, on any thread: it draws the last finished
 *       picture.</li>
 *   <li><b>Only complete pictures are shown.</b> A walk draws into a pending texture; one whose text has a glyph or
 *       shadow missing ({@code CgCanvas#incompleteDraws}) leaves the shown picture standing. After
 *       {@value CgPictureHold#DEADLINE} such walks in a row the pending picture is shown anyway ({@link CgPictureHold}).
 *       A walk whose text drew below its tier at all ({@code CgCanvas#degradedDraws}) walks again next frame.</li>
 *   <li>Walked with a placement, it is a plane seen in perspective, drawn flat: turning the plane leaves its picture as
 *       it is, until another part of it shows or it needs another resolution.</li>
 *   <li>It is a {@link CgPicture}: its last finished picture, whatever size it is asked at; {@link #version} moves with
 *       each walk that draws.</li>
 *   <li>A {@link CgPicture} drawn in a walk is followed: while held, the layer keeps it shown, and when its version moves
 *       (a glinted icon, an animated entity) the layer walks again, damaged only where that picture lies.</li>
 * </ul>
 */
public final class CgKeptLayer implements CgPicture {

    /**
     * A piece of drawing kept in a layer, told when a walk no longer reaches it, so it can damage where it was.
     * {@link Placement} is the one most callers want.
     */
    public interface Tenant {
        /** The walk at {@code frame} did not reach {@code part}: damage its old place in {@code layer}, if it was there. */
        void vacate(CgKeptLayer layer, int part, long frame);
    }

    /**
     * Something drawn into a kept layer that repaints where it was once it moves or is no longer drawn there, so no
     * ghost of it stays: a sprite, a caret, a panel within the window. One per piece, kept across frames.
     *
     * <pre>{@code
     * static final CgKeptLayer.Placement CARET = new CgKeptLayer.Placement();
     * if (walk.draws()) {
     *     CARET.place(walk, cx, cy, 2, 18);     // where it is now; its last place is damaged too
     *     canvas.fill(cx, cy, 2, 18, caret);
     * }
     * }</pre>
     */
    public static final class Placement implements Tenant {
        @Nullable private CgKeptLayer in;
        private float x0, y0, x1, y1;
        private long frame;

        /** Places it in {@code walk}'s layer over a rect in the canvas's units now: that place and its last are damaged. */
        public void place(Walk walk, float x, float y, float w, float h) {
            place(walk, x, y, w, h, true);
        }

        /**
         * As {@link #place(Walk, float, float, float, float)}; with {@code changed} false, a piece drawn as last walk
         * (a kept chunk replayed) and where it was damages nothing, and is only kept from vacating.
         *
         * <pre>{@code
         * PANEL.place(walk, x, y, w, h, !canvas.replay(panelChunk));
         * }</pre>
         */
        public void place(Walk walk, float x, float y, float w, float h, boolean changed) {
            if (!walk.draws) return;
            float[] r = walk.canvas.keptLayers.rect(walk, x, y, w, h);
            CgKeptLayer layer = walk.layer();
            if (!changed && in == layer && x0 == r[0] && y0 == r[1] && x1 == r[2] && y1 == r[3]) {
                frame = layer.walkFrame;
                layer.visit(this, 0);
                return;
            }
            place(layer, r[0], r[1], r[2], r[3], layer.walkFrame);
        }

        /** As {@link #place(Walk, float, float, float, float)}, in {@code parent}'s texels, top-down. */
        void place(CgKeptLayer parent, float x0, float y0, float x1, float y1, long frame) {
            parent.damage(x0, y0, x1, y1);
            if (in == parent) parent.damage(this.x0, this.y0, this.x1, this.y1);
            in = parent;
            this.x0 = x0;
            this.y0 = y0;
            this.x1 = x1;
            this.y1 = y1;
            this.frame = frame;
            parent.visit(this, 0);
        }

        @Override
        public void vacate(CgKeptLayer layer, int part, long frame) {
            if (in != layer || this.frame == frame) return;
            layer.damage(x0, y0, x1, y1);
            in = null;
        }
    }

    /**
     * A walk of a kept layer, opened by {@code canvas.kept(...)} and composited when it closes. Reused: one per layer.
     */
    public final class Walk implements AutoCloseable {
        CgCanvas canvas;
        boolean draws, live;
        /** Where its picture lands, in the device pixels of the node it was opened under; its size is the layer's. */
        int x0, y0;
        float opacity = 1f;
        long revision;
        /** A plane's: its picture's texels a unit, and where the plane shows on the device. 0 for one composited flat. */
        float density;
        final Matrix3f toDevice = new Matrix3f();
        /** The canvas's degraded, incomplete and material draws as the walk opened: more at its close and it walks
         * again, or has holes. */
        long degradedAtOpen, incompleteAtOpen, liveAtOpen, playbackAtOpen;
        int epochAtOpen;

        /** Where its picture's top-left lands, in the device pixels of the node it was opened under. */
        public int x() {
            return x0;
        }

        /** @see #x() */
        public int y() {
            return y0;
        }

        /** Whether this walk draws: false when the picture is held, and whatever is drawn is not recorded. */
        public boolean draws() {
            return draws;
        }

        /** Marks a rect in the canvas's units now as changed: only damaged rects execute on a walk that is not whole. */
        public Walk damage(float x, float y, float w, float h) {
            if (!draws) return this;
            float[] r = canvas.keptLayers.rect(this, x, y, w, h);
            CgKeptLayer.this.damage(r[0], r[1], r[2], r[3]);
            return this;
        }

        /** The picture composited at {@code opacity}: a window's fade, which keeps the picture. */
        public Walk opacity(float opacity) {
            this.opacity = Math.max(0f, Math.min(1f, opacity));
            return this;
        }

        /** The layer it walks. */
        public CgKeptLayer layer() {
            return CgKeptLayer.this;
        }

        @Override
        public void close() {
            if (live) canvas.keptLayers.close(this);
        }
    }

    final Walk walk = new Walk();

    // Owner's promises
    int reserveWidth, reserveHeight;
    boolean keep;
    boolean seeThrough;

    /** A finished picture: what any canvas composites, while the next is drawn into the same texture. */
    record Shown(CgGraphTexture texture, int width, int height, CgPicture.Image image) {
        /** The picture in the texture's top-left corner, row 0 the bottom. */
        static Shown of(CgGraphTexture texture, int width, int height) {
            float tw = texture.getWidth(), th = texture.getHeight();
            return new Shown(texture, width, height, CgPicture.Image.of(texture, 0f, 1f, width / tw, 1f - height / th));
        }
    }

    // The shown picture's texture, the pending one walks draw into, what it holds, and the last picture shown
    @Nullable CgGraphTexture texture;
    @Nullable CgGraphTexture pending;
    /** Whether a walk's picture replaces the shown one. */
    final CgPictureHold hold = new CgPictureHold("kept");
    long revision = NONE;
    @Nullable volatile Shown shown;
    long lastFrame;
    /** The canvas that frees it when idle. */
    @Nullable CgCanvas sweeper;
    static final long NONE = Long.MIN_VALUE;
    /** A plane's last walk: its picture's corner in texels and its texels a unit, 0 when it was flat. */
    int walkedX, walkedY;
    float walkedDensity;
    /** The same of the picture shown. */
    int shownX, shownY;
    float shownDensity;

    // The walk's damage in texels, top-down, and its tenants
    long walkFrame;
    /** The playback epoch an animated picture in its last walk was drawn at; -1 with none. */
    int playbackEpoch = -1;
    boolean full;
    float damageX0, damageY0, damageX1, damageY1;
    private Tenant[] visited = new Tenant[16], held = new Tenant[16];
    private int[] visitedParts = new int[16], heldParts = new int[16];
    private int visitedCount, heldCount;
    // The pictures a walk drew, and those the last drawn walk drew: each with its version, device size and texel rect
    private CgPicture[] walkPictures = new CgPicture[4], heldPictures = new CgPicture[4];
    private long[] walkVersions = new long[4], heldVersions = new long[4];
    private float[] walkRects = new float[28], heldRects = new float[28];
    private int walkPictureCount, heldPictureCount;
    /** The panes of glass this walk drew, {@link #GLASS_INTS} each: what one reads, and the passes that read it. */
    private int[] glass = new int[4 * GLASS_INTS];
    private int glassCount;
    /** A pane's texels read, x0, y0, x1, y1 top-down; its first pass, and one past its last. */
    static final int GLASS_INTS = 6;
    /** Where it lands in a kept layer it is composited into. */
    final Placement placement = new Placement();

    // The thumbnail
    @Nullable CgGraphTexture thumbnail;
    int thumbnailWidth, thumbnailHeight;
    long drawCount, thumbnailDrawn = -1L, thumbnailAt;
    /** The part of the picture the thumbnail was filtered from. */
    float thumbnailX, thumbnailY, thumbnailW, thumbnailH;
    boolean thumbnailStale;

    /**
     * The largest size in device pixels it will need, or 0 for no promise: a texture is made that large at once, so
     * growing toward it never remakes it mid-animation.
     */
    public CgKeptLayer reserve(int width, int height) {
        reserveWidth = Math.max(0, width);
        reserveHeight = Math.max(0, height);
        return this;
    }

    /** Whether to keep its picture while nobody draws it: a minimised window whose preview still shows. */
    public CgKeptLayer keep(boolean keep) {
        this.keep = keep;
        return this;
    }

    /**
     * Whether glass over nothing in the picture stays see-through, for a layer always shown over a background of its
     * own: a window's contents, over the window's. Otherwise it is the filter's {@code fallback} there.
     *
     * <pre>{@code
     * static final CgKeptLayer CONTENTS = new CgKeptLayer().seeThrough(true);
     * canvas.box(x, y, w, h).fill(0xFF202226).draw();                          // what shows through its glass
     * try (CgKeptLayer.Walk walk = canvas.kept(CONTENTS, x, y, w, h, revision)) { ... }
     * }</pre>
     */
    public CgKeptLayer seeThrough(boolean seeThrough) {
        if (this.seeThrough != seeThrough) invalidate();
        this.seeThrough = seeThrough;
        return this;
    }

    /** Forgets what it holds: the next walk draws it whole. Its last picture is composited until then. */
    public void invalidate() {
        revision = NONE;
    }

    /** Whether it holds a picture: a walk finished, and it was not freed since. */
    public boolean hasPicture() {
        return shown != null;
    }

    /**
     * Its texture, the picture in its top-left corner ({@link #pictureWidth} x {@link #pictureHeight}, row 0 the
     * bottom), premultiplied RGBA16F; null when it holds none. For a material of your own that samples the picture.
     */
    @Nullable
    public CgGraphTexture texture() {
        Shown s = shown;
        return s == null ? null : s.texture;
    }

    /** Its picture's size in device pixels, as last drawn; 0 when it holds none. */
    public int pictureWidth() {
        Shown s = shown;
        return s == null ? 0 : s.width;
    }

    /** @see #pictureWidth */
    public int pictureHeight() {
        Shown s = shown;
        return s == null ? 0 : s.height;
    }

    /** Its last finished picture, at its own size whatever is asked; null when it holds none. */
    @Override
    @Nullable
    public CgPicture.Image image(int deviceWidth, int deviceHeight, float scale) {
        Shown s = shown;
        return s == null ? null : s.image();
    }

    /** Moves with each walk that draws. */
    @Override
    public long version() {
        return drawCount;
    }

    /** Whether its kept thumbnail trails the picture: draw it again soon. */
    public boolean thumbnailStale() {
        return thumbnailStale;
    }

    /** Frees its textures with no frame to record a release into: a context's teardown. */
    public void delete() {
        if (texture != null) CgExecutor.freeStorage(texture);
        if (pending != null) CgExecutor.freeStorage(pending);
        if (thumbnail != null) CgExecutor.freeStorage(thumbnail);
        texture = pending = thumbnail = null;
        hold.reset();
        shown = null;
        revision = NONE;
        thumbnailDrawn = -1L;
    }

    /** Whether the last walk drew it at {@code revision} and this size, so it may be composited as it is. */
    boolean holds(long revision, int width, int height) {
        Shown s = shown;
        return s != null && s.texture == texture && this.revision == revision && s.width == width && s.height == height;
    }

    /** Starts a walk at {@code frame}, damaged everywhere with {@code full}. */
    void beginWalk(long frame, boolean full) {
        walkFrame = frame;
        this.full = full;
        damageX0 = damageY0 = Float.MAX_VALUE;
        damageX1 = damageY1 = -Float.MAX_VALUE;
        visitedCount = 0;
        walkPictureCount = 0;
        glassCount = 0;
    }

    /**
     * Records that this walk drew glass reading texels {@code (x0, y0)-(x1, y1)}, top-down. Passes {@code from} to
     * {@code to - 1} of the recording are made for this layer's own draws of it alone, none where they are equal.
     */
    void glass(int x0, int y0, int x1, int y1, int from, int to) {
        if ((glassCount + 1) * GLASS_INTS > glass.length) glass = Arrays.copyOf(glass, glass.length * 2);
        int k = glassCount++ * GLASS_INTS;
        glass[k] = x0;
        glass[k + 1] = y0;
        glass[k + 2] = x1;
        glass[k + 3] = y1;
        glass[k + 4] = from;
        glass[k + 5] = to;
    }

    /**
     * Grows {@code damage} (texels x0, y0, x1, y1, top-down) over what each pane this walk drew reads, where they touch,
     * and has {@code recording} skip the passes of those they do not. Outside the damage a picture holds its last
     * finished contents, the glass and what is over it included, which a pane must not read.
     */
    void damageGlass(int[] damage, CgRecording recording) {
        growOverGlass(damage, glass, glassCount);
        for (int i = 0; i < glassCount; i++) {
            int k = i * GLASS_INTS;
            if (!touches(damage, glass, k)) recording.skipUndamaged(glass[k + 4], glass[k + 5]);
        }
    }

    /**
     * Chromium's rule for a backdrop filter that moves pixels ({@code cc::DamageTracker}): damage it reads from takes
     * all it reads. Repeated until nothing grows, since the growth over one pane can reach another.
     */
    static void growOverGlass(int[] damage, int[] glass, int count) {
        for (boolean grew = true; grew; ) {
            grew = false;
            for (int i = 0; i < count; i++) {
                int k = i * GLASS_INTS;
                if (!touches(damage, glass, k) || glass[k] >= damage[0] && glass[k + 1] >= damage[1]
                        && glass[k + 2] <= damage[2] && glass[k + 3] <= damage[3]) {
                    continue;
                }
                damage[0] = Math.min(damage[0], glass[k]);
                damage[1] = Math.min(damage[1], glass[k + 1]);
                damage[2] = Math.max(damage[2], glass[k + 2]);
                damage[3] = Math.max(damage[3], glass[k + 3]);
                grew = true;
            }
        }
    }

    private static boolean touches(int[] damage, int[] glass, int k) {
        return damage[2] > damage[0] && damage[3] > damage[1] && glass[k] < damage[2] && glass[k + 2] > damage[0]
                && glass[k + 1] < damage[3] && glass[k + 3] > damage[1];
    }

    /**
     * Whether a picture the last drawn walk holds moved since: each is shown again at the size it was drawn (so it stays
     * alive and an animated one keeps drawing), and the rects of those that moved are kept for {@link #damageMoved}.
     */
    boolean picturesMoved() {
        boolean moved = false;
        for (int i = 0; i < heldPictureCount; i++) {
            CgPicture p = heldPictures[i];
            float[] r = heldRects;
            int k = i * 7;
            p.image((int) r[k + 4], (int) r[k + 5], r[k + 6]);
            if (p.version() != heldVersions[i]) moved = true;
        }
        return moved;
    }

    /** Damages, in this walk, where each held picture whose version moved lies. */
    void damageMoved() {
        for (int i = 0; i < heldPictureCount; i++) {
            if (heldPictures[i].version() == heldVersions[i]) continue;
            int k = i * 7;
            damage(heldRects[k], heldRects[k + 1], heldRects[k + 2], heldRects[k + 3]);
        }
    }

    /**
     * Records that this walk drew {@code picture} at {@code version}, over texels {@code (x0, y0)-(x1, y1)} top-down, asked
     * for at {@code deviceWidth} x {@code deviceHeight} and {@code scale}.
     */
    void pictured(CgPicture picture, long version, float x0, float y0, float x1, float y1, int deviceWidth,
                  int deviceHeight, float scale) {
        int n = walkPictureCount;
        if (n == walkPictures.length) {
            walkPictures = Arrays.copyOf(walkPictures, n * 2);
            walkVersions = Arrays.copyOf(walkVersions, n * 2);
            walkRects = Arrays.copyOf(walkRects, n * 14);
        }
        walkPictures[n] = picture;
        walkVersions[n] = version;
        int k = n * 7;
        walkRects[k] = x0;
        walkRects[k + 1] = y0;
        walkRects[k + 2] = x1;
        walkRects[k + 3] = y1;
        walkRects[k + 4] = deviceWidth;
        walkRects[k + 5] = deviceHeight;
        walkRects[k + 6] = scale;
        walkPictureCount = n + 1;
    }

    /** Marks texels {@code (x0, y0)-(x1, y1)}, top-down, as drawn again this walk. */
    void damage(float x0, float y0, float x1, float y1) {
        if (x1 <= x0 || y1 <= y0) return;
        damageX0 = Math.min(damageX0, x0);
        damageY0 = Math.min(damageY0, y0);
        damageX1 = Math.max(damageX1, x1);
        damageY1 = Math.max(damageY1, y1);
    }

    /** Whether this walk damaged anything. */
    boolean damaged() {
        return damageX1 > damageX0 && damageY1 > damageY0;
    }

    /** Records that this walk reached {@code tenant}'s {@code part}. */
    void visit(Tenant tenant, int part) {
        if (visitedCount == visited.length) {
            visited = Arrays.copyOf(visited, visitedCount * 2);
            visitedParts = Arrays.copyOf(visitedParts, visitedCount * 2);
        }
        visited[visitedCount] = tenant;
        visitedParts[visitedCount++] = part;
    }

    /** Ends the walk: everything the last one reached and this one did not vacates. */
    void endWalk() {
        for (int i = 0; i < heldCount; i++) held[i].vacate(this, heldParts[i], walkFrame);
        Arrays.fill(held, 0, heldCount, null);
        Tenant[] tenants = held;
        int[] parts = heldParts;
        held = visited;
        heldParts = visitedParts;
        heldCount = visitedCount;
        visited = tenants;
        visitedParts = parts;
        visitedCount = 0;
        // The pictures this walk drew are the ones followed from here
        Arrays.fill(heldPictures, 0, heldPictureCount, null);
        CgPicture[] pictures = heldPictures;
        long[] versions = heldVersions;
        float[] rects = heldRects;
        heldPictures = walkPictures;
        heldVersions = walkVersions;
        heldRects = walkRects;
        heldPictureCount = walkPictureCount;
        walkPictures = pictures;
        walkVersions = versions;
        walkRects = rects;
        walkPictureCount = 0;
    }
}
