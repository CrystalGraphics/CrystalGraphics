package com.crystalgraphics.svg;

import com.crystalgraphics.media.image.codec.CgImageCaps;
import com.crystalgraphics.storage.web.CgDataUrl;
import com.crystalgraphics.storage.web.CgWeb;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.IdentityHashMap;
import java.util.Objects;
import com.crystalgraphics.svg.paint.SvgPattern;
import com.crystalgraphics.svg.paint.SvgGradient;
import com.crystalgraphics.svg.element.SvgText;
import java.util.HashSet;
import com.crystalgraphics.svg.render.SvgPainter;
import java.util.Map;
import java.util.HashMap;
import com.crystalgraphics.svg.element.SvgView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.crystalgraphics.svg.anim.SmilContainer;
import com.crystalgraphics.svg.anim.SmilTime;
import com.crystalgraphics.svg.anim.SvgAnimation;
import com.crystalgraphics.svg.element.SvgUse;
import com.crystalgraphics.svg.parse.SvgReader;
import com.crystalgraphics.svg.style.SvgStyleSource;
import com.crystalgraphics.util.io.CgIO;
import javax.annotation.Nullable;

/**
 * An {@code <svg>}: the root of a tree of {@link SvgNode}s, the coordinate system they are drawn in, the clock their
 * animations run on and the {@link SvgStyleSource} that styles them.
 *
 * <pre>{@code
 * SvgDocument icon = SvgDocument.parse("<svg viewBox='0 0 24 24'><path d='M3 12 L10 19 L21 5' stroke='gold'/></svg>", source);
 *
 * SvgDocument spinner = new SvgDocument().viewBox(0, 0, 100, 100);
 * spinner.append(SvgShape.circle(50, 50, 40).addClass("track"));
 * }</pre>
 *
 * <ul>
 *   <li>A document needs a style source and a listener before it draws: a UI host supplies both.</li>
 *   <li>With no {@code viewBox}, one unit is one pixel, from the top-left.</li>
 *   <li>{@link #advance} moves the animation clock; {@link #setCurrentTime} puts it somewhere.</li>
 * </ul>
 */
public final class SvgDocument extends SvgTypedNode<SvgDocument> {

    public static final String NAME = "svg";

    @Nullable
    private float[] viewBox;
    private String preserveAspectRatio = "xMidYMid meet";
    private SvgListener listener = SvgListener.NONE;
    @Nullable
    private SvgStyleSource source;
    private final SmilContainer smil = new SmilContainer(this);
    private boolean paused;
    @Nullable
    private String base;
    /** The {@code viewBox} and aspect written on the root, which {@link #showView} goes back to. */
    @Nullable
    private float[] rootBox;
    @Nullable
    private String rootAspect;
    /** The fragment {@link #showView} shows; null for the whole picture. */
    @Nullable
    private String shown;

    /** An empty document; give it a style source and nodes. */
    public SvgDocument() {
        super(NAME);
        setDocument(this);
    }

    /**
     * The document {@code text} holds, styled by {@code source}, or null (with a warning) where it is not SVG.
     * Attributes that are style become presentation attributes; elements this engine has not got are skipped, each
     * named once in a warning.
     */
    @Nullable
    public static SvgDocument parse(String text, SvgStyleSource source) {
        return SvgReader.parse(text, source);
    }

    /**
     * The document in the file at {@code path}, styled by {@code source}: {@link #parse} for a file, whose stylesheets and
     * the files it names beside it are found too. A new one each time, so changing it changes no other. Null, with a
     * warning naming the file, where there is none or it is not SVG.
     *
     * <pre>{@code
     * SvgDocument lantern = SvgDocument.load("mymod:textures/gui/lantern.svg", source);
     * }</pre>
     *
     * {@link #reload} reads the file again.
     */
    @Nullable
    public static SvgDocument load(String path, SvgStyleSource source) {
        SvgDocument document = loadOrEmpty(path, source);
        return document.written == null ? null : document;
    }

    /** As {@link #load}, an empty document where the file cannot be read, which {@link #reload} fills once it can. */
    public static SvgDocument loadOrEmpty(String path, SvgStyleSource source) {
        Reading reading = new Reading(path);
        SvgDocument read = reading.text == null ? null : SvgReader.parse(reading.text, source, path);
        SvgDocument document = read == null ? new SvgDocument().source(source) : read;
        document.file = path;
        document.files = reading.files;
        if (read != null) document.took(read, reading);
        return document.base(path);
    }

