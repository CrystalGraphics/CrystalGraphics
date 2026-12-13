package com.crystalgraphics.api.text;

import java.util.List;

/**
 * Room taken from the sides of a paragraph at certain heights, so that its lines flow round something: CSS's floats.
 *
 * <pre>{@code
 * // a picture 80 wide and 60 tall at the top left: the lines beside it start at 80
 * CgLineShape shape = new CgLineShape(List.of(new CgLineShape.Cut(0f, 60f, 80f, false)));
 * CgTextLayout laid = paragraph.layout(300f, 0f, shape);
 * }</pre>
 */
public record CgLineShape(List<Cut> cuts) {

    /** Nothing cut: every line has the paragraph's whole width. */
    public static final CgLineShape NONE = new CgLineShape(List.of());

    /**
     * {@code width} taken from one side between {@code top} and {@code bottom}, measured from that side of the paragraph.
     */
    public record Cut(float top, float bottom, float width, boolean right) {
    }

    public CgLineShape {
        cuts = List.copyOf(cuts);
    }

    /** What a line from {@code y} to {@code y + height} loses on the left. */
    public float left(float y, float height) {
        return inset(y, height, false);
    }

    /** What it loses on the right. */
    public float right(float y, float height) {
        return inset(y, height, true);
    }

    private float inset(float y, float height, boolean right) {
        float taken = 0f;
        for (int i = 0; i < cuts.size(); i++) {
            Cut cut = cuts.get(i);
            if (cut.right() == right && cut.top() < y + height && cut.bottom() > y) taken = Math.max(taken, cut.width());
        }
        return taken;
    }
}
