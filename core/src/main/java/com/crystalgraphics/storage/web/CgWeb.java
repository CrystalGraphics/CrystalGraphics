package com.crystalgraphics.storage.web;

/**
 * What a web file is fetched as, which sets its size cap and whether it may arrive compressed.
 *
 * <pre>{@code
 * long cap = CgWeb.Kind.IMAGE.maxBytes();      // 16 MB
 * }</pre>
 */
public final class CgWeb {

    /** What is fetched. */
    public enum Kind {
        IMAGE(16 << 20, false),
        STYLESHEET(2 << 20, true),
        FONT(8 << 20, true),
        DATA(8 << 20, true);

        private final int maxBytes;
        private final boolean compressed;

        Kind(int maxBytes, boolean compressed) {
            this.maxBytes = maxBytes;
            this.compressed = compressed;
        }

        /** The largest body taken, after any compression is undone. */
        public int maxBytes() {
            return maxBytes;
        }

        /** Whether gzip and deflate are asked for: an image is compressed already. */
        public boolean compressed() {
            return compressed;
        }
    }

    private CgWeb() {
    }
}