    /** A file's text with its stylesheets in it, and every path that was read for it. */
    private static final class Reading {
        @Nullable
        final String text;
        final Set<String> files;

        Reading(String path) {
            try (CgIO.Reads reads = CgIO.recordReads()) {
                String own = SvgPicture.read(path);
                text = own == null ? null : SvgPicture.withStylesheets(own, path);
                files = new LinkedHashSet<>(reads.paths());
            }
        }
    }

    /** The file this was loaded from; null for a document made or parsed. */
    @Nullable
    private String file;
    private Set<String> files = Collections.emptySet();
    private long fingerprint;
    /** The file its shapes came from. */
    @Nullable
    private String readFrom;
    /** The file's own attributes on this node, as last read; null until it has been. */
    @Nullable
    private SvgDocument written;
    /** The children that came from the file. */
    private List<SvgNode> fromFile = new ArrayList<>();

    private void took(SvgDocument read, Reading reading) {
        fingerprint = SvgPicture.fingerprint(reading.text);
        readFrom = file;
        complaints.clear();
        fromFile = new ArrayList<>(read.children());
        written = new SvgDocument();
        written.rewrite(null, read);
        written.viewBox = read.viewBox;
        written.collapsed = read.collapsed;
        written.preserveAspectRatio = read.preserveAspectRatio;
    }

    /**
     * Reads the file at {@code path} in place of the one it was made from, if any: {@link #reload}'s rules, so what Java
     * appended stays. One that cannot be read changes nothing.
     *
     * @return whether anything was replaced
     */
    public boolean open(String path) {
        String had = file;
        file = Objects.requireNonNull(path, "path");
        if (reload()) {
            base(path);
            return true;
        }
        if (had != null && !had.equals(path) && !path.equals(readFrom)) file = had;
        return false;
    }

    /** The files this was read from: its own and the stylesheets it names, as {@link CgIO#normalizePath} gives them. */
    public Set<String> files() {
        return Collections.unmodifiableSet(files);
    }

    /**
     * Reads the file again where it now says something else: its shapes take the place of the ones it had, and its
     * animations start over.
     *
     * <pre>{@code
     * if (document.reload()) view.layoutAgain();
     * }</pre>
     *
     * <ul>
     *   <li>What was appended to this document from Java stays, in front of the file's shapes, and so does a value set on
     *       the root.</li>
     *   <li>A node of the file kept from {@link #find} is no longer in the document: find it again.</li>
     *   <li>A file that is gone or not well formed changes nothing, with a warning naming it and the line.</li>
     * </ul>
     *
     * @return whether anything was replaced
     */
    public boolean reload() {
        if (file == null) return false;
        Reading reading = new Reading(file);
        files = reading.files;
        if (reading.text == null || written != null && file.equals(readFrom) && fingerprint == SvgPicture.fingerprint(reading.text)) return false;
        SvgDocument read = SvgReader.parse(reading.text, source(), file);
        if (read == null) return false;

        String targeted = target == null ? null : target.id(), view = shown;
        showView(null);
        for (SvgNode old : fromFile) remove(old);
        SvgDocument before = written;
        rewrite(before, read);
        if (before == null || Arrays.equals(viewBox, before.viewBox) && collapsed == before.collapsed) {
            viewBox = read.viewBox;
            collapsed = read.collapsed;
        }
        if (before == null || preserveAspectRatio.equals(before.preserveAspectRatio)) preserveAspectRatio = read.preserveAspectRatio;
        rootAspect = null;
        took(read, reading);
        int at = 0;
        for (SvgNode child : fromFile) {
            read.remove(child);
            insert(at++, child);
        }
        if (view != null) showView(view);
        if (targeted != null) target(targeted);
        setCurrentTime(0f);
        restyle();
        return true;
    }

    /**
     * The path this document was read from, which lets {@code file.svg#id} name another file beside it. Null for text,
     * and for a file from outside the game, which reaches no other.
     *
     * <pre>{@code
     * document.base("mymod:ui/map.svg");                      // url(shapes.svg#glow) now finds mymod:ui/shapes.svg
     * }</pre>
     */
    public SvgDocument base(@Nullable String path) {
        pictureHrefs.clear();
        resolved.clear();
        base = path;
        return this;
    }

    /** The path relative addresses in this document are read against, or null: what {@link #base(String)} was given. */
    @Nullable
    public String base() {
        return base;
    }

