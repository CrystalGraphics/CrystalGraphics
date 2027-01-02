package com.crystalgraphics.api.canvas;

import com.crystalgraphics.render.draw.CgDrawChunk;
import com.crystalgraphics.render.graph.CgRecording;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/*
 * What a portable paint chunk keeps: its runs of draws with the layers and glass between them, and while it is being
 * taken, what has landed since the last cut.
 */
final class CgChunkParts {

    /* What one entry does when replayed */
    abstract static class Entry {
    }

    static final class Segment extends Entry {
        final CgPaintChunk chunk;

        Segment(CgPaintChunk chunk) {
            this.chunk = chunk;
        }
    }

    /* The canvas state a layer or a pane was made under, its table entries carried by a chunk that draws nothing */
    static final class State {
        final CgPaintChunk names = new CgPaintChunk();
        int clip;
        float a, b, c, d, tx, ty, opacity, intensity;
        float clipX0, clipY0, clipX1, clipY1, cullX0, cullY0, cullX1, cullY1;
        boolean clipIsRect;
    }

    /* A layer's opening; its settings are read from it as it closes */
    static final class Open extends Entry {
        final State state;
        CgCanvasLayer settings;

        Open(State state) {
            this.state = state;
        }
    }

    static final class Next extends Entry {
    }

    static final class Close extends Entry {
    }

    static final class Pane extends Entry {
        final State state;
        final CgCanvasBox box;

        Pane(State state, CgCanvasBox box) {
            this.state = state;
            this.box = box;
        }
    }

    final List<Entry> entries = new ArrayList<>();
    /* Above 0 while what lands is a layer's composite or a pane: the replay makes those itself */
    int quiet;
    @Nullable
    CgPaintChunk.Refusal refusal;
    /* Whether something in it draws otherwise next frame */
    boolean changing;
    /* The recorder's passes when the segment in progress began, and the canvas's counts at the take's start */
    long passes, live, degraded, playback;

    // While taking: what landed since the last cut, and the state the segment began under
    private final List<CgDrawChunk> drawn = new ArrayList<>();
    private int baseClip, baseNode, baseEffect;

    int baseClip() {
        return baseClip;
    }

    int baseNode() {
        return baseNode;
    }

    int baseEffect() {
        return baseEffect;
    }

    void base(int clip, int node, int effect) {
        baseClip = clip;
        baseNode = node;
        baseEffect = effect;
    }

    void landed(CgDrawChunk chunk) {
        if (quiet == 0) drawn.add(chunk);
    }

    /* Ends the segment in progress, if anything was drawn in it */
    void cut(CgRecording recording, CgCanvas canvas, long passesNow) {
        if (drawn.isEmpty()) return;
        // A layer opens its one pass lazily; a second is something a part does not hold
        if (passesNow - passes > 1) refuse(CgPaintChunk.Refusal.PASS);
        CgPaintChunk chunk = new CgPaintChunk();
        CgPaintChunk.Refusal why = chunk.captureClosed(drawn, recording, baseClip, baseNode, baseEffect, null);
        drawn.clear();
        if (why != CgPaintChunk.Refusal.NONE) {
            refuse(why);
            return;
        }
        canvas.guard(chunk);
        entries.add(new Segment(chunk));
    }

    void refuse(CgPaintChunk.Refusal why) {
        if (refusal == null) refusal = why;
    }

    /* Drops what taking needed */
    void taken() {
        drawn.clear();
    }
}
