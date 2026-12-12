package com.crystalgraphics.svg;


/**
 * {@code <title>}, {@code <desc>} and {@code <metadata>}: words about a picture, never drawn. A {@code title} is
 * what a reader of the document would name the {@code svg} by.
 *
 * <pre>{@code
 * svg.append(SvgInfo.title("A gold ring"));
 * }</pre>
 */
public final class SvgInfo extends SvgNode {

    private final String text;

    private SvgInfo(String tag, String text) {
        super(tag);
        this.text = text;
    }

    public static SvgInfo title(String text) {
        return new SvgInfo("title", text);
    }

    public static SvgInfo desc(String text) {
        return new SvgInfo("desc", text);
    }

    public static SvgInfo metadata(String text) {
        return new SvgInfo("metadata", text);
    }

    public String text() {
        return text;
    }
}
