package com.crystalgraphics.text.color;

import com.crystalgraphics.api.font.CgFontData;
import com.crystalgraphics.harfbuzz.HBPaintList;
import com.crystalgraphics.render.ui.svg.CgSvgGradient;
import com.crystalgraphics.render.ui.svg.CgSvgPath;
import com.crystalgraphics.render.ui.svg.CgSvgRaster;
import com.crystalgraphics.render.ui.svg.CgSvgResolver;
import com.crystalgraphics.render.ui.svg.CgSvgScanner;
import com.crystalgraphics.render.ui.svg.CgSvgScene;
import com.crystalgraphics.render.ui.svg.CgSvgStroker;
import com.crystalgraphics.render.ui.svg.CgSvgTransform;

import com.crystalgraphics.text.font.Sfnt;

import javax.annotation.Nullable;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * The {@code SVG} table's glyphs: a document, plain or gzipped, whose element {@code glyph<id>} is the glyph, in font
 * units with y down from the origin. Read with the engine's SVG resolver; thread-safe.
 *
 * <pre>{@code
 * int at = CgSvgGlyphs.document(ranges, glyphId);                           // -1: no document
 * CgSvgScene scene = svg.glyph(at, () -> bytes, glyphId, upem, steps, palette);   // null: no such element
 * }</pre>
 *
 * <p>A {@code var(--colorN, fallback)} in a document takes colour N of the palette given, ARGB.</p>
 */
final class CgSvgGlyphs {

    /** What a gzipped document may unpack to. */
    private static final int MAX_BYTES = 8 << 20;
    private static final int DOCUMENTS = 8;
    private static final Pattern PALETTE_VAR = Pattern.compile("var\\(\\s*--color(\\d+)\\s*(?:,\\s*([^)]*))?\\)");

