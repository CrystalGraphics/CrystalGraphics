package com.crystalgraphics.svg;

import java.util.logging.Logger;

/** The engine's warnings: one line each, {@code {}} replaced by the arguments in order. */
public final class SvgLog {

    private static final Logger LOGGER = Logger.getLogger("crystalgraphics.svg");

    private SvgLog() {
    }

    /** Logs a warning; {@code {}} takes the next argument. */
    public static void warn(String format, Object... arguments) {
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
