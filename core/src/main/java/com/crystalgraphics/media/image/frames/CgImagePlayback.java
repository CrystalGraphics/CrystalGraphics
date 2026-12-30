package com.crystalgraphics.media.image.frames;

import com.crystalgraphics.media.clock.CgMediaTimeline;
import com.crystalgraphics.media.clock.CgTimeSource;
import com.crystalgraphics.media.image.CgImage;
import com.crystalgraphics.settings.CgGraphicsSettings;

/**
 * One file's clock, which every handle and size of it plays by: a {@link CgMediaTimeline} on frame time. It starts the
 * first time a frame is asked for; take it from {@link CgImage#playback()} to control it.
 *
 * <pre>{@code
 * CgImagePlayback playback = image.playback();
 * playback.pause();                 // holds the frame showing
 * playback.seek(1500);              // 1.5 s in, still paused
 * playback.play();                  // on from there
 * playback.restart();               // from the first frame, playing
 * playback.speed(0.25);             // slow motion, from the frame showing
 * }</pre>
 *
 * <ul>
 *   <li>The clock is the file's: pausing a shared picture pauses every drawing of it. For one of your own, make it from
 *       its bytes under its own name ({@code CgImages.of(name, bytes)}).</li>
 *   <li>A material's {@code CG_IMAGE_FRAME_AT} has its own time and ignores this.</li>
 *   <li>A seek in a streamed animation decodes from the nearest frame that needs none before it: a few in a WebP, from the
 *       start in a GIF or an APNG. What was showing stays until it arrives.</li>
 * </ul>
 */
public final class CgImagePlayback extends CgMediaTimeline {

    static {
        // A still frame is never redrawn on its own, so turning the setting on or off says so
        CgGraphicsSettings.ANIMATE_PICTURES.var().onChange(on -> moved());
    }

    /** A clock of its own, for a picture that is not a {@link CgImage}: an emoji, say. */
    public CgImagePlayback() {
        super(CgTimeSource.FRAME);
    }
}
