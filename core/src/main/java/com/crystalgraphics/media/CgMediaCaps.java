package com.crystalgraphics.media;

import com.crystalgraphics.media.image.codec.CgImageCaps;
import com.crystalgraphics.variable.CgVar;

/**
 * How large a sound or video may be before it is refused. Who the file is from decides it.
 *
 * <pre>{@code
 * CgMediaCaps caps = CgMediaCaps.forPath(url);                   // as CgMedia.open applies them
 * CgDemuxer file = CgFfmpegDemuxer.open(source, caps);           // strict, without the argument
 * }</pre>
 *
 * <ul>
 *   <li>A file over them fails as it opens, and its player raises {@code error}.</li>
 *   <li>Length is not capped: a file is read as it plays, whatever it lasts.</li>
 *   <li>The strict limits come from the {@code crystalgraphics.media.maxPixels} and {@code .maxStreams}
 *       variables.</li>
 * </ul>
 */
public record CgMediaCaps(int maxSide, long maxPixels, int maxStreams) {

    private static final CgVar.Int MAX_PIXELS = CgVar.integer("crystalgraphics.media.maxPixels", 4096 * 2304, 1,
            Integer.MAX_VALUE, "The most pixels a frame of a video from a server or the web may have.");
    private static final CgVar.Int MAX_STREAMS = CgVar.integer("crystalgraphics.media.maxStreams", 16, 1, 64,
            "The most tracks a media file from a server or the web may have.");

    /** This app's and this computer's files: up to 8K. */
    public static CgMediaCaps local() {
        return new CgMediaCaps(8192, 8192L * 4352, 64);
    }

    /** A file from anyone else. */
    public static CgMediaCaps strict() {
        return new CgMediaCaps(8192, MAX_PIXELS.get(), MAX_STREAMS.get());
    }

    /** {@link #strict()} for what is from outside ({@link CgImageCaps#fromOutside}), else {@link #local()}. */
    public static CgMediaCaps forPath(String path) {
        return CgImageCaps.fromOutside(path) ? strict() : local();
    }
}
