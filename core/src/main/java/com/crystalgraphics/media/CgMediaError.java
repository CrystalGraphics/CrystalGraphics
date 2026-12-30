package com.crystalgraphics.media;

/**
 * Why a {@link CgMediaPlayer} stopped for good, as the HTML {@code MediaError}.
 *
 * @param message for a log or a developer, not a player
 */
public record CgMediaError(Code code, String message) {

    public enum Code {
        /** The bytes could not be fetched. */
        NETWORK,
        /** A decoder failed part way. */
        DECODE,
        /** Not a media file the engine reads, or no native for this platform. */
        SRC_NOT_SUPPORTED
    }
}