    private boolean outside;
    /** What {@link #pictureHref} answered: it is asked every draw, and a data: URL may be megabytes. */
    private final Map<String, String> pictureHrefs = new IdentityHashMap<>();
    private final Map<String, String> resolved = new HashMap<>();

    /** This document came from outside the game: what it embeds is held to the same limits. */
    void outside() {
        outside = true;
        pictureHrefs.clear();
    }

    /**
     * What an {@code image} or {@code feImage} of this document loads for {@code href}: a {@code data:} picture of a file
     * from outside is marked as one ({@link CgWeb#ofServer}).
     */
    public String pictureHref(String href) {
        if (!CgDataUrl.is(href)) {
            String beside = base == null || href.isEmpty() ? null : beside(href);
            return beside == null ? href : beside;
        }
        String known = pictureHrefs.get(href);
        if (known != null) return known;
        boolean theirs = outside || base != null && CgImageCaps.fromOutside(base);
        // An animated href brings new strings: forget rather than grow
        if (pictureHrefs.size() > 64) pictureHrefs.clear();
        known = theirs ? CgWeb.ofServer(href) : href;
        pictureHrefs.put(href, known);
        return known;
    }

    /** {@link #resolve}, kept until the base changes: a picture or another file is asked for on every draw. */
    @Nullable
    private String beside(String path) {
        String known = resolved.get(path);
        if (known == null && !resolved.containsKey(path)) {
            if (resolved.size() > 64) resolved.clear();
            resolved.put(path, known = resolve(path));
        }
        return known;
    }

    /** {@code path} read against {@link #base}; itself where it names a namespace, null for a URL or one climbing out. */
    @Nullable
    private String resolve(String path) {
        if (path.contains("://")) return null;
        if (path.indexOf(':') >= 0) return path;
        int colon = base.indexOf(':');
        List<String> parts = new ArrayList<>(Arrays.asList(base.substring(colon + 1).split("/")));
        if (!parts.isEmpty()) parts.remove(parts.size() - 1);
        // From the namespace's root, as from a site's
        if (path.startsWith("/")) parts.clear();
        for (String part : path.split("/")) {
            if (part.equals("..")) {
                if (parts.isEmpty()) return null;
                parts.remove(parts.size() - 1);
            } else if (!part.equals(".") && !part.isEmpty()) {
                parts.add(part);
            }
        }
        return base.substring(0, colon + 1) + String.join("/", parts);
    }

    /** The document at {@code path}, beside this one; null where there is none or it may not be reached. */
    @Nullable
    private SvgDocument external(String path) {
        // A data: address is its own file, so it needs no place to be beside
        String resolved = CgDataUrl.is(path) ? SvgPicture.named(path) ? path : null
                : base == null || path.isEmpty() ? null : beside(path);
        if (resolved == null) return null;
        SvgPicture picture = SvgPicture.of(resolved);
        return picture == null ? null : picture.document();
    }

    /**
     * Shows a part of the picture, as a URL's fragment does: a {@code view}'s id, {@code svgView(viewBox(0,0,10,10))} with
     * an optional {@code preserveAspectRatio(...)}, or null for the whole picture again.
     *
     * @return false where the fragment names no view
     */
    public boolean showView(@Nullable String fragment) {
        if (rootAspect == null) {
            rootBox = viewBox;
            rootAspect = preserveAspectRatio;
        }
        float[] box = rootBox;
        String aspect = rootAspect;
        if (fragment != null && !fragment.isEmpty()) {
            if (fragment.startsWith("svgView(")) {
                Matcher box4 = VIEW_BOX.matcher(fragment), shape = VIEW_ASPECT.matcher(fragment);
                if (box4.find()) {
                    float[] n = SvgReader.numbersOf(box4.group(1));
                    if (n.length == 4 && n[2] > 0f && n[3] > 0f) box = n;
                }
                if (shape.find()) aspect = shape.group(1).trim();
            } else if (find(fragment) instanceof SvgView view) {
                if (view.viewBox() != null) box = view.viewBox();
                if (view.aspect() != null) aspect = view.aspect();
            } else {
                return false;
            }
        }
        viewBox = box;
        preserveAspectRatio = aspect;
        shown = fragment == null || fragment.isEmpty() ? null : fragment;
        repaint();
        return true;
    }

    private static final Pattern VIEW_BOX = Pattern.compile("viewBox\\(([^)]*)\\)");
    private static final Pattern VIEW_ASPECT = Pattern.compile("preserveAspectRatio\\(([^)]*)\\)");

