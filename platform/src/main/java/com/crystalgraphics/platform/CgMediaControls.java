package com.crystalgraphics.platform;

/**
 * The operating system's media controls: the keyboard's play/pause key, and the card it shows for what is playing.
 *
 * <p>One thing owns them at a time. Show it when it changes, and take what was pressed once a frame:</p>
 *
 * <pre>{@code
 * CgMediaControls.show(new CgMediaControls.Showing("Intro.mp4", "", true, 12.5, 90));
 * CgMediaControls.artwork(png);                         // a picture for the card; null takes it away
 * for (CgMediaControls.Press press; (press = CgMediaControls.poll()) != null; ) {
 *     if (press.button() == CgMediaControls.PAUSE) player.pause();
 *     if (press.button() == CgMediaControls.SEEK) player.seek(press.position());
 * }
 * CgMediaControls.clear();                              // nothing left to control
 * CgMediaControls.keepAwake(CgMediaControls.Wake.DISPLAY);   // while a film is watched; NOT after
 * }</pre>
 *
 * <ul>
 *   <li>Call from any thread, one at a time.</li>
 *   <li>{@link #show} talks to another process: never every frame.</li>
 *   <li>Nothing happens on a dedicated server, in a test, and where there is no desktop library. macOS and Linux are
 *       written and untested, and show no picture.</li>
 *   <li>CrystalGUI's players use this themselves.</li>
 * </ul>
 */
public final class CgMediaControls {

    public static final int PLAY = 1;
    public static final int PAUSE = 2;
    public static final int STOP = 3;
    public static final int SEEK = 4;

    /**
     * @param position in seconds
     * @param duration in seconds; 0 or less for no seek bar, as for a live stream
     */
    public record Showing(String title, String artist, boolean playing, double position, double duration) {
    }

    /** @param position where to, in seconds, for {@link #SEEK} */
    public record Press(int button, double position) {
    }

    /** How awake to keep the machine: as it pleases, from sleeping, or its screen on too. */
    public enum Wake {
        NOT, SYSTEM, DISPLAY
    }

    /** What a desktop library answers. */
    public interface Host {
        void show(Showing showing);

        void artwork(byte[] image);

        void clear();

        Press poll();

        default void keepAwake(Wake wake) {
        }

        Host NONE = new Host() {
            @Override public void show(Showing showing) { }
            @Override public void artwork(byte[] image) { }
            @Override public void clear() { }
            @Override public Press poll() { return null; }
        };
    }

    public static final CgService<Host> HOST = CgService.of("crystalgraphics:media-controls", Host.NONE);

    private CgMediaControls() {
    }

    public static void show(Showing showing) {
        CgPlatform.get(HOST).show(showing);
    }

    /**
     * The card's picture, as a PNG or JPEG file, or null for none. Kept as the title changes: take it away when what
     * plays changes.
     */
    public static void artwork(byte[] image) {
        CgPlatform.get(HOST).artwork(image);
    }

    /** Holds until asked otherwise. */
    public static void keepAwake(Wake wake) {
        CgPlatform.get(HOST).keepAwake(wake);
    }

    public static void clear() {
        CgPlatform.get(HOST).clear();
    }

    /** The oldest press not yet taken, or null. */
    public static Press poll() {
        return CgPlatform.get(HOST).poll();
    }
}
