package com.crystalgraphics.svg;

/**
 * {@code <title>}, {@code <desc>} and {@code <metadata>}: words about a picture, never drawn. A {@code title} is
 * what a reader of the document would name the {@code svg} by.
 *
 * <pre>{@code
 * svg.append(SvgInfo.title("A gold ring"));
 * }</pre>
 */
public final class SvgInfo extends SvgTypedNode<SvgInfo> {

    private final String text;

    private SvgInfo(String tag, String text) {
        super(tag);
        this.text = text;
    }

    /** A {@code <title>}: a host shows it as the tooltip of what it is in. */
    public static SvgInfo title(String text) {
        return new SvgInfo("title", text);
    }

    /** A {@code <desc>}: a description, never drawn. */
    public static SvgInfo desc(String text) {
        return new SvgInfo("desc", text);
    }

    /** A {@code <metadata>}, never drawn. */
    public static SvgInfo metadata(String text) {
        return new SvgInfo("metadata", text);
    }

    /** What it says. */
    public String text() {
        return text;
    }

    @Override
    public boolean drawn() {
        return false;
    }
}
