package com.crystalgraphics.svg;

import com.crystalgraphics.storage.web.CgDataUrl;
import java.util.regex.Pattern;
import java.util.regex.Matcher;
import com.crystalgraphics.svg.style.SvgStyleSource;
import com.crystalgraphics.platform.CgPlatform;
import java.util.Set;
import java.util.IdentityHashMap;
import com.crystalgraphics.svg.element.SvgImage;
import com.crystalgraphics.svg.element.SvgShape;
import com.crystalgraphics.svg.element.SvgStyleNode;
import com.crystalgraphics.svg.element.SvgSymbol;
import com.crystalgraphics.svg.element.SvgText;
import com.crystalgraphics.svg.element.SvgUse;
import com.crystalgraphics.svg.element.SvgView;
import com.crystalgraphics.svg.render.SvgPainter;
import com.crystalgraphics.svg.parse.SvgReader;
import com.crystalgraphics.svg.parse.SvgRemote;
import com.crystalgraphics.svg.style.SvgBasicStyleSource;
import com.crystalgraphics.svg.style.SvgStyle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.util.io.CgIO;
import com.crystalgraphics.util.trace.CgChannels;

/**
 * An SVG file as a picture: parsed once, shared, read from any thread, drawn by the canvas through a brush, sharp at any
 * size. The engine's {@link SvgDocument} styled by the basic source ({@link SvgBasicStyleSource}).
 *
 * <pre>{@code
 * static final SvgPicture SAVE = SvgPicture.of("mymod:ui/icons/save.svg");
 *
 * canvas.svg(SAVE, x, y, 16, 16);                                         // its own colours, fitted and centred
 * canvas.image(CgBrush.svg(SAVE).color(0xFFE0E0E0), x, y, 16, 16);        // currentColor bound to a theme colour
 * canvas.image(CgBrush.svg(SAVE).color(text).tint(0x80FFFFFF), x, y, 16, 16);  // and everything at half alpha
 * }</pre>
 *
 * <p>A sprite sheet's entries are its {@code <symbol>}s, and a {@code <view>} or {@code svgView(...)} fragment shows a part
 * of the whole:</p>
 *
 * <pre>{@code
 * SvgPicture arrow = SvgPicture.of("mymod:ui/icons/sheet.svg#arrow");   // or SvgPicture.of("mymod:ui/icons/sheet.svg").symbol("arrow")
 * }</pre>
 *
 * <p>A file with CSS beyond presentation attributes and simple rules, or with animation, is drawn by the
 * {@link SvgPictureEngine} where there is one, as it is now; {@link #document()} stays the plain reading of it.</p>
 *
 * <p>An {@code http(s)} or {@code data:} URL is fetched and read on a worker: {@link #of} answers null until it has
 * landed, and for good where it fails.</p>
 *
 * <pre>{@code
 * SvgPicture logo = SvgPicture.of("https://example.com/logo.svg");        // null on the first asks
 * if (logo == null && SvgPicture.loading("https://example.com/logo.svg")) spinner();
 * }</pre>
 *
 * <ul>
 *   <li>Such a file is nobody's to trust: one over 1 MB, 10,000 elements, 64 levels or the path data of a large
 *       illustration is refused, and one drawn nests {@code use} at most eight deep.</li>
 *   <li>A feature that needs a UI engine's cascade is skipped, named in one warning when the file loads.</li>
 *   <li>In a {@code data:} URL a {@code #} starts the fragment: write a colour's as {@code %23}.</li>
 * </ul>
 */
public final class SvgPicture {

    private static final SvgBasicStyleSource SOURCE = new SvgBasicStyleSource(SvgPictureEngine::present);

    /** Path to picture. Threads: any; a racing double load parses twice and keeps one. */
    private static final Map<String, SvgPicture> CACHE = new ConcurrentHashMap<>();
    /** The paths that could not be read, at the {@link CgIO#mountRevision} they were tried: a paint asks every frame. */
    private static final Map<String, Integer> MISSING = new ConcurrentHashMap<>();
    /** Moves whenever a cached picture is dropped. */
    private static volatile int generation;

