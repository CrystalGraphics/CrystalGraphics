package com.crystalgraphics.media.demux;

import com.crystalgraphics.media.CgMediaQuality;
import com.crystalgraphics.media.CgMediaChapter;
import com.crystalgraphics.media.CgMediaTrack;
import com.crystalgraphics.media.video.CgVideoFrame;

import javax.annotation.Nullable;

import java.io.Closeable;
import java.io.IOException;
import java.util.List;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * An opened media file as the player reads it: what it holds, its compressed packets in order, and decoders for them.
 * {@link CgFfmpegDemuxer} is the real one; a test gives the player its own.
 *
 * <pre>{@code
 * CgDemuxer file = CgFfmpegDemuxer.open(CgByteSource.open(url));
 * CgDemuxer.AudioDecoder sound = file.audio(48_000, 2);     // before the first read
 * CgDemuxer.Packet packet = file.packet();
 * while (file.read(packet)) {
 *     if (packet.track() == file.info().audioTrack()) sound.send(packet);
 * }
 * }</pre>
 *
 * <ul>
 *   <li>Opening, {@link #read} and {@link #seek} are one thread's; a decoder may run on another.</li>
 *   <li>Times are microseconds from the start of the media.</li>
 * </ul>
 */
public interface CgDemuxer extends Closeable {

    Info info();

    /** An empty packet to read into; reused, and closed by whoever made it. */
    Packet packet();

    /** A font a file carries for its subtitles. */
    record Font(String name, byte[] data) {
    }

    /** What a track keeps beside its packets, such as an ASS track's header; empty where none. */
    default byte[] codecData(int stream) {
        return new byte[0];
    }

    default List<Font> fonts() {
        return List.of();
    }

    /**
     * Any thread, and never waits: a seek is about to be asked for, so a fetch in progress may be given up. What was
     * being read then ends or throws, and the {@link #seek} that must follow starts again.
     */
    default void interrupt() {
    }

    /** Any thread, and never waits: whether a seek to {@code micros} would fetch nothing. */
    default boolean holds(long micros) {
        return true;
    }

    /** Any thread, and never waits: how far from {@code micros} on is in memory; {@code micros} where none says. */
    default long heldUntil(long micros) {
        return micros;
    }

    /** Whether it fetches ahead by itself, so a reader over a network need not read far to be safe from it. */
    default boolean buffersAhead() {
        return false;
    }

    /** Whether a seek costs little enough to be made just to look: not over a stream of segments. */
    default boolean cheapSeeks() {
        return true;
    }

    /** The qualities a stream is offered in, the lowest first; empty where there is nothing to choose. */
    default List<CgMediaQuality> qualities() {
        return List.of();
    }

    /** The one of {@link #qualities} asked for, or -1 where it follows the connection. Any thread, as its setter. */
    default int quality() {
        return -1;
    }

    default void quality(int index) {
    }

    /** The one of {@link #qualities} being read, -1 where there are none. Any thread. */
    default int playingQuality() {
        return -1;
    }

    /** How fast it has been arriving from a network, in bits a second; 0 where that is not measured. */
    default long connectionSpeed() {
        return 0;
    }

    /** Where playing has got to, in microseconds: how much of what was read is still to be played. */
    default void playingAt(long micros) {
    }

    /** Fills {@code into} with the next packet; false at the end. */
    boolean read(Packet into) throws IOException;

    /** To the keyframe at or before {@code micros}. */
    void seek(long micros) throws IOException;

    /** {@link #seek} for somebody looking closely, as a frame step is: a stream keeps its quality though it comes later. */
    default void seekPrecisely(long micros) throws IOException {
        seek(micros);
    }

    /** A decoder of the audio track, or null where it has none. Call before the first read. */
    @Nullable
    AudioDecoder audio(int sampleRate, int channels) throws IOException;

    /** Tracks the file holds and this cannot decode. */
    default List<CgMediaTrack> refused() {
        return List.of();
    }

    /** Its chapters, timed as the packets are. */
    default List<CgMediaChapter> chapters() {
        return List.of();
    }

    /** The metadata it has, under FFmpeg's keys. */
    default Map<String, String> tags() {
        return Collections.emptyMap();
    }

    /** Its attached cover picture as stored (PNG or JPEG), or null. */
    @Nullable
    default byte[] artwork() {
        return null;
    }

    /** A language of subtitles kept beside the file, read when first asked for. */
    record Subtitles(String language, String label, Callable<byte[]> file) {
    }

    default List<Subtitles> subtitles() {
        return List.of();
    }

    /** Its audio tracks that decode and its text tracks, in the file's order. */
    default List<CgMediaTrack> tracks() {
        return List.of();
    }

    /** A decoder of the audio track at {@code stream}, one of {@link #tracks}: the reading thread's to call. */
    default AudioDecoder audio(int stream, int sampleRate, int channels) throws IOException {
        throw new IOException("It has one audio track");
    }

    /**
     * A decoder of the video track, or null where it has none. Call before the first read.
     *
     * @param maxPixels a larger picture fails to decode
     */
    @Nullable
    VideoDecoder video(int threads, long maxPixels) throws IOException;

    /** As {@link #video}, never on the GPU: for one picture here and there beside whatever plays. */
    @Nullable
    default VideoDecoder softwareVideo(int threads, long maxPixels) throws IOException {
        return video(threads, maxPixels);
    }

    @Override
    void close();

    /**
     * @param duration   in microseconds, -1 where the file does not say
     * @param audioTrack the track played, -1 where there is none
     * @param videoTrack as {@code audioTrack}
     * @param frameRate  pictures a second, averaged; 0 where unknown or without video
     */
    record Info(long duration, int audioTrack, int videoTrack, int width, int height, double frameRate,
                String title) {
    }

    interface Packet extends AutoCloseable {

        int track();

        int size();

        /** Decoding may start here. */
        boolean key();

        /** When what it holds is shown, {@link Long#MIN_VALUE} where unknown. */
        default long time() {
            return Long.MIN_VALUE;
        }

        /** How long it is shown, 0 where unknown. */
        default long duration() {
            return 0;
        }

        /** A copy of its bytes: what a text track's packet says. */
        default byte[] bytes() {
            return new byte[0];
        }

        @Override
        void close();
    }

    interface VideoDecoder extends AutoCloseable {

        /** As {@link AudioDecoder#send}. */
        boolean send(@Nullable Packet packet) throws IOException;

        /** The next picture into {@code into}: 1, or 0 when it needs another packet, -1 once it is drained. */
        int decode(CgVideoFrame into) throws IOException;

        /** Leave pictures on the card where it can, as {@link CgVideoFrame#surface()}. */
        default void keepOnGpu(boolean keep) {}

        /** Whether the GPU decoded the last picture. */
        default boolean hardware() {
            return false;
        }

        /** Behind: skip what no other frame needs. */
        void hurry(boolean on);

        /** After a seek. */
        void flush();

        @Override
        void close();
    }

    interface AudioDecoder extends AutoCloseable {

        /** Null says no more are coming. False when it is full: take frames, then send this one again. */
        boolean send(@Nullable Packet packet) throws IOException;

        /**
         * The next decoded sound, interleaved, into the start of {@code into}: the frames written, 0 when it needs
         * another packet, -1 once it is drained.
         */
        int decode(float[] into) throws IOException;

        /** When the sound {@link #decode} last wrote starts, or {@link Long#MIN_VALUE} where unknown. */
        long time();

        /** After a seek. */
        void flush();

        @Override
        void close();
    }
}
