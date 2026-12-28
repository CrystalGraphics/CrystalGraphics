package com.crystalgraphics.platform.input;

import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.platform.CgService;

import java.util.List;

/**
 * Drags from other programs, in the formats of {@link CgClipboard}. A window toolkit calls a {@link Target} for what is
 * dragged over its window; a UI is one:
 *
 * <pre>{@code
 * CgDragDrop.watch(viewport);                     // take what is dragged over the window; null to stop
 *
 * CgDragDrop.Target target = viewport;            // what the toolkit then calls
 * int effect = target.over(drag);                 // what a drop there would do
 * if (effect != CgDragDrop.NONE) target.drop(drag);
 * else target.leave();
 * }</pre>
 *
 * <ul>
 *   <li>Call a target on the thread that pumps the window's events.</li>
 *   <li>An {@link Incoming} is good only inside the call it is handed to.</li>
 * </ul>
 */
public final class CgDragDrop {

    public static final int NONE = 0;
    public static final int COPY = 1;
    public static final int MOVE = 2;
    public static final int LINK = 4;

    /** What is being dragged, and where. */
    public interface Incoming {
        List<String> formats();

        /** The content in {@code format}, or null. Some programs make it only once it is dropped. */
        byte[] read(String format);

        /** In the window's framebuffer pixels, from the left. */
        float x();

        float y();
    }

    /** What takes a window's drops. */
    public interface Target {
        /** The pointer came in or moved: the effect a drop here would have, or {@link #NONE}. */
        int over(Incoming drag);

        /** The drag left, or was let go somewhere this refused. */
        void leave();

        /** The drop, answering what was done. */
        int drop(Incoming drag);
    }

    /** A window toolkit that can take drops. */
    public interface Host {
        /** Hands the window's drags to {@code target} from now on, or to nobody when null. */
        void watch(Target target);

        Host NONE = new Host() {
            @Override public void watch(Target target) { }
        };
    }

    /** The slot a toolkit fills. */
    public static final CgService<Host> HOST = CgService.of("crystalgraphics:drag-drop", Host.NONE);

    private CgDragDrop() {
    }

    /** Takes the window's drops with {@code target}, replacing any before it; null to take none. Client thread. */
    public static void watch(Target target) {
        CgPlatform.get(HOST).watch(target);
    }
}