    // The most a file from outside the game may ask for
    private static final int MAX_BYTES = 1 << 20, MAX_ELEMENTS = 10_000, MAX_NESTING = 64;
    private static final long MAX_PATH_NUMBERS = 16_000L, MAX_TOTAL_NUMBERS = 400_000L;
    private static final float MAX_EXTENT = 1e7f;
    private static final int MAX_STYLED_BYTES = 1 << 18, MAX_STYLED_ELEMENTS = 2_000;
    private static final float DEFAULT_WIDTH = 300f, DEFAULT_HEIGHT = 150f;

    private final SvgDocument document;
    private final String text;
    private final float x, y, w, h;
    private final boolean usesCurrentColor;
    @Nullable
    private String source;
    private long fingerprint;
    @Nullable
    private SvgPicture symbolOf;
    /** The element or view of {@link #symbolOf} this shows. */
    @Nullable
    private String part;
    /** What the basic source cannot give of it; empty for a file it draws whole. */
    private final Set<String> missing;
    private boolean outside;
    /** A file from outside too large to run a cascade over: it is drawn by the basic source. */
    private boolean heavy;
    @Nullable
    private SvgPictureEngine.Live live;
    private boolean opened;
    /** The size its root states, in lengths; -1 where it states none and its shape doesn't give it. */
    private final float statedWidth, statedHeight;

    private SvgPicture(SvgDocument document, String text, @Nullable String source) {
        this(document, text, source, true);
    }

    /** @param whole false for a symbol shown alone: its size is its viewBox's, not the one its file states */
    private SvgPicture(SvgDocument document, String text, @Nullable String source, boolean whole) {
        this.document = document;
        this.text = text;
        this.source = source;
        SvgStyle style = document.svgStyle();
        SvgStyle.Size width = style.width(), height = style.height();
        boolean wide = width.kind() == SvgStyle.Size.Kind.LENGTH && width.value() > 0f;
        boolean high = height.kind() == SvgStyle.Size.Kind.LENGTH && height.value() > 0f;
        float[] box = document.viewBox();
        boolean shaped = box != null && box[2] > 0f && box[3] > 0f && !document.aspect().startsWith("none");
        this.statedWidth = !whole ? -1f : wide ? width.value() : high && shaped ? height.value() * box[2] / box[3] : -1f;
        this.statedHeight = !whole ? -1f : high ? height.value() : wide && shaped ? width.value() * box[3] / box[2] : -1f;
        if (box != null) {
            x = box[0];
            y = box[1];
            w = box[2];
            h = box[3];
        } else {
            x = 0f;
            y = 0f;
            w = wide ? width.value() : DEFAULT_WIDTH;
            h = high ? height.value() : DEFAULT_HEIGHT;
        }
        this.usesCurrentColor = anyCurrentColor(document);
        this.missing = SOURCE.missing(document);
    }

    // -- Loading

    /**
     * The shared picture at {@code path} ({@code "namespace:path/file.svg"}, an {@code http(s)} or {@code data:} URL, or
     * {@code "...svg#id"} for a symbol), loaded once; null when it cannot be read, and while a URL is on its way
     * ({@link #loading}). One that cannot be read is tried again after a reload, a save of it, or a {@link CgIO#mount}.
     *
     * @throws IllegalArgumentException naming the file and id, for a symbol the file does not have
     */
    @Nullable
    public static SvgPicture of(String path) {
        if (SvgRemote.is(path)) return SvgRemote.of(path);
        SvgPicture cached = CACHE.get(path);
        if (cached != null) return cached;
        int mounts = CgIO.mountRevision(), drops = generation;
        Integer missing = MISSING.get(path);
        if (missing != null && missing == mounts) return null;
        int hash = path.indexOf('#');
        SvgPicture loaded;
        if (hash >= 0) {
            SvgPicture sheet = of(path.substring(0, hash));
            loaded = sheet == null ? null : sheet.symbol(path.substring(hash + 1));
        } else {
            loaded = load(path);
        }
        if (loaded != null) {
            CACHE.put(path, loaded);
            MISSING.remove(path);
        } else if (drops == generation) {
            // Not where a reload passed meanwhile: what was read may be the file before it
            MISSING.put(path, mounts);
        }
        return loaded;
    }

