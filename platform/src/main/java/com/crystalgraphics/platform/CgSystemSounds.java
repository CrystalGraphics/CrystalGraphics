package com.crystalgraphics.platform;

/**
 * The operating system's own sounds, at the volume and choice the user set there.
 *
 * <pre>{@code
 * CgSystemSounds.alert();   // what a dialog that blocks a window plays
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
    }

    public static final CgService<Host> HOST = CgService.of("crystalgraphics:system-sounds", Host.NONE);

    private CgSystemSounds() {
    }

    /** The system's alert sound. */
    public static void alert() {
        CgPlatform.get(HOST).alert();
    }
}
