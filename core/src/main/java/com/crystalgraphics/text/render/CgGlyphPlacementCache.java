package com.crystalgraphics.text.render;

import lombok.Getter;
import lombok.experimental.Accessors;
import javax.annotation.Nullable;
import com.crystalgraphics.api.text.CgGlyphPicture;
import com.crystalgraphics.api.font.CgFontKey;
import com.crystalgraphics.api.font.CgGlyphPlacement;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.trace.CgChannels;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Global, bounded LRU cache of resolved glyph placements, keyed per <em>layout</em> (layout + mode +
 * font + colour + sub-pixel phase) rather than per glyph. Positions are relative to the layout's
 * origin, so a layout drawn anywhere at the same phase shares one entry: moving text does not miss. Used by {@link CgResolvedGlyphs#resolve} —
 * see that class's javadoc for the full rationale: why a cache is needed at all even with an
 * {@code O(1)} atlas lookup, and why this design (capacity, LRU structure, global scope)
 * replaces an earlier, undersized, non-scaling attempt at the same idea.
 *
 * <h3>Not instantiable — every member is static</h3>
 * <p>There is exactly one cache, shared by every {@link CgResolvedGlyphs} (and so every
 * {@code CgTextBatch}) instance in the process. This is deliberate, not an oversight: the
 * cache is keyed by {@link CgTextLayout} identity, which is a property of the layout itself,
 * not of which renderer happens to be drawing it — two renderers drawing the same cached
 * layout with the same parameters should both benefit from the same entry, and a single
 * shared pool uses far less memory than N renderers each keeping their own. This matches
 * {@code CgGlyphAtlas} (two atlases process-wide, one per texture format, every font sharing
 * them via the {@code CgFontRegistry} singleton) and {@code CgTextBatch.SHAPE_CACHE}'s own
 * global scope — every cache in this pipeline is global for the same reason.</p>
 */
public final class CgGlyphPlacementCache {

    /**
     * Entries are per-<em>layout</em>. A backstop: {@link #MAX_BYTES} is the bound, and short texts reach it only
     * past tens of thousands, so ten thousand world labels stay resolved rather than resolving again every frame.
     */
    static final int CAPACITY = 32_768;

    /**
     * Minimum frames between re-resolves of a <em>not-yet-converged</em> (non-distance-field)
     * entry, regardless of how many times the atlas changed in between.
     *
     * <p>This is a rate limiter, not a staleness policy — {@link Entry#matches} decides
     * <em>whether</em> an entry is stale from the atlas content generation; this only bounds
     * <em>how often</em> acting on that is allowed to cost a full re-resolve.
     *
     * <p>It exists because during warmup the async glyph drain commits new glyphs on nearly
     * every frame, so a purely generation-driven policy invalidates on nearly every frame, and
     * a large layout's re-resolve is 35-145 ms. Measured without this limiter: warmup collapsed
     * to 5-41 fps for ~11 s while steady state was perfect. The old fixed 300-frame timer this
     * replaced was accidentally providing exactly this rate limit — that was the one job it was
     * genuinely doing, and the reason removing it outright regressed warmup.
     *
     * <p>Deliberately far shorter than that old 300-frame timer. It can afford to be, because
     * unlike the timer it never applies once an entry converges to distance-field: a converged
     * layout is exempt entirely and re-resolves zero times, forever. So this only trades a
     * little warmup CPU for faster visual convergence (~1 s at 120 FPS instead of up to ~5 s),
     * and costs nothing in steady state.</p>
     */
    private static final long MIN_REFRESH_FRAMES_WHILE_UNCONVERGED = 120;

    /**
     * Wall-clock a frame may spend re-resolving SMALL unconverged entries as soon as the atlas
     * gains content, ahead of {@link #MIN_REFRESH_FRAMES_WHILE_UNCONVERGED}.
     *
     * <p><b>The frame limit charged every layout the same second.</b> It was measured against
     * large layouts, where a refresh is 100-128 ms for 1757 glyphs, and applied unchanged to a
     * ten-glyph label whose refresh costs microseconds. On a font switch that label resolves once
     * with most glyphs on the bitmap fallback, its fields land two frames later, and the cached
     * fallback was served for the remaining 118 -- a second of text with no outline, on a page doing
     * nothing else. Measured on the gallery's text lab: fields available on frame 2, outline on
     * screen at about frame 120 before this budget and within four to six frames after it.</p>
     *
     * <p>A TIME budget, checked before each refresh and charged after it, is the same shape the
     * glyph drain settled on for the same reason: counts bound how much, not how long. Many labels
     * converging together share it, so the warmup collapse the frame limit exists to prevent
     * cannot come back through a page of small layouts.</p>
     */
    private static final long REFRESH_NANOS_PER_FRAME = 2_000_000L;

    /**
     * Largest entry the refresh budget will admit. Above it a single refresh could overshoot the
     * budget by tens of milliseconds, so those keep the frame limit they were measured against.
     */
    private static final int MAX_BUDGETED_REFRESH_GLYPHS = 128;

    // Render-thread only, like every lookup against MAP.
    private static long refreshBudgetFrame = Long.MIN_VALUE;
    private static long refreshNanosThisFrame;

    /** Whether an unconverged entry of this size may refresh this frame rather than wait out the limit. */
    private static boolean refreshWithinBudget(int glyphCount, long frame) {
        if (glyphCount > MAX_BUDGETED_REFRESH_GLYPHS) return false;
        rollRefreshBudget(frame);
        return refreshNanosThisFrame < REFRESH_NANOS_PER_FRAME;
    }

    /**
     * Charges a refresh of a stale unconverged entry against this frame's budget. Call after the
     * refresh, so the next lookup in the same frame sees what it cost.
     */
    public static synchronized void chargeRefresh(long frame, long nanos) {
        rollRefreshBudget(frame);
        refreshNanosThisFrame += nanos;
    }

    private static void rollRefreshBudget(long frame) {
        if (frame != refreshBudgetFrame) {
            refreshBudgetFrame = frame;
            refreshNanosThisFrame = 0L;
        }
    }

    private static final Map<Key, Entry> MAP = new LinkedHashMap<>(1024, 0.75f, true) {
        protected boolean removeEldestEntry(Map.Entry<Key, Entry> eldest) {
            boolean evict = size() > CAPACITY;
            // Keep the byte total honest when the count budget is what does the evicting.
            // removeEldestEntry is the only eviction path that does not run through
            // trimToByteBudget, so without this the running total drifts upward forever
            // and eventually every put() would trigger a pointless trim sweep.
            if (evict) cachedBytes -= eldest.getValue().estimatedBytes();
            return evict;
        }
    };

    private CgGlyphPlacementCache() {
    }

    /**
     * A lookup key for one draw. {@link #get} and {@link #put} take the same instance, and {@code put} keeps a
     * copy, so a caller may overwrite its key and use it again.
     */
    public static Key key(CgTextLayout layout, boolean wantMsdf, CgFontKey fontKey, int rgba, int posePhase) {
        return new Key(layout, wantMsdf, fontKey, rgba, posePhase);
    }

    /**
     * @return the cached entry if present and not stale for {@code effectiveTargetPx} and the
     *         current atlas generations (see {@link Entry#matches}), else {@code null}
     */
    public static synchronized Entry get(Key key, float effectiveTargetPx, float pixelsPerUnit, long contentGeneration, long evictionGeneration, long frame) {
        Entry entry = MAP.get(key);
        if (entry == null) {
            CgTrace.add(CgChannels.TEXT, "placementCache.miss.absent", 1);
            return null;
        }
        if (entry.matches(effectiveTargetPx, pixelsPerUnit, contentGeneration, evictionGeneration, frame)) return entry;
        // Why a present entry was refused, in the order matches() asks.
        if (evictionGeneration != entry.builtEvictionGeneration()) {
            CgTrace.add(CgChannels.TEXT, "placementCache.miss.evicted", 1);
        } else if (entry.effectiveTargetPx() != effectiveTargetPx || entry.pixelsPerUnit() != pixelsPerUnit) {
            CgTrace.add(CgChannels.TEXT, "placementCache.miss.targetPx", 1);
        } else {
            CgTrace.add(CgChannels.TEXT, "placementCache.miss.content", 1);
        }
        return null;
    }

    public static synchronized void put(Key key, Entry entry) {
        Entry replaced = MAP.put(new Key(key.layout, key.wantMsdf, key.fontKey, key.rgba, key.posePhase), entry);
        if (replaced != null) cachedBytes -= replaced.estimatedBytes();
        cachedBytes += entry.estimatedBytes();
        // removeEldestEntry already handled the count budget during put(); this handles the byte
        // budget, which needs to evict more than one entry at a time and so cannot go through it.
        trimToByteBudget();
    }

    /**
     * Running estimate of the bytes held by all entries. Maintained incrementally rather than
     * recomputed, so {@link #put} stays O(1).
     */
    private static long cachedBytes;

    /**
     * Byte ceiling, evicted against alongside {@link #CAPACITY}.
     *
     * <h4>Why a count alone was wrong</h4>
     * <p>An {@link Entry} holds {@code glyphX}, {@code glyphY}, {@code argbColor} and
     * {@code placements} arrays, so its real cost scales with that layout's glyph count — and
     * glyph counts across entries differ by <strong>orders of magnitude</strong>. A two-glyph
     * button and a 3363-glyph paragraph (a real case, measured in {@code text-3d}) counted
     * identically toward a flat 1024-entry cap, which therefore bounded memory anywhere between a
     * few hundred KB and ~69 MB depending purely on what was on screen. That is not a bound.
     *
     * <p>Skia's {@code SkStrikeCache} — the production analogue this was checked against — uses
     * exactly this pair, 2 MB and 2048 entries, evicting LRU against whichever is reached first.
     * 8 MB here because these entries are per-layout rather than per-glyph and the working set is
     * a whole UI's worth of visible text; it is a memory ceiling, not a target, and a typical UI
     * never approaches it.
     */
    private static final long MAX_BYTES = 8L * 1024L * 1024L;

    /**
     * Evicts least-recently-used entries until {@link #MAX_BYTES} is satisfied, but never empties
     * the cache.
     *
     * <p>The last-entry guard matters: a single layout can exceed the whole budget on its own (a
     * 3363-glyph paragraph is ~54 KB, and nothing stops a caller building something far larger).
     * Evicting it the instant it is inserted would mean the one layout most expensive to resolve is
     * the one layout never cached — every draw of it would re-resolve from scratch, which is
     * precisely the cost this cache exists to remove. Better to sit over budget than to thrash.</p>
     */
    private static void trimToByteBudget() {
        if (cachedBytes <= MAX_BYTES) return;
        Iterator<Map.Entry<Key, Entry>> it = MAP.entrySet().iterator();
        // Access-order LinkedHashMap: iteration starts at the least-recently-used entry, so this
        // evicts in the same order removeEldestEntry would.
        while (cachedBytes > MAX_BYTES && MAP.size() > 1 && it.hasNext()) {
            Map.Entry<Key, Entry> eldest = it.next();
            cachedBytes -= eldest.getValue().estimatedBytes();
            it.remove();
            CgTrace.add(CgChannels.TEXT, "placementCache.evictedForBytes", 1);
        }
    }

    /** Drops every entry. Test-only; production invalidation happens via eviction generations. */
    public static synchronized void clearForTest() {
        MAP.clear();
        cachedBytes = 0L;
        refreshBudgetFrame = Long.MIN_VALUE;
        refreshNanosThisFrame = 0L;
    }

    /** Current estimated footprint, for diagnostics and tests. */
    public static synchronized long estimatedBytes() {
        return cachedBytes;
    }

    /** Entry count, for diagnostics and tests. */
    public static synchronized int size() {
        return MAP.size();
    }

    /**
     * Returns a stale entry whose already-converged placements can still be salvaged, or
     * {@code null} if there is nothing safely reusable.
     *
     * <p>Used by {@link CgResolvedGlyphs#resolve} on a miss: a refresh triggered because the
     * atlas gained content is looking for glyphs that can now be <em>upgraded</em> from bitmap
     * to distance-field, but the glyphs already on distance-field cannot improve any further
     * and do not need re-querying. Reusing them turns a refresh from {@code O(all glyphs)} into
     * {@code O(glyphs still awaiting an upgrade)}, which decays to zero as warmup converges —
     * measured at ~100-128 ms per refresh for a 1757-glyph layout when everything is re-queried.
     *
     * <p>Two safety conditions, both necessary:</p>
     * <ul>
     *   <li><b>Eviction generation must match.</b> After an eviction a freed layer index is
     *       reused by another page, so the cached placements may point at someone else's
     *       glyphs — nothing from this entry is trustworthy.</li>
     *   <li><b>The entry must not already be fully distance-field.</b> Such an entry would have
     *       satisfied {@link Entry#matches} and never reached this path; if one does, there is
     *       nothing to upgrade and the caller should do a normal resolve.</li>
     * </ul>
     *
     * <p>Deliberately does <em>not</em> check {@code effectiveTargetPx}: only distance-field
     * placements are ever reused from the returned entry, and those are size-independent by
     * construction (see {@link Entry#matches}).</p>
     */
    public static synchronized Entry getForUpgrade(Key key, long evictionGeneration) {
        Entry entry = MAP.get(key);
        if (entry == null || !entry.upgradable()) return null;
        return entry.builtEvictionGeneration() == evictionGeneration ? entry : null;
    }

    /**
     * Cache key, mutable so a draw can reuse one for its lookups ({@link Key#set}); {@link #put} keeps a copy.
     * {@code layout} compares/hashes by <strong>identity</strong> — deliberately not {@link CgTextLayout}'s own
     * generated {@code hashCode()}, a Lombok {@code @Value} type whose hash walks the entire
     * line/run/glyph tree, which would make a cache <em>lookup</em> cost as much as the
     * resolve it's avoiding. {@code fontKey} compares/hashes by value (a small type, cheap to
     * hash, and callers may legitimately hand back a fresh-but-equal instance rather than the
     * exact same one).
     *
     * <p>{@code rgba} — the draw's default color — is part of the key so two draws of the
     * same cached layout at the same position with two <em>different</em> default colors
     * don't incorrectly share an entry: {@link Entry#argbColor} is the already-resolved
     * per-glyph effective color (override color if the glyph's span had one, else this
     * {@code rgba}), so an entry built for one {@code rgba} is simply wrong for another.</p>
     */
    @Getter
    @Accessors(fluent = true)
    public static final class Key {
        private CgTextLayout layout;
        private boolean wantMsdf;
        private CgFontKey fontKey;
        private int rgba, posePhase;

        public Key(CgTextLayout layout, boolean wantMsdf, CgFontKey fontKey, int rgba, int posePhase) {
            set(layout, wantMsdf, fontKey, rgba, posePhase);
        }

        /** Overwrites every part, for a lookup. */
        Key set(CgTextLayout layout, boolean wantMsdf, CgFontKey fontKey, int rgba, int posePhase) {
            this.layout = layout;
            this.wantMsdf = wantMsdf;
            this.fontKey = fontKey;
            this.rgba = rgba;
            this.posePhase = posePhase;
            return this;
        }

        @Override
        public int hashCode() {
            int h = System.identityHashCode(layout);
            h = 31 * h + (wantMsdf ? 1 : 0);
            h = 31 * h + fontKey.hashCode();
            h = 31 * h + rgba;
            h = 31 * h + posePhase;
            return h;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Key)) return false;
            Key k = (Key) o;
            return layout == k.layout
                    && wantMsdf == k.wantMsdf && fontKey.equals(k.fontKey) && rgba == k.rgba
                    && posePhase == k.posePhase;
        }
    }

    /**
     * Cache value. {@code effectiveTargetPx} only matters for a bitmap-actual-result entry
     * (it drives subpixel bucket and raster tier) — never for a distance-field one, since
     * {@code CgFontRegistry.toMsdfAtlasGlyphKey} hardcodes {@code subPixelBucket=0} and
     * rewrites the font key to the atlas's fixed {@code atlasScalePx}, ignoring
     * {@code effectiveTargetPx} entirely. {@link #matches} skips that check when
     * {@code distanceField} is true, so a raster size that moves while the distance-field output
     * cannot (a zoom past the threshold) does not bust the cache.
     *
     * <p>{@code argbColor} is the already-resolved effective color per glyph (span override,
     * or the draw's default {@code rgba} baked into {@link Key} — see that field's javadoc).</p>
     *
     * <p>{@code moving} lists the glyphs that are animated pictures, {@code movingPictures} beside it: their placement
     * is the frame showing, so every hit picks it again. Null where there are none.</p>
     */
    public record Entry(boolean distanceField, boolean upgradable, float effectiveTargetPx, float pixelsPerUnit, long builtContentGeneration,
                 long builtEvictionGeneration, long builtFrame, int glyphCount,
                 float[] glyphX, float[] glyphY, int[] argbColor, CgGlyphPlacement[] placements,
                 @Nullable int[] moving, @Nullable CgGlyphPicture[] movingPictures) {

        /**
         * Approximate heap footprint, for {@link #MAX_BYTES}. Four parallel arrays of
         * {@code glyphCount}: three 4-byte primitives plus one reference (assumed 4 bytes under
         * compressed oops), so 16 bytes per glyph, plus a fixed allowance for the record header,
         * the four array headers and the scalar fields.
         *
         * <p>Deliberately an estimate rather than a measurement. It only has to be
         * <em>proportional</em> to real cost for eviction to prioritise correctly, and the
         * alternative — instrumentation-based sizing — costs more than the cache saves. It counts
         * the {@code placements} array itself but <strong>not</strong> the
         * {@link CgGlyphPlacement} objects it points at: those are owned by the atlas and shared
         * across every entry that references the same glyph, so charging them here would
         * multiply-count them and evict far too eagerly.</p>
         */
        public long estimatedBytes() {
            return 96L + (long) glyphCount * 16L;
        }

        /**
         * Revision-based staleness — this entry is valid until something it was built against
         * actually changed, rather than until a fixed number of frames elapsed.
         *
         * <p>Three independent checks, each guarding a distinct way an entry can go wrong:</p>
         * <ol>
         *   <li><b>Eviction.</b> Any eviction anywhere invalidates unconditionally: a freed
         *       layer index is immediately reused by a different page, so every placement this
         *       entry holds may now point at someone else's glyphs. On the default unbounded
         *       atlases this never fires (see
         *       {@code CgFontRegistry#getAtlasEvictionGeneration()}).</li>
         *   <li><b>New atlas content, but only for an {@code upgradable} entry</b> -- one that asked
         *       for distance-field and had a glyph fall back to bitmap, which new content may now
         *       answer. An entry already uniformly distance-field, or bitmap because bitmap is what
         *       its draw asked for, has nothing to upgrade to and is immune: a converged layout
         *       costs <em>zero</em> re-resolves in steady state. Small UI text is bitmap by request,
         *       and refreshing it on every glyph added anywhere re-resolved about sixty labels a
         *       frame on the desktop at rest.</li>
         *   <li><b>{@code effectiveTargetPx}, again only for a non-distance-field entry.</b>
         *       Unchanged in spirit from before: bitmap placements are rasterized at a specific
         *       effective size, while {@code CgFontRegistry#toMsdfAtlasGlyphKey} rewrites the
         *       key to the atlas's fixed {@code atlasScalePx} and zeroes the sub-pixel bucket,
         *       so a distance-field entry is size-independent.</li>
         * </ol>
         *
         * <p>The content-generation check is additionally rate-limited by
         * {@link #MIN_REFRESH_FRAMES_WHILE_UNCONVERGED} — see that constant for why a purely
         * generation-driven policy collapses warmup framerate -- and an entry small enough for
         * {@link #REFRESH_NANOS_PER_FRAME} may refresh before that limit while the frame can afford it. The rate limit applies only to
         * the unconverged branch; a distance-field entry returns above it and is never
         * re-resolved on a timer at all.</p>
         */
        public boolean matches(float effectiveTargetPx, float pixelsPerUnit, long contentGeneration, long evictionGeneration, long frame) {
            if (evictionGeneration != builtEvictionGeneration) return false;
            if (distanceField) return true;
            // A letter's quarter pixel is of the scale it was placed at
            if (this.effectiveTargetPx != effectiveTargetPx || this.pixelsPerUnit != pixelsPerUnit) return false;
            if (!upgradable || contentGeneration == builtContentGeneration) return true;
            // Atlas content changed, so an upgrade may be available. The frame limit guarantees a
            // refresh eventually; a small entry may take one sooner while the frame can afford it.
            if (frame - builtFrame >= MIN_REFRESH_FRAMES_WHILE_UNCONVERGED) return false;
            return !refreshWithinBudget(glyphCount, frame);
        }
    }
}
