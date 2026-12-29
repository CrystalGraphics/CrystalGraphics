package com.crystalgraphics.media.image.codec;

import com.crystalgraphics.media.image.frames.CgImageFrames;

import javax.annotation.Nullable;

/**
 * What a whole decode answers.
 *
 * <pre>{@code
 * CgDecodedImage image = CgImageCodecs.decode(bytes, CgDecodeRequest.of("banner.png"));
 * if (image.problem() != null) LOGGER.warn("banner.png is cut short: {}", image.problem());
 * draw(image.frames().pixels(0), image.frames().width(), image.frames().height());
 * }</pre>
 *
 * @param info    the file's header, at the file's size
 * @param frames  at the size asked for
 * @param problem what cut the picture short, or null: the frames are what it had
 */
public record CgDecodedImage(CgImageInfo info, CgImageFrames frames, @Nullable String problem) {
}