    /**
     * Whether {@code path} names an SVG, by how it is written. Nothing is read.
     *
     * <pre>{@code
     * SvgPicture.named("mymod:ui/map.svg#left");           // true, and so is a data:image/svg+xml address
     * SvgPicture.named("mymod:ui/map.png");                // false
     * }</pre>
     */
    public static boolean named(String path) {
        // Past the scheme's colon, so a server's mark costs no copy of the URL
        if (CgDataUrl.is(path)) return path.regionMatches(true, path.indexOf(':') + 1, "image/svg+xml", 0, 13);
        int end = path.length();
        for (char mark : new char[] {'?', '#'}) {
            int at = path.indexOf(mark);
            if (at >= 0 && at < end) end = at;
        }
        return end >= 4 && path.regionMatches(true, end - 4, ".svg", 0, 4);
    }

    /** Whether {@code path} is a URL not yet landed or failed, asked for or not; false for a file. Starts nothing. */
    public static boolean loading(String path) {
        return SvgRemote.is(path) && SvgRemote.loading(path);
    }

    /** {@code path} read and parsed now, uncached; null when it cannot be read. A URL answers as {@link #of} does. */
    @Nullable
    public static SvgPicture load(String path) {
        if (SvgRemote.is(path)) return SvgRemote.of(path);
        String text = read(path);
        if (text == null) return null;
        SvgPicture picture = parse(withStylesheets(text, path), path);
        if (picture != null) picture.fingerprint = fingerprint(text);
        return picture;
    }

