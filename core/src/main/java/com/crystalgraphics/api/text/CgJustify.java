package com.crystalgraphics.api.text;

/** CSS {@code text-justify}: where a justified line takes its extra room. */
public enum CgJustify {
    /** At spaces, and between Chinese and Japanese characters. */
    AUTO,
    /** At spaces alone. */
    INTER_WORD,
    /** Between every character. */
    INTER_CHARACTER,
    /** Nowhere: the line starts like any other. */
    NONE
}