    /** {@code viewBox="x y w h"}: the part of the coordinates shown in the box. Nothing for a zero size. */
    public SvgDocument viewBox(float x, float y, float width, float height) {
        viewBox = width > 0f && height > 0f ? new float[] {x, y, width, height} : null;
        collapsed = width == 0f || height == 0f;
        repaint();
        return this;
    }

    /** {@code preserveAspectRatio}: {@code none}, or an alignment and {@code meet} or {@code slice}. */
    public SvgDocument preserveAspectRatio(String value) {
        preserveAspectRatio = value == null || value.isBlank() ? "xMidYMid meet" : value.trim();
        repaint();
        return this;
    }

    private boolean collapsed;

    /** Whether its {@code viewBox} has a zero side, which draws nothing. */
    public boolean collapsed() {
        // A view shown over it brings a viewBox of its own
        return collapsed && viewBox == null;
    }

    /** The {@code viewBox} as {@code x, y, w, h}, or null for none. */
    @Nullable
    public float[] viewBox() {
        return viewBox;
    }

    /** The {@code preserveAspectRatio} as written. */
    public String aspect() {
        return preserveAspectRatio;
    }

    /** What styles its nodes; needed before it draws. */
    public SvgDocument source(SvgStyleSource source) {
        this.source = source;
        return this;
    }

    /** Whether a style source has been set: a document being read has none until it is done. */
    public boolean hasSource() {
        return source != null;
    }

    /** What styles its nodes; needed before it draws. */
    public SvgStyleSource source() {
        if (source == null) throw new IllegalStateException("the svg document has no style source");
        return source;
    }

    /**
     * Sets who hears this document. The nodes already in it are announced to it at once, so a host that stands up an
     * element for each node ({@link SvgListener#attached}) sees a parsed tree as it sees one built later.
     */
    public SvgDocument listener(SvgListener listener) {
        this.listener = listener == null ? SvgListener.NONE : listener;
        if (this.listener != SvgListener.NONE) announce(this);
        return this;
    }

    private void announce(SvgNode node) {
        listener.attached(node);
        for (SvgNode child : node.children()) announce(child);
    }

    /** Who hears it; never null. */
    public SvgListener listener() {
        return listener;
    }

    private int styleVersion;

    /** Counts the times the styles of the document were all invalidated: what a source caches against. */
    public int styleVersion() {
        return styleVersion;
    }

    /** As {@link #restyle}, for what changes a sheet from outside this package. */
    public void restyled() {
        restyle();
    }

    /** Drops every node's resolved style, and draws again: what a change to a node's declarations calls. */
    void restyle() {
        styleVersion++;
        clearStyles(this);
        listener.repaint();
    }

    private static void clearStyles(SvgNode from) {
        from.clearStyle();
        for (SvgNode child : from.children()) clearStyles(child);
    }

    /** The container of this document's animations. */
    public SmilContainer smil() {
        return smil;
    }

    /** Seconds of the document's animation clock: what {@link SvgAnimation}'s times are measured on. */
    public float currentTime() {
        return (float) SmilTime.toSeconds(smil.now());
    }

    /** Moves the animation clock to {@code seconds}, forwards or back; every animation shows what it gives then. */
    public SvgDocument setCurrentTime(float seconds) {
        smil.seek(SmilTime.fromSeconds(Math.max(0f, seconds)));
        return this;
    }

    /**
     * An event happened to the element with {@code id}: an animation whose {@code begin} or {@code end} names it
     * ({@code begin="button.click"}) gets that time.
     *
     * <pre>{@code
     * document.dispatchEvent("button", "click");
     * }</pre>
     */
    public SvgDocument dispatchEvent(String id, String name) {
        smil.event(id, name);
        return this;
    }

    /** Stops the clock until {@link #unpauseAnimations}. */
    public SvgDocument pauseAnimations() {
        paused = true;
        return this;
    }

    /** Runs the clock again. */
    public SvgDocument unpauseAnimations() {
        paused = false;
        return this;
    }

    /** Whether the clock is stopped. */
    public boolean paused() {
        return paused;
    }

    /** Runs the clock {@code delta} seconds unless paused; the number of animations in the document. */
    public int advance(float delta) {
        if (!paused) smil.advanceTo(smil.now() + SmilTime.fromSeconds(delta));
        return count(this);
    }

