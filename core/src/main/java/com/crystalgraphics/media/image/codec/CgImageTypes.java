package com.crystalgraphics.media.image.codec;

import com.crystalgraphics.media.image.codec.CgImageFormat;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Which names and MIME types are pictures: every format {@link CgImageFormat} reads, and SVG. Ask here rather than
 * listing extensions, so a format added to the engine works everywhere at once.
 *
 * <pre>{@code
 * CgImageTypes.isPicture("photo.avif");          // true
 * CgImageTypes.isPictureType("image/svg+xml");   // true: data: URLs, <source type>, image-set()'s type()
 * CgImageTypes.mimeType("photo.jpg");            // "image/jpeg"
 * dialog.filter("Pictures", CgImageTypes.globs());
 * }</pre>
 *
 * <p>This goes by names. What a file really holds is {@link CgImageFormat#sniff}'s to say.</p>
 */
public final class CgImageTypes {

    private static final String SVG = "svg";
    private static final String SVG_TYPE = "image/svg+xml";
    private static final List<String> EXTENSIONS = extensionList();
    private static final String NAMES = nameList();
    private static final String ACCEPT = acceptList();

    private CgImageTypes() {
    }

    public static boolean isSvg(String name) {
        return name.regionMatches(true, name.length() - 4, ".svg", 0, 4);
    }

    /** Whether {@code name}, a file name or path, ends in a picture's extension. */
    public static boolean isPicture(String name) {
        return mimeType(name) != null;
    }

    /** The MIME type {@code name}'s extension says, or null where it is not a picture's. */
    @Nullable
    public static String mimeType(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? null : mimeTypeOfExtension(name.substring(dot + 1));
    }

    /** As {@link #mimeType}, for an extension with no dot. */
    @Nullable
    public static String mimeTypeOfExtension(String extension) {
        if (extension.equalsIgnoreCase(SVG)) return SVG_TYPE;
        CgImageFormat format = CgImageFormat.ofExtension(extension);
        return format == null ? null : format.mimeTypes().get(0);
    }

    public static boolean isPictureType(String mimeType) {
        String lower = mimeType.toLowerCase(Locale.ROOT);
        if (lower.equals(SVG_TYPE)) return true;
        for (CgImageFormat format : CgImageFormat.values()) if (format.mimeTypes().contains(lower)) return true;
        return false;
    }

    /** Every picture extension, lower case and without the dot, {@code svg} last. */
    public static List<String> extensions() {
        return EXTENSIONS;
    }

    /** For a file dialog's filter: {@code "*.png;*.apng;*.jpg;..."}. */
    public static String globs() {
        return "*." + String.join(";*.", EXTENSIONS);
    }

    /** For a person to read: {@code "PNG, JPEG, ... or SVG"}. */
    public static String names() {
        return NAMES;
    }

    /** The {@code Accept} header of a request for a picture the engine decodes, which SVG is not. */
    public static String accept() {
        return ACCEPT;
    }

    private static List<String> extensionList() {
        List<String> all = new ArrayList<>();
        for (CgImageFormat format : CgImageFormat.values()) all.addAll(format.extensions());
        all.add(SVG);
        return List.copyOf(all);
    }

    private static String nameList() {
        StringBuilder names = new StringBuilder();
        for (CgImageFormat format : CgImageFormat.values()) {
            if (names.length() > 0) names.append(", ");
            names.append(format.title());
        }
        return names.append(" or SVG").toString();
    }

    private static String acceptList() {
        StringBuilder accept = new StringBuilder();
        for (CgImageFormat format : CgImageFormat.values()) accept.append(format.mimeTypes().get(0)).append(',');
        return accept.append("*/*;q=0.5").toString();
    }
}
