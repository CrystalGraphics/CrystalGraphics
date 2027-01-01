package com.crystalgraphics.platform;

/**
 * The operating system's own sounds, at the volume and choice the user set there.
 *
 * <pre>{@code
 * CgSystemSounds.alert();      // what a dialog that blocks a window plays
 * if (!CgSystemSounds.pin(true)) playOurOwn();    // a window pinned; pin(false) for unpinned
 * }</pre>
 *
 * <ul>
 *   <li>Silent where nothing answers the slot: a server, or a system with no native library.</li>
 *   <li>Any thread.</li>
 * </ul>
 */
public final class CgSystemSounds {

    /** What a host with a desktop answers. */
    public interface Host {
        Host NONE = () -> { };

        void alert();

        /** Whether the system has a sound for it, which is then playing. */
        default boolean pin(boolean pinned) {
            return false;
        }
    }

    public static final CgService<Host> HOST = CgService.of("crystalgraphics:system-sounds", Host.NONE);

    private CgSystemSounds() {
    }

    /** The system's alert sound. */
    public static void alert() {
        CgPlatform.get(HOST).alert();
    }

    /** The system's sound for something pinned on top, or let go: false where it has none and nothing played. */
    public static boolean pin(boolean pinned) {
        return CgPlatform.get(HOST).pin(pinned);
    }
}
