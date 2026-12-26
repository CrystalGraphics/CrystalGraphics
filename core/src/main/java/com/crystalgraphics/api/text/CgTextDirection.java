package com.crystalgraphics.api.text;

/**
 * Overall paragraph direction for BiDi analysis.
 */
public enum CgTextDirection {
    /** Auto-detect via the first strong character, left to right where there is none — today's default behavior. */
    AUTO,
    LTR,
    RTL
}