    /** The number of animations in the document, each now showing its value. */
    public int applyAnimations() {
        smil.advanceTo(smil.now());
        return count(this);
    }

    private static int count(SvgNode from) {
        int count = 0;
        List<SvgNode> children = from.children();
        for (int i = 0; i < children.size(); i++) {
            SvgNode child = children.get(i);
            if (child instanceof SvgAnimation) count++;
            count += count(child);
        }
        return count;
    }

    /** Whether anything in it is animated. */
    public boolean animated() {
        return hasAnimation(this);
    }

    private static boolean hasAnimation(SvgNode from) {
        for (SvgNode child : from.children()) {
            if (child instanceof SvgAnimation || hasAnimation(child)) return true;
        }
        return false;
    }

    @Nullable
    private SvgNode target;

    /** The node the page points at, as a URL's {@code #id} does, or null. */
    @Nullable
    public SvgNode target() {
        return target;
    }

    /**
     * Points at the element with {@code id}: it alone matches {@code :target}. Null points at none.
     *
     * <pre>{@code
     * document.target("chapter-2");
     * }</pre>
     */
    public SvgDocument target(@Nullable String id) {
        SvgNode was = target;
        target = id == null ? null : find(id);
        if (was != target) {
            listener.targetChanged(was, target);
            restyle();
        }
        return this;
    }

    private float currentScale = 1f, currentTranslateX, currentTranslateY;

    /** {@code currentScale}: how far the player has zoomed the picture; 1 for not. */
    public float currentScale() {
        return currentScale;
    }

    /** {@code currentTranslate}: how far it has been moved, {@code {x, y}} in the box's units. */
    public float[] currentTranslate() {
        return new float[] {currentTranslateX, currentTranslateY};
    }

    public SvgDocument currentScale(float scale) {
        if (scale > 0f) currentScale = scale;
        repaint();
        return this;
    }

    /**
     * Pans the picture, after it is fitted into its box.
     *
     * <pre>{@code
     * document.currentScale(2f).currentTranslate(-40f, 0f);
     * }</pre>
     */
    public SvgDocument currentTranslate(float x, float y) {
        currentTranslateX = x;
        currentTranslateY = y;
        repaint();
        return this;
    }

    private float viewZoom = 1f, viewX, viewY;

    /**
     * What of the drawing its box shows: {@code zoom} times its fitted size round the box's middle, moved {@code x, y} of
     * the drawing's units. {@code 1, 0, 0} is all of it.
     *
     * <pre>{@code
     * document.view(2f, 10f, 0f);     // twice as big, looking 10 units further right
     * }</pre>
     *
     * Unlike {@link #currentTranslate} it doesn't depend on how big the box is. A changed {@code viewBox}, or a
     * {@link #showView}, changes what the whole drawing is, and this looks at a part of that.
     */
    public SvgDocument view(float zoom, float x, float y) {
        if (!(zoom > 0f)) throw new IllegalArgumentException("a zoom is over 0: " + zoom);
        viewZoom = zoom;
        viewX = x;
        viewY = y;
        repaint();
        return this;
    }

    /**
     * {@code fit} ({@link SvgPainter#fit}'s answer for a box at {@code left, top}, {@code width} by {@code height}) with
     * the view, the pan and the zoom applied.
     */
    public float[] panned(float[] fit, float left, float top, float width, float height) {
        if (viewZoom != 1f || viewX != 0f || viewY != 0f) {
            float cx = left + width / 2f, cy = top + height / 2f;
            fit[0] = cx + (fit[0] - viewX * fit[2] - cx) * viewZoom;
            fit[1] = cy + (fit[1] - viewY * fit[3] - cy) * viewZoom;
            fit[2] *= viewZoom;
            fit[3] *= viewZoom;
        }
        fit[0] = left + currentTranslateX + (fit[0] - left) * currentScale;
        fit[1] = top + currentTranslateY + (fit[1] - top) * currentScale;
        fit[2] *= currentScale;
        fit[3] *= currentScale;
        return fit;
    }

    /** The first node of each id, built at the first ask after the tree changes: paint servers are looked up each draw. */
    @Nullable
    private Map<String, SvgNode> ids;
    private int treeVersion;

    /** Counts the nodes added, removed and renamed: what an index of the tree is rebuilt against. */
    public int treeVersion() {
        return treeVersion;
    }

    void treeChanged() {
        ids = null;
        treeVersion++;
    }

