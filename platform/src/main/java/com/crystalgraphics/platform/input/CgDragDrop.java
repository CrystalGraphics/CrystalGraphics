package com.crystalgraphics.platform.input;

import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.platform.CgService;

import java.util.List;
import java.util.Map;

/**
 * Drag and drop between the game's window and other programs, in the formats of {@link CgClipboard}. Hand
 * {@link #watch} a {@link Target}, and it is told what is over the window and what was let go there; {@link #start}
 * drags content out.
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
 * CgDragDrop.pump();                                       // once a frame while watching
 * CgDragDrop.watch(null);                                  // stop
 * }</pre>
 *
 * <p>Dragging out, when the user has pressed and moved on something that can leave:</p>
 *
 * <pre>{@code
 * Map<String, byte[]> forms = Collections.singletonMap(CgClipboard.FILES, uris);
 * int done = CgDragDrop.start(forms, CgDragDrop.COPY, this::drawFrame);     // returns when the button is let go
 * }</pre>
 *
 * <ul>
 *   <li>Nothing arrives, and {@link #start} answers {@link #NONE}, unless a desktop library filled {@link #HOST}: the
 *       window toolkits can't do this alone, and the library does it on Windows and X11.</li>
 *   <li>Without {@link #pump} nothing arrives on X11.</li>
 *   <li>One target per window: watching replaces the one before.</li>
 *   <li>Call them on the thread that pumps the window's events; the target is called there too.</li>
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

        /** Calls the target with what has arrived, where the system doesn't call it by itself. */
        default void pump() {
        }

        /** Drags the forms out, holding the calling thread until the button is let go. */
        default int start(Map<String, byte[]> forms, int allowed, Runnable during) {
            return CgDragDrop.NONE;
        }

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

    /** Hands over what has arrived. Once a frame; it costs next to nothing with no drag. */
    public static void pump() {
        CgPlatform.get(HOST).pump();
    }

    /**
     * Drags {@code forms} out of the window, the best first, and answers what the receiver did with them. Call it with
     * the button down; {@code during} runs while it is held, for the window to keep drawing.
     */
    public static int start(Map<String, byte[]> forms, int allowed, Runnable during) {
        return CgPlatform.get(HOST).start(forms, allowed, during);
    }
}