    /**
     * The last documents read, by their place in the table's index and palette: a font may hold thousands of glyphs in
     * one document of megabytes, which is not copied or compared to find it.
     */
    // Threads: guarded by itself
    private final Map<Key, Document> documents = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, Document> eldest) {
            return size() > DOCUMENTS;
        }
    };

    private record Key(int index, IntBuffer palette) {
    }

    private record Document(CgSvgResolver elements, CgSvgTransform viewBox) {
    }

    /**
     * Glyph {@code glyphId} resolved in font units, curves in {@code steps} segments a quarter turn. {@code bytes} is
     * asked only for a document not kept; {@code upem} is the font's, the same on every call.
     */
    @Nullable
    CgSvgScene glyph(int document, Supplier<byte[]> bytes, int glyphId, int upem, int steps, int[] palette)
            throws IOException {
        Document read;
        synchronized (documents) {
            Key key = new Key(document, IntBuffer.wrap(palette));
            read = documents.get(key);
            if (read == null) {
                List<CgSvgScanner.Tag> tags = CgSvgScanner.scan(text(bytes.get(), palette));
                read = new Document(CgSvgResolver.over(tags), viewBox(tags, upem));
                documents.put(key, read);
            }
        }
        CgSvgScene scene = read.elements().element("glyph" + glyphId, steps);
        return scene == null ? null : new CgSvgScene(scaled(scene.nodes(), read.viewBox()), upem, upem);
    }

    /** How the root's {@code viewBox}, where it has one, maps onto the em. */
    private static CgSvgTransform viewBox(List<CgSvgScanner.Tag> tags, int upem) {
        for (CgSvgScanner.Tag tag : tags) {
            if (!tag.name().equals("svg")) continue;
            String[] box = tag.get("viewBox").trim().split("[\\s,]+");
            if (box.length != 4) break;
            try {
                float x = Float.parseFloat(box[0]), y = Float.parseFloat(box[1]);
                float w = Float.parseFloat(box[2]), h = Float.parseFloat(box[3]);
                if (w <= 0f || h <= 0f) break;
                float scale = Math.min(upem / w, upem / h);
                return new CgSvgTransform(scale, 0f, 0f, scale, -x * scale, -y * scale);
            } catch (NumberFormatException e) {
                break;
            }
        }
        return CgSvgTransform.IDENTITY;
    }

    private static List<CgSvgScene.Node> scaled(List<CgSvgScene.Node> nodes, CgSvgTransform by) {
        if (by == CgSvgTransform.IDENTITY) return nodes;
        return nodes.stream().map(node -> new CgSvgScene.Node(
                node.contours().stream().map(c -> new CgSvgPath.Polyline(c.points().stream()
                        .map(p -> new float[] {by.applyX(p[0], p[1]), by.applyY(p[0], p[1])}).toList(), c.closed()))
                        .toList(),
                node.fill() == null ? null : new CgSvgScene.Fill(scaled(node.fill().paint(), by), node.fill().evenOdd()),
                node.stroke() == null ? null : new CgSvgScene.Stroke(scaled(node.stroke().paint(), by),
                        node.stroke().halfWidth() * by.lengthScale(), node.stroke().cap()),
                null, node.id())).toList();
    }

    private static CgSvgScene.Paint scaled(CgSvgScene.Paint paint, CgSvgTransform by) {
        if (!(paint instanceof CgSvgScene.Gradient g)) return paint;
        return new CgSvgScene.Gradient(g.gradient(), g.transform().then(by), g.alpha(), g.argb(), g.currentColor());
    }

    private static String text(byte[] document, int[] palette) throws IOException {
        byte[] bytes = document;
        if (document.length > 2 && (document[0] & 255) == 0x1F && (document[1] & 255) == 0x8B) {
            try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(document))) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                for (int n; (n = in.read(chunk)) > 0; ) {
                    if (out.size() + n > MAX_BYTES) throw new IOException("an SVG glyph document over " + MAX_BYTES + " bytes");
                    out.write(chunk, 0, n);
                }
                bytes = out.toByteArray();
            }
        }
        String svg = new String(bytes, StandardCharsets.UTF_8);
        Matcher vars = PALETTE_VAR.matcher(svg);
        if (!vars.find()) return svg;
        StringBuilder out = new StringBuilder();
        do {
            int index = vars.group(1).length() > 4 ? Integer.MAX_VALUE : Integer.parseInt(vars.group(1));
            String colour = index < palette.length ? hex(palette[index])
                    : vars.group(2) == null ? "#000000" : vars.group(2).trim();
            vars.appendReplacement(out, Matcher.quoteReplacement(colour));
        } while (vars.find());
        vars.appendTail(out);
        return out.toString();
    }

    private static String hex(int argb) {
        return String.format("#%06x%02x", argb & 0xFFFFFF, argb >>> 24);
    }

    /**
     * The glyph ranges the {@code SVG} table's document index names, first and last in turn: what says a glyph has a
     * document without copying one.
     */
    static int[] ranges(CgFontData data) {
        int tag = Sfnt.tag("SVG ");
        ByteBuffer table;
        try {
            table = (data.file() != null ? Sfnt.readTables(data.file(), data.faceIndex(), tag)
                    : Sfnt.readTables(data.bytes(), tag)).get(tag);
        } catch (IOException e) {
            return new int[0];
        }
        if (table == null || table.limit() < 12) return new int[0];
        long index = table.getInt(2) & 0xFFFFFFFFL;
        if (index + 2 > table.limit()) return new int[0];
        int entries = table.getShort((int) index) & 0xFFFF;
        entries = (int) Math.min(entries, (table.limit() - index - 2) / 12);
        int[] ranges = new int[entries * 2];
        for (int i = 0; i < entries; i++) {
            int at = (int) index + 2 + i * 12;
            ranges[i * 2] = table.getShort(at) & 0xFFFF;
            ranges[i * 2 + 1] = table.getShort(at + 2) & 0xFFFF;
        }
        return ranges;
    }

    /** Which of {@code ranges}, which the table keeps sorted, holds {@code glyphId}: its document's place, or -1. */
    static int document(int[] ranges, int glyphId) {
        int low = 0, high = ranges.length / 2 - 1;
        while (low <= high) {
            int mid = low + high >>> 1;
            if (glyphId < ranges[mid * 2]) high = mid - 1;
            else if (glyphId > ranges[mid * 2 + 1]) low = mid + 1;
            else return mid;
        }
        return -1;
    }

    /** Segments per quarter turn of a round join or cap. */
    private static final int ROUND_STEPS = 12;

    /**
     * {@code scene} (font units, y down) for an em of {@code emPx}, its top-left at {@code left, top} pixels, as what
     * the GPU draws; {@code foreground} paints what asks for the text's colour. Drop shadows are not drawn.
     */
    @Nullable
    static CgPaintProgram compile(CgSvgScene scene, int upem, int emPx, int left, int top, int width, int height,
                                  int foreground) {
        float scale = emPx / (float) upem;
        CgSvgTransform toPixels = new CgSvgTransform(scale, 0f, 0f, scale, -left, top);
        CgPaintProgram.Builder out = new CgPaintProgram.Builder(width, height);
        for (CgSvgScene.Node node : scene.nodes()) {
            if (node.fill() != null) {
                trace(out, node.contours(), toPixels);
                out.pushClip(node.fill().evenOdd());
                paint(out, node.fill().paint(), toPixels, foreground);
                out.popClip();
            }
            CgSvgScene.Stroke stroke = node.stroke();
            if (stroke != null) {
                trace(out, CgSvgStroker.outline(node.contours(), stroke.halfWidth(), stroke.cap(), ROUND_STEPS), toPixels);
                out.pushClip(false);
                paint(out, stroke.paint(), toPixels, foreground);
                out.popClip();
            }
        }
        return out.build();
    }

    private static void trace(CgPaintProgram.Builder out, List<CgSvgPath.Polyline> contours, CgSvgTransform toPixels) {
        for (CgSvgPath.Polyline contour : contours) {
            boolean first = true;
            for (float[] point : contour.points()) {
                float x = toPixels.applyX(point[0], point[1]), y = toPixels.applyY(point[0], point[1]);
                if (first) out.moveTo(x, y);
                else out.lineTo(x, y);
                first = false;
            }
            out.close();
        }
    }

    private static void paint(CgPaintProgram.Builder out, CgSvgScene.Paint paint, CgSvgTransform toPixels,
                              int foreground) {
        if (!(paint instanceof CgSvgScene.Gradient gradient)) {
            out.solid(paint.currentColor() ? foreground : paint instanceof CgSvgScene.Solid s ? s.argb() : 0);
            return;
        }
        CgSvgTransform m = gradient.transform().then(toPixels);
        float det = m.a() * m.d() - m.b() * m.c();
        if (Math.abs(det) < 1e-12f) return;
        CgSvgGradient ramp = gradient.gradient();
        float[] axis = ramp.effectiveAxis(null);
        float dx = axis[2] - axis[0], dy = axis[3] - axis[1];
        if (ramp.colours().length == 0 || (!ramp.radial() && dx * dx + dy * dy < 1e-9f)) {
            int argb = ramp.colourAt(0f);
            out.solid(Math.round((argb >>> 24) * gradient.alpha()) << 24 | argb & 0xFFFFFF);
            return;
        }
        float[][] colours = new float[ramp.colours().length][];
        for (int i = 0; i < colours.length; i++) {
            colours[i] = CgPaintCompiler.rgba(ramp.colours()[i]);
            colours[i][3] *= gradient.alpha();
        }
        int extend = ramp.spread() == CgSvgGradient.SPREAD_REPEAT ? HBPaintList.EXTEND_REPEAT
                : ramp.spread() == CgSvgGradient.SPREAD_REFLECT ? HBPaintList.EXTEND_REFLECT : HBPaintList.EXTEND_PAD;
        float[] inverse = {m.d() / det, -m.b() / det, -m.c() / det, m.a() / det, m.e(), m.f()};
        if (ramp.radial()) {
            out.gradient(CgPaintProgram.CIRCLE, extend, inverse,
                    new float[] {axis[0], axis[1], Math.max(1e-6f, dx)}, ramp.offsets(), colours);
        } else {
            out.gradient(CgPaintProgram.LINEAR, extend, inverse, new float[] {axis[0], axis[1], dx, dy},
                    ramp.offsets(), colours);
        }
    }

    /** Draws {@code scene} (font units, y down) for an em of {@code emPx}, its top-left at {@code left, top} pixels. */
    static byte[] draw(CgSvgScene scene, int upem, int emPx, int left, int top, int width, int height, int foreground) {
        float scale = emPx / (float) upem;
        return CgSvgRaster.draw(scene, new CgSvgTransform(scale, 0f, 0f, scale, -left, top), width, height, foreground);
    }
}
