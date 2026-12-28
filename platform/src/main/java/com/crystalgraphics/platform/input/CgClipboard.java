package com.crystalgraphics.platform.input;

import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.platform.CgService;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The system clipboard: text, and other forms by MIME name, through the window toolkit the host runs on.
 *
 * <pre>{@code
 * CgClipboard.set(selection);
 * String pasted = CgClipboard.get();   // "" when it holds no text
 * }</pre>
 *
 * A copy can carry several forms at once, so each program takes the one it understands:
 *
 * <pre>{@code
 * Map<String, byte[]> forms = new LinkedHashMap<>();
 * forms.put(CgClipboard.HTML, "<b>Five</b> fangs".getBytes(StandardCharsets.UTF_8));
 * forms.put(CgClipboard.TEXT, "Five fangs".getBytes(StandardCharsets.UTF_8));
 * CgClipboard.write(forms);
 *
 * if (CgClipboard.formats().contains(CgClipboard.HTML)) {
 *     byte[] html = CgClipboard.read(CgClipboard.HTML);
 * }
 * }</pre>
 *
 * Provided by the toolkit, once, from its client install:
 *
 * <pre>{@code
 * CgPlatform.provide(CgClipboard.HOST, ClipboardGlfw.of(window));
 * }</pre>
 *
 * <ul>
 *   <li>A toolkit that only carries text offers {@link #TEXT} alone, and a write keeps only that form.</li>
 *   <li>{@link #get} is never null: an empty clipboard, or one holding no text, is {@code ""}.</li>
 *   <li>Without a toolkit (a dedicated server, a test) it holds nothing and a write is dropped.</li>
 *   <li>Client thread: a toolkit reaches its clipboard where it polls. From another thread, hop with core's
 *       {@code CgHostThread}: {@code CgHostThread.CLIENT.run(() -> CgClipboard.set(text))}, and
 *       {@code CgHostThread.CLIENT.call(CgClipboard::get).then(paste)} for a read, answered on the asking thread.</li>
 * </ul>
 */
public final class CgClipboard {

    /** What a window toolkit answers. One class per toolkit: {@code ClipboardGlfw}, {@code ClipboardLwjgl2}, {@code ClipboardSdl}. */
    public interface Host {
        /** The clipboard's text, {@code ""} where it holds none. */
        String get();

        /** Puts {@code text} on the clipboard. */
        void set(String text);

        /** What the clipboard holds, without reading it where the toolkit can tell. */
        default List<String> formats() {
            List<String> formats = new ArrayList<>(1);
            String text = get();
            if (text != null && !text.isEmpty()) formats.add(TEXT);
            return formats;
        }

        /** The content in {@code format}, or null where there is none. */
        default byte[] read(String format) {
            if (!TEXT.equals(format)) return null;
            String text = get();
            return text == null || text.isEmpty() ? null : text.getBytes(StandardCharsets.UTF_8);
        }

        /** Replaces the clipboard with {@code forms}, the best first. */
        default void write(Map<String, byte[]> forms) {
            byte[] text = forms.get(TEXT);
            if (text != null) set(new String(text, StandardCharsets.UTF_8));
        }

        /** A number that changes with the content, or -1 where the toolkit has none. */
        default long sequence() {
            return -1;
        }

        Host NONE = new Host() {
            @Override public String get() { return ""; }
            @Override public void set(String text) { }
        };
    }

    /** UTF-8 text. */
    public static final String TEXT = "text/plain";
    /** A UTF-8 HTML fragment. */
    public static final String HTML = "text/html";
    /** A PNG file's bytes. */
    public static final String PNG = "image/png";
    /** UTF-8 SVG markup. */
    public static final String SVG = "image/svg+xml";
    /** Files and folders, as {@code file:} URIs, one a line. */
    public static final String FILES = "text/uri-list";
    /** A picture's pixels: width and height as little-endian ints, then RGBA rows from the top. */
    public static final String BITMAP = "image/x-cg-bitmap";
    /** Present where the {@link #FILES} were cut and should be moved. Its bytes are empty. */
    public static final String CUT = "application/x-cg-cut";

    /** The slot a toolkit fills. */
    public static final CgService<Host> HOST = CgService.of("crystalgraphics:clipboard", Host.NONE);

    private CgClipboard() {
    }

    /** The clipboard's text, {@code ""} where it holds none. */
    public static String get() {
        String text = CgPlatform.get(HOST).get();
        return text == null ? "" : text;
    }

    /** Puts {@code text} on the clipboard. */
    public static void set(String text) {
        CgPlatform.get(HOST).set(text);
    }

    /** What the clipboard holds. */
    public static List<String> formats() {
        return CgPlatform.get(HOST).formats();
    }

    /** The content in {@code format}, or null where there is none. */
    public static byte[] read(String format) {
        return CgPlatform.get(HOST).read(format);
    }

    /** Replaces the clipboard with every form at once, the best first. */
    public static void write(Map<String, byte[]> forms) {
        CgPlatform.get(HOST).write(forms);
    }

    /** A number that changes whenever the content does, or -1 where the toolkit can't tell. */
    public static long sequence() {
        return CgPlatform.get(HOST).sequence();
    }
}
