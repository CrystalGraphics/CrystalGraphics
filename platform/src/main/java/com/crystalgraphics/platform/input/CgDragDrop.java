package com.crystalgraphics.platform.input;

import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.platform.CgService;

import java.util.List;

/**
 * Drops from other programs onto the game's window: files from a file manager, text or a picture from a browser, in
 * the formats of {@link CgClipboard}. Hand {@link #watch} a {@link Target}, and it is told what is over the window and
 * what was let go there.
 *
 * <pre>{@code
 * CgDragDrop.watch(new CgDragDrop.Target() {
 *     public int over(CgDragDrop.Incoming drag) {          // on every move: what would a drop here do?
 *         return drag.formats().contains(CgClipboard.FILES) ? CgDragDrop.COPY : CgDragDrop.NONE;
 *     }
 *
 *     public int drop(CgDragDrop.Incoming drag) {          // let go: take it, and say what was done
 *         open(drag.read(CgClipboard.FILES), drag.x(), drag.y());
 *         return CgDragDrop.COPY;
 *     }
 *
 *     public void leave() { }
 * });
 *
 * CgDragDrop.watch(null);                                  // stop
 * }</pre>
 *
 * <ul>
 *   <li>Nothing arrives unless a desktop library filled {@link #HOST}: the window toolkits can't do this alone, and the
 *       library takes drops on Windows only.</li>
 *   <li>Incoming drags only. Dragging content out of the window is the library's {@code DesktopDrag.start}.</li>
 *   <li>One target per window: watching replaces the one before.</li>
 *   <li>Call it on the client thread; the target is called there too.</li>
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

        /** The modifier keys held, as {@link CgModifiers} bits: the other program has the keyboard. */
        int modifiers();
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