    private final Set<String> complaints = new HashSet<>();
    private int namesChecked = -1;

    /** What to call it in a warning: the file it is from. */
    public String name() {
        return file != null ? file : base != null ? base : "drawing made in Java";
    }

    /**
     * Warns, once until its file is read again, that {@code who} names {@code id}, which nothing here has. Asked as it is
     * drawn, by when Java has put in what the file leaves out.
     *
     * <pre>{@code
     * if (find(id) == null) document.missing(id, "a fill");   // svg mymod:x.svg: a fill names #gold, and nothing ...
     * }</pre>
     */
    public void missing(String id, String who) {
        if (complaints.add(who + "#" + id)) {
            SvgLog.warn("svg {}: {} names #{}, and nothing in the drawing has that id", name(), who, id);
        }
    }

    /** Warns, once until its file is read again, that a filter's step takes a {@code result} no step before it made. */
    public void missingResult(String name, String step, String filter) {
        if (complaints.add(filter + "/" + step + "/" + name)) {
            SvgLog.warn("svg {}: in the filter {}, <{}> takes in=\"{}\", and no step before it has that result. It takes the last step's instead",
                    name(), filter, step, name);
        }
    }

    /** {@link #missing} where nothing has {@code id}. */
    public void expect(String id, String who) {
        if (!id.isEmpty() && find(id) == null) missing(id, who);
    }

    /** Checks the names the nodes and their animations hold, once for each change of the tree: as it is drawn. */
    public void checkNames() {
        if (namesChecked == treeVersion) return;
        namesChecked = treeVersion;
        checkNames(this);
        smil.checkNames();
    }

    private void checkNames(SvgNode from) {
        for (SvgNode node : from.children()) {
            if (node instanceof SvgUse use) expect(use.href(), "a use");
            else if (node instanceof SvgText text && text.pathId() != null) expect(text.pathId(), "a textPath");
            else if (node instanceof SvgGradient gradient) expect(gradient.href(), "a gradient");
            else if (node instanceof SvgPattern pattern) expect(pattern.href(), "a pattern");
            checkNames(node);
        }
    }

    /** The node of this document whose id is {@code id}, or null. What {@link SvgUse} and the painting servers look up. */
    @Nullable
    public SvgNode find(String id) {
        if (id == null || id.isEmpty()) return null;
        int hash = id.indexOf('#');
        if (hash < 0) {
            if (id.equals(id())) return this;
            if (ids == null) {
                ids = new HashMap<>();
                index(this);
            }
            SvgNode found = ids.get(id);
            // As a browser matches a fragment: as written, then percent-decoded
            return found != null || id.indexOf('%') < 0 ? found : ids.get(decoded(id));
        }
        if (hash == 0) return find(id.substring(1));
        SvgDocument other = external(id.substring(0, hash));
        return other == null ? null : other.find(id.substring(hash + 1));
    }

    private static String decoded(String id) {
        try {
            return URLDecoder.decode(id.replace("+", "%2B"), "UTF-8");
        } catch (IllegalArgumentException | UnsupportedEncodingException malformed) {
            return id;
        }
    }

    private void index(SvgNode from) {
        for (SvgNode child : from.children()) {
            if (!child.id().isEmpty()) ids.putIfAbsent(child.id(), child);
            index(child);
        }
    }

    /** {@code x} as it is now, an animation included, in the {@code svg}'s units. */
    public float x() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().x(v[0]);
    }

    /** Sets the {@code x} attribute, in units. */
    public SvgDocument x(float value) {
        presentation("x", px(value));
        return this;
    }

    /** {@code y} as it is now, an animation included, in the {@code svg}'s units. */
    public float y() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().y(v[1]);
    }

    /** Sets the {@code y} attribute, in units. */
    public SvgDocument y(float value) {
        presentation("y", px(value));
        return this;
    }

    /** {@code width} as it is now, an animation included, in the {@code svg}'s units. */
    public float width() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().width().or(v[0], 0f);
    }

    /** Sets the {@code width} attribute, in units. */
    public SvgDocument width(float value) {
        presentation("width", px(value));
        return this;
    }

    /** {@code height} as it is now, an animation included, in the {@code svg}'s units. */
    public float height() {
        float[] v = SvgGeometry.viewport(this);
        return svgStyle().height().or(v[1], 0f);
    }

    /** Sets the {@code height} attribute, in units. */
    public SvgDocument height(float value) {
        presentation("height", px(value));
        return this;
    }
}
