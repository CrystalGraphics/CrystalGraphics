package com.crystalgraphics.media.image.codec;

import javax.annotation.Nullable;
import java.io.IOException;

/**
 * A picture that cannot be read: not a picture, broken, or over a cap. The message names the file, the format and the
 * reason.
 *
 * <pre>{@code
 * try {
 *     CgDecodedImage image = CgImageCodecs.decode(bytes, CgDecodeRequest.of("avatar.png"));
 * } catch (CgImageException e) {
 *     LOGGER.warn(e.getMessage());   // "avatar.png: PNG: 100000x100000 is over 16384 a side"
 * }
 * }</pre>
 */
public final class CgImageException extends IOException {

    public CgImageException(String name, @Nullable CgImageFormat format, String reason) {
        super(name + ": " + (format == null ? "" : format.title() + ": ") + reason);
    }
}
