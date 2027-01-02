package com.crystalgraphics.input;

/** What points. Each has its own position, hover and held buttons; the keyboard is one. */
public enum CgPointerSource {
    /** The mouse, while it is free. */
    MOUSE,
    /** The centre of the view, while the game holds the mouse. It reaches only surfaces in the world, and never types. */
    CROSSHAIR
}
