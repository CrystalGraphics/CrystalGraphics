package com.crystalgraphics.media.image.codec;

import java.nio.ByteBuffer;

/**
 * One format's decoder. Callers use {@link CgImageCodecs}, which sniffs the format, holds the caps and picks one.
 *
 * <pre>{@code
 * final class CgTgaCodec implements CgImageCodec {
 *     public CgImageFormat format() { ... }
 *     public CgImageInfo info(byte[] file, CgDecodeRequest request) throws CgImageException { ... }   // no pixels
 *     public CgFrameReader open(byte[] file, CgImageInfo info, CgDecodeRequest request) { ... }
 * }
 * }</pre>
 *
 * <p>A codec reads files from the web: it checks every length and offset against the file, fails with
 * {@link CgImageException} and nothing else, and calls {@link CgDecodeRequest#checkpoint} between rows. The array is
 * never written to.</p>
 */
public interface CgImageCodec {

    CgImageFormat format();

    /** Whether the file starting at {@code head}'s position is this codec's. */
    default boolean sniff(ByteBuffer head) {
        return CgImageFormat.sniff(head) == format();
    }

    /** The header's account of the file. */
    CgImageInfo info(byte[] file, CgDecodeRequest request) throws CgImageException;

    /** How long each frame shows, in milliseconds as it plays, without decoding one; as many as {@code info} says. */
    default int[] durations(byte[] file, CgImageInfo info, CgDecodeRequest request) throws CgImageException {
        return new int[info.frames()];
    }

    /** The frames in order. {@code info} is {@link #info}'s answer, already within the caps. */
    CgFrameReader open(byte[] file, CgImageInfo info, CgDecodeRequest request) throws CgImageException;
}