    /** The text of the file at {@code path}, or null, with a warning naming it, where there is none. */
    @Nullable
    static String read(String path) {
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.MISC, "svg.load")) {
            String text = CgIO.loadSource(path);
            if (text == null) SvgLog.warn("SVG {} could not be read", path);
            return text;
        }
    }

    private static final Pattern STYLESHEET = Pattern.compile("<\\?xml-stylesheet\\b[^?]*?\\bhref\\s*=\\s*[\"']([^\"']+)[\"'][^?]*\\?>");

    /**
     * {@code text} with what its {@code <?xml-stylesheet?>} lines name written into it as {@code <style>} elements. A
     * sheet that cannot be read is left out, named in a warning.
     */
    static String withStylesheets(String text, String path) {
        if (!text.contains("<?xml-stylesheet")) return text;
        StringBuilder styles = new StringBuilder();
        Matcher found = STYLESHEET.matcher(text);
        while (found.find()) {
            String href = found.group(1);
            if (href.startsWith("#") || href.contains("://") || CgDataUrl.is(href)) continue;
            String at = href.indexOf(':') >= 0 ? href : path.substring(0, Math.max(path.lastIndexOf('/'), path.indexOf(':')) + 1) + href;
            String css = CgIO.loadSource(at);
            if (css == null) SvgLog.warn("svg {}: its stylesheet {} could not be read", path, href);
            else styles.append("<style ").append(SvgReader.ADDED).append("=\"\"><![CDATA[").append(css).append("]]></style>");
        }
        int open = text.indexOf("<svg");
        int end = open < 0 ? -1 : text.indexOf('>', open);
        if (styles.length() == 0 || end < 0 || text.charAt(end - 1) == '/') return text;
        // First inside the root, so the file's own rules come after it
        return text.substring(0, end + 1) + styles + text.substring(end + 1);
    }

    /** SVG text parsed; null, with a warning, where it is not SVG. */
    @Nullable
    public static SvgPicture parse(String svg) {
        return parse(svg, null);
    }

    @Nullable
    private static SvgPicture parse(String svg, @Nullable String path) {
        try (CgTrace.Zone ignored = CgTrace.zone(CgChannels.MISC, "svg.parse")) {
            SvgDocument document = SvgReader.parse(svg, SOURCE, path);
            if (document == null) return null;
            document.base(path);
            return new SvgPicture(document, svg, path);
        }
    }

    /**
     * As {@link #parse(String)} for text that is still being written: what is wrong with it is thrown instead of logged,
     * and nothing it holds is warned about. Any thread; the caller {@link #release}s what it no longer shows.
     *
     * <pre>{@code
     * try {
     *     shown = SvgPicture.draft(editor.getText(), "mymod:ui/icons/save.svg");
     * } catch (Exception unfinished) {
     *     status.show(unfinished.getMessage());               // the last one that parsed stays on screen
     * }
     * }</pre>
     *
     * @param path what relative addresses in it are read against, or null for none
     * @throws org.xml.sax.SAXParseException with the line, where it is not well formed
     */
    public static SvgPicture draft(String svg, @Nullable String path) throws Exception {
        try (SvgLog.Quiet ignored = SvgLog.quiet()) {
            SvgDocument document = SvgReader.parseStrict(path == null ? svg : withStylesheets(svg, path), SOURCE,
                    Integer.MAX_VALUE, Integer.MAX_VALUE);
            document.base(path);
            return new SvgPicture(document, svg, path);
        }
    }

    /** Stops what draws it, for a picture made by {@link #draft} or {@link #parse(String)}; a cached one is let go by the cache. */
    public void release() {
        close();
    }

    /**
     * A file from outside the game, or its element {@code id}: held to the budgets above, so nothing throws while it
     * draws.
     *
     * @throws IllegalArgumentException naming why it is refused
     */
    public static SvgPicture untrusted(String svg, String name, @Nullable String id) throws Exception {
        if (svg.length() > MAX_BYTES) throw new IllegalArgumentException("over " + MAX_BYTES + " bytes");
        SvgDocument document = SvgReader.parseStrict(svg, SOURCE, MAX_ELEMENTS, MAX_NESTING);
        long numbers = 0;
        for (SvgNode node : all(document)) {
            for (SvgNode.Presentation each : node.presentations()) {
                if (!each.property().equals("d")) continue;
                long here = countNumbers(each.css());
                // One shape's cost grows faster than its size
                if (here > MAX_PATH_NUMBERS) throw new IllegalArgumentException("more geometry than is drawn from outside the game");
                numbers += here;
            }
        }
        if (numbers > MAX_TOTAL_NUMBERS) throw new IllegalArgumentException("more geometry than is drawn from outside the game");
        if (expanded(document, new IdentityHashMap<>(), 0) > MAX_ELEMENTS) {
            throw new IllegalArgumentException("over " + MAX_ELEMENTS + " elements, {@code use}d ones counted");
        }
        float[] box = document.viewBox();
        if (box != null) {
            for (float edge : box) if (!(Math.abs(edge) <= MAX_EXTENT)) throw new IllegalArgumentException("its size is not one that draws");
        }
        SvgPicture picture = new SvgPicture(document, svg, name);
        picture.outside = true;
        document.outside();
        picture.heavy = svg.length() > MAX_STYLED_BYTES || expanded(document, new IdentityHashMap<>(), 0) > MAX_STYLED_ELEMENTS;
        return id == null ? picture : picture.symbol(id);
    }

    /** The elements {@code node} draws, each {@code use} counted as the element it names: capped, since a file can nest them. */
    private static long expanded(SvgNode node, IdentityHashMap<SvgNode, Long> memo, int depth) {
        Long known = memo.get(node);
        if (known != null) return known;
        long count = 1;
        if (depth < 64) {
            for (SvgNode child : node.children()) {
                count += expanded(child, memo, depth + 1);
                if (count > MAX_ELEMENTS) break;
            }
            if (node instanceof SvgUse use && node.document() != null) {
                SvgNode target = node.document().find(use.href());
                if (target != null && target != node) count += expanded(target, memo, depth + 1);
            }
        }
        count = Math.min(count, MAX_ELEMENTS + 1L);
        memo.put(node, count);
        return count;
    }

    /** The numbers in path data: what its points and curves cost. */
    private static long countNumbers(String data) {
        long n = 0;
        boolean in = false;
        for (int i = 0; i < data.length(); i++) {
            char c = data.charAt(i);
            boolean digit = c >= '0' && c <= '9' || c == '.';
            if (digit && !in) n++;
            in = digit;
        }
        return n;
    }

    private static List<SvgNode> all(SvgNode from) {
        List<SvgNode> out = new ArrayList<>();
        out.add(from);
        for (SvgNode child : from.children()) out.addAll(all(child));
        return out;
    }

    public SvgPicture symbol(String id) {
        SvgPicture base = symbolOf != null ? symbolOf : this;
        SvgDocument fresh = SvgDocument.parse(base.text, SOURCE);
        if (fresh == null) throw new IllegalArgumentException("SVG " + base.name() + " has no element id=\"" + id + "\"");
        fresh.base(base.source);
        base.show(fresh, id);
        SvgPicture picture = new SvgPicture(fresh, base.text, base.source == null ? null : base.source + "#" + id,
                !(fresh.find(id) instanceof SvgSymbol));
        picture.symbolOf = base;
        picture.part = id;
        picture.outside = base.outside;
        if (base.outside) fresh.outside();
        picture.heavy = base.heavy;
        return picture;
    }

    private String name() {
        return source == null ? "(parsed text)" : source;
    }

    /** Leaves {@code document}, a fresh reading of this file, showing the element or view {@code id} alone. */
    private void show(SvgDocument document, String id) {
        if ((id.startsWith("svgView(") || document.find(id) instanceof SvgView) && document.showView(id)) return;
        SvgNode target = document.find(id);
        if (target == null) throw new IllegalArgumentException("SVG " + name() + " has no element id=\"" + id + "\"");
        // Only the element is drawn: its siblings, and its ancestors' siblings, go
        for (SvgNode node = target; node.parent() != null; node = node.parent()) {
            SvgNode up = node.parent();
            for (SvgNode sibling : new ArrayList<>(up.children())) if (sibling != node && sibling.drawn()) up.remove(sibling);
        }
        if (target instanceof SvgSymbol symbol && symbol.viewBox() != null) {
            float[] box = symbol.viewBox();
            document.viewBox(box[0], box[1], box[2], box[3]);
            document.append(new SvgUse(id));
        }
    }

    // -- Running

    /**
     * A second reading of this picture's document under {@code style}: what an engine draws it from, since this one's is
     * shared and styled by the basic source. Null where the text no longer reads.
     *
     * <pre>{@code
     * SvgDocument mine = picture.styled(myStyleSource);
     * }</pre>
     */
    @Nullable
    public SvgDocument styled(SvgStyleSource style) {
        SvgPicture base = symbolOf != null ? symbolOf : this;
        SvgDocument fresh;
        try {
            // Read again as it was first: a file from outside the game keeps its limits and its CSS stays harmless
            fresh = outside ? SvgReader.parseStrict(base.text, style, MAX_ELEMENTS, MAX_NESTING) : SvgDocument.parse(base.text, style);
        } catch (Exception refused) {
            return null;
        }
        if (fresh == null) return null;
        // A file from outside the game reaches no other
        fresh.base(outside ? null : base.source);
        if (outside) fresh.outside();
        if (part != null) {
            base.show(fresh, part);
            fresh.target(part);
        }
        return fresh;
    }

    /**
     * The running view a {@link SvgPictureEngine} draws this from, or null: for a file the basic source draws whole, one
     * from outside the game too large to style, and where there is no engine. Opened at the first ask, on the thread that paints.
     */
    @Nullable
    public SvgPictureEngine.Live live() {
        if (missing.isEmpty() || heavy) return null;
        // Two UIs may paint it at once, each on a thread of its own
        synchronized (this) {
            if (!opened) {
                opened = true;
                live = CgPlatform.get(SvgPictureEngine.SERVICE).open(this);
            }
            return live;
        }
    }

    /** Whether its styles ask the size it is drawn at. */
    public boolean asksSize() {
        return missing.contains("@media") || missing.contains("viewport units");
    }

    /** Whether it moves: a place that draws it draws it again each frame. */
    public boolean animates() {
        return missing.contains("SMIL animation") || missing.contains("@keyframes") || missing.contains("the animation property");
    }

    private synchronized void close() {
        if (live != null) live.close();
        live = null;
        opened = false;
    }

    /** Every cached picture dropped. A resource reload wants {@link #revalidate} instead. */
    public static void invalidateCache() {
        CACHE.values().forEach(SvgPicture::close);
        CACHE.clear();
        MISSING.clear();
        generation++;
    }

    /**
     * A counter that moves whenever a cached picture is dropped, so a holder can tell its picture may be stale.
     *
     * <pre>{@code
     * if (seen != SvgPicture.generation()) { seen = SvgPicture.generation(); icon = SvgPicture.of(path); }
     * }</pre>
     */
    public static int generation() {
        return generation;
    }

    /**
     * Drops the cached pictures whose file now reads differently and keeps the rest, with their identity: what a
     * resource reload calls. A path can read other bytes with no file edited (a resource pack), so each is re-read.
     *
     * @return how many were dropped
     */
    public static int revalidate() {
        int dropped = 0;
        for (Map.Entry<String, SvgPicture> entry : CACHE.entrySet()) {
            String path = entry.getKey();
            int hash = path.indexOf('#');
            String now = CgIO.loadSource(hash < 0 ? path : path.substring(0, hash));
            SvgPicture picture = entry.getValue();
            long held = picture.symbolOf != null ? picture.symbolOf.fingerprint : picture.fingerprint;
            if (now == null || fingerprint(now) != held) {
                CACHE.remove(path, picture);
                picture.close();
                dropped++;
            }
        }
        // A holder of a missing one asks again too
        if (dropped > 0 || !MISSING.isEmpty()) generation++;
        MISSING.clear();
        return dropped;
    }

    /**
     * Drops the pictures read from the file at {@code path}, which was saved over: what hot reload calls. Render
     * thread.
     */
    public static void changed(String path) {
        String file = CgIO.normalizePath(path);
        CACHE.entrySet().removeIf(entry -> {
            String key = entry.getKey();
            int hash = key.indexOf('#');
            if (!file.equals(CgIO.normalizePath(hash < 0 ? key : key.substring(0, hash)))) return false;
            entry.getValue().close();
            return true;
        });
        // Even with none dropped: one whose last save could not be read is asked for again
        generation++;
        MISSING.clear();
    }

    /**
     * Loads and parses {@code paths} on the job pool, so the first frame that draws them finds them ready. Parsing
     * touches no device; drawing stays on the frame that draws.
     *
     * @return completes when every path has been tried; one that fails is logged and left out, as {@link #of} would
     */
    public static CompletableFuture<Void> preload(Collection<String> paths) {
        List<CompletableFuture<Void>> pending = new ArrayList<>(paths.size());
        for (String path : paths) {
            if (CACHE.containsKey(path)) continue;
            pending.add(CompletableFuture.runAsync(() -> of(path), CgJob.executor(CgJobLane.LATENCY)));
        }
        return CompletableFuture.allOf(pending.toArray(new CompletableFuture[0]));
    }

    static long fingerprint(String text) {
        return ((long) text.length() << 32) | (text.hashCode() & 0xFFFFFFFFL);
    }

    // -- What it is

    /** The engine's document this picture draws. */
    public SvgDocument document() {
        return document;
    }

    /** The picture's width in its own units: its {@code viewBox}, else its size, else 300. */
    public float width() {
        return w;
    }

    /** The picture's height in its own units. */
    public float height() {
        return h;
    }

    /**
     * Whether its root states a size in lengths: a {@code width} and a {@code height}, or one of them and a
     * {@code viewBox} whose shape gives the other. With neither this nor a {@code viewBox} it is never scaled: one of
     * its units is one of the canvas's, as in a browser.
     */
    public boolean sized() {
        return statedWidth > 0f && statedHeight > 0f;
    }

    /**
     * How wide it is drawn where nothing else says: the {@code width} its root states, else {@link #width}.
     *
     * <pre>{@code
     * SvgPicture heart = SvgPicture.of("mymod:heart.svg");   // <svg width="800" height="800" viewBox="0 0 24 24">
     * heart.naturalWidth();                                  // 800, as in a browser
     * heart.width();                                         // 24, the grid its shapes are on
     * }</pre>
     */
    public float naturalWidth() {
        return sized() ? statedWidth : w;
    }

    /** How tall it is drawn where nothing else says. @see #naturalWidth */
    public float naturalHeight() {
        return sized() ? statedHeight : h;
    }

    /**
     * Whether it has a shape of its own, which {@code contain} and {@code cover} keep. Without a width and height, false
     * for a {@code viewBox} with {@code preserveAspectRatio="none"} and for no {@code viewBox} at all: such a picture
     * fills whatever it is given.
     *
     * <pre>{@code
     * float ratio = picture.hasRatio() ? picture.width() / picture.height() : boxWidth / boxHeight;
     * }</pre>
     */
    public boolean hasRatio() {
        return sized() || document.viewBox() != null && !document.aspect().startsWith("none");
    }

    /** The left edge of its {@code viewBox}. */
    public float minX() {
        return x;
    }

    /** The top edge. */
    public float minY() {
        return y;
    }

    /** The right edge. */
    public float maxX() {
        return x + w;
    }

    /** The bottom edge. */
    public float maxY() {
        return y + h;
    }

    /** Whether anything in it is drawn in {@code currentColor}, which a brush's colour then sets. */
    public boolean usesCurrentColor() {
        return usesCurrentColor;
    }

    /** Whether anything in it is drawn past its {@code viewBox}, or may move there: a place that draws it cuts that off. */
    public boolean outgrows() {
        Boolean known = outgrows;
        if (known == null) outgrows = known = animates() || SvgPainter.outgrows(document, x, y, w, h);
        return known;
    }

    @Nullable
    private volatile Boolean outgrows;

    /** Whether nothing in it draws: no shape, text, image or use. */
    public boolean isEmpty() {
        return !drawsAnything(document);
    }

    private static boolean drawsAnything(SvgNode from) {
        for (SvgNode child : from.children()) {
            if (child instanceof SvgShape || child instanceof SvgText || child instanceof SvgImage || child instanceof SvgUse) return true;
            if (child.drawn() && drawsAnything(child)) return true;
        }
        return false;
    }

    /** The file or URL it was read from, or null for parsed text. */
    @Nullable
    public String source() {
        return source;
    }

    private static boolean anyCurrentColor(SvgNode node) {
        for (SvgNode.Presentation each : node.presentations()) if (each.css().toLowerCase(Locale.ROOT).contains("currentcolor")) return true;
        if (node.inlineStyle().toLowerCase(Locale.ROOT).contains("currentcolor")) return true;
        if (node instanceof SvgStyleNode style && style.css().toLowerCase(Locale.ROOT).contains("currentcolor")) return true;
        for (SvgNode child : node.children()) if (anyCurrentColor(child)) return true;
        return false;
    }

    @Override
    public String toString() {
        return "SvgPicture[" + (source == null ? "parsed text" : source) + " " + w + "x" + h + "]";
    }
}
