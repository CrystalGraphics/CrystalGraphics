package com.crystalgraphics.platform;

/**
 * The picture this computer's operating system shows for a file.
 *
 * <p>By extension, for a file that need not be here, such as one on a server:</p>
 *
 * <pre>{@code
 * CgFileIcons.Picture psd = CgFileIcons.forExtension("psd", 32);   // null where there is no answer
 * }</pre>
 *
 * <p>By path, for a file that has its own, such as a program or a shortcut:</p>
 *
 * <pre>{@code
 * CgFileIcons.Picture game = CgFileIcons.forFile(path, 32);
 * }</pre>
 *
 * <ul>
 *   <li>Callable from any thread, and can take milliseconds: never on the frame thread.</li>
 *   <li>Null on a dedicated server, in a test, and where no desktop library is installed.</li>
 *   <li>A type the system knows nothing of answers its blank page.</li>
 *   <li>CrystalGUI code names an icon {@code system:ext/psd} and draws it as any other.</li>
 * </ul>
 */
public final class CgFileIcons {

    /**
     * RGBA rows from the top, alpha not premultiplied; or, from a theme drawn in SVG, the file's bytes in {@link #svg}
     * and {@link #rgba} null.
     */
    public static final class Picture {
        public final int width;
        public final int height;
        public final byte[] rgba;
        public final byte[] svg;

        public Picture(int width, int height, byte[] rgba) {
            this.width = width;
            this.height = height;
            this.rgba = rgba;
            this.svg = null;
        }

        public Picture(int size, byte[] svg) {
            this.width = size;
            this.height = size;
            this.rgba = null;
            this.svg = svg;
        }
    }

    /** What a desktop library answers. */
    public interface Host {
        Picture forExtension(String extension, int size);

        Picture forFile(String path, int size);

        Host NONE = new Host() {
            @Override public Picture forExtension(String extension, int size) { return null; }
            @Override public Picture forFile(String path, int size) { return null; }
        };
    }

    public static final CgService<Host> HOST = CgService.of("crystalgraphics:file-icons", Host.NONE);

    private CgFileIcons() {
    }

    /** Whether anything could answer. */
    public static boolean isAvailable() {
        return CgPlatform.get(HOST) != Host.NONE;
    }

    /** @param extension without its dot */
    public static Picture forExtension(String extension, int size) {
        return CgPlatform.get(HOST).forExtension(extension, size);
    }

    public static Picture forFile(String path, int size) {
        return CgPlatform.get(HOST).forFile(path, size);
    }
}
