package com.crystalgraphics.image.codec;

import javax.annotation.Nullable;

/**
 * A picture read a frame at a time, in order, each composited whole: what a streamed animation plays from.
 *
 * <pre>{@code
 * try (CgFrameReader reader = CgImageCodecs.open(bytes, CgDecodeRequest.of("long.webp"))) {
 *     while (reader.next()) {
 *         upload(reader.pixels(), reader.info().width(), reader.info().height());
 *         schedule(reader.durationMs());
 *     }
 * }                                    // open again to play it again: frames build on the ones before
 * }</pre>
 *
 * <p>Not thread safe. {@link #pixels()} is the running canvas: it changes at the next {@link #next()}, so copy what
 * must stay. A broken or short file gives the frames it has and then says why in {@link #problem()}.</p>
 */
public interface CgFrameReader extends AutoCloseable {

    CgImageInfo info();

    /** Decodes the next frame; false when there are no more. */
    boolean next() throws CgImageException;

    /** The current frame: RGBA8, rows top first, straight alpha, at the file's size. */
    byte[] pixels();

    /** How long the current frame shows, as it plays; 0 for a still. */
    int durationMs();

    /** What cut the picture short, or null. */
    @Nullable
    String problem();

    @Override
    void close();
}
