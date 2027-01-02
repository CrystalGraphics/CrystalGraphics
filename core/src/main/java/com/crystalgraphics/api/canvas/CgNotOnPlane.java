package com.crystalgraphics.api.canvas;

/**
 * A painting on a plane asked for what only a flat picture has: a layer, a backdrop filter or a blend mode.
 * {@code CgCanvasComponent} catches it and paints into a picture instead.
 */
public final class CgNotOnPlane extends RuntimeException {

    public CgNotOnPlane(String what) {
        super(what + " has no form on a plane", null, false, false);
    }
}
