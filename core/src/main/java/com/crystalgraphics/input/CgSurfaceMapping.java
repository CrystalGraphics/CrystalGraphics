package com.crystalgraphics.input;

/**
 * Between the pixels of a surface and of one inside it. Read every time it is used, so it follows a window that moves
 * or a panel the camera turns past.
 *
 * <pre>{@code
 * CgSurfaceMapping window = CgSurfaceMapping.offset(() -> left, () -> top);
 * out.child(application, window);
 * }</pre>
 *
 * <p>{@link #in} answers outside the inner surface's edges too: a held button is followed there.</p>
 */
public interface CgSurfaceMapping {

    /** Both the same pixels. */
    CgSurfaceMapping SAME = new CgSurfaceMapping() {
        @Override
        public boolean in(float x, float y, float[] out) {
            out[0] = x;
            out[1] = y;
            return true;
        }

        @Override
        public boolean out(float x, float y, float[] out) {
            return in(x, y, out);
        }
    };

    /** The outer point ({@code x}, {@code y}) in the inner surface's pixels; false where it has none, as a plane edge on. */
    boolean in(float x, float y, float[] out);

    /** The inner point in the outer surface's pixels, for a text caret; false where it has none. */
    boolean out(float x, float y, float[] out);
}
