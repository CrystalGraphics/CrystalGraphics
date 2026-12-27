package com.crystalgraphics.svg;

import java.util.logging.Logger;

/** The engine's warnings: one line each, {@code {}} replaced by the arguments in order. */
public final class SvgLog {

    private static final Logger LOGGER = Logger.getLogger("crystalgraphics.svg");

    private static final ThreadLocal<Integer> QUIET = ThreadLocal.withInitial(() -> 0);

    private SvgLog() {
    }

    /** Until closed, this thread's warnings go nowhere: {@code try (SvgLog.Quiet ignored = SvgLog.quiet()) { ... }}. */
    public static Quiet quiet() {
        QUIET.set(QUIET.get() + 1);
        return () -> QUIET.set(QUIET.get() - 1);
    }

    /** What {@link #quiet} gives back. */
    public interface Quiet extends AutoCloseable {
        @Override
        void close();
    }

    /** Logs a warning; {@code {}} takes the next argument. */
    public static void warn(String format, Object... arguments) {
        if (QUIET.get() > 0) return;
        StringBuilder out = new StringBuilder();
        int next = 0;
        for (int i = 0; i < format.length(); i++) {
            if (format.startsWith("{}", i) && next < arguments.length) {
                out.append(arguments[next++]);
                i++;
            } else {
                out.append(format.charAt(i));
            }
        }
        LOGGER.warning(out.toString());
    }
}
