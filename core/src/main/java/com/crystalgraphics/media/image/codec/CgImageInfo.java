package com.crystalgraphics.media.image.codec;

/**
 * What a picture's header says, read without decoding a pixel.
 *
 * <pre>{@code
 * CgImageInfo info = CgImageCodecs.info(bytes, CgDecodeRequest.of("flame.gif"));
 * if (info.animated()) label.setText(info.width() + "x" + info.height() + ", " + info.frames() + " frames");
 * }</pre>
 *
 * <p>A file can lie here: what is decoded is checked against the caps again.</p>
 *
 * @param frames    how many the file says it holds, at least 1
 * @param loopCount how many times it plays, {@code 0} forever; 1 for a still
 * @param hotspotX  where a cursor file says it points, from the picture's left; -1 for every other picture
 * @param hotspotY  the same from the top
 */
public record CgImageInfo(CgImageFormat format, int width, int height, int frames, int loopCount,
                          int hotspotX, int hotspotY) {

    /** A picture with no hotspot. */
    public CgImageInfo(CgImageFormat format, int width, int height, int frames, int loopCount) {
        this(format, width, height, frames, loopCount, -1, -1);
    }

    public boolean animated() {
        return frames > 1;
    }
}
