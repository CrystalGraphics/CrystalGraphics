package com.crystalgraphics.media;

import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;
import com.crystalgraphics.media.demux.CgDemuxer;
import com.crystalgraphics.media.gpu.CgVideoPixels;
import com.crystalgraphics.media.image.codec.png.CgPngEncoder;
import com.crystalgraphics.media.video.CgVideoFrame;
import com.crystalgraphics.platform.io.CgAtomicFile;
import com.crystalgraphics.platform.service.CgCacheDirectory;

import javax.annotation.Nullable;
import java.io.Closeable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * One picture of a video, to show where no player has been made yet: a PNG kept in the cache, so a video is read for
 * it once. Decoded on a worker in software, without a player.
 *
 * <pre>{@code
 * CgVideoStills.of("https://example.com/clip.mp4")
 *         .then(still -> { if (still != null) picture.src().set(still.toString()); })
 *         .onError(error -> log(error.detail()));
 * }</pre>
 *
 * <p>The frame is the one a tenth of the way in, as {@code ffmpegthumbnailer} takes by default, or a later one where
 * that is blank; the first of one with no length, as a live stream. An HLS playlist is read too.</p>
 *
 * <ul>
 *   <li>Answers null where caching is off. A file that cannot be read, or has no video, is an error.</li>
 *   <li>Not for an address a server's UI named.</li>
 * </ul>
 */
public final class CgVideoStills {

    /** A larger video's still is scaled down to this across. */
    public static final int WIDTH = 1280;
    private static final double[] PLACES = {0.1, 0.3, 0.5};
    /** Packets read looking for one picture before giving up. */
    private static final int PACKETS = 2000;
    /** The spread of brightness, of 255, below which a picture counts as blank. */
    private static final double BLANK = 8;

    private CgVideoStills() {
    }

    public static CgJob<Path> of(String url) {
        return CgJob.lane(CgJobLane.BACKGROUND).run(() -> {
            try {
                return make(url);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } catch (UnsatisfiedLinkError e) {
                throw new IllegalStateException(e.getMessage(), e);
            }
        });
    }

    @Nullable
    private static Path make(String url) throws IOException {
        Path media = CgCacheDirectory.of("media");
        if (media == null) return null;
        Path directory = media.resolve("stills");
        Path kept = directory.resolve(UUID.nameUUIDFromBytes(url.getBytes(StandardCharsets.UTF_8)) + ".png");
        if (Files.isRegularFile(kept)) return kept;
        CgMediaPlayer.Opened opened = CgMedia.openForStill(url);
        try (Closeable bytes = opened.source();
             CgDemuxer demuxer = opened.demuxer()) {
            byte[] png = grab(demuxer);
            Files.createDirectories(directory);
            CgAtomicFile.write(kept, png);
        }
        return kept;
    }

    private static byte[] grab(CgDemuxer demuxer) throws IOException {
        long duration = demuxer.info().duration();
        boolean seeks = duration > 0;
        CgVideoFrame frame = new CgVideoFrame();
        try (CgDemuxer.VideoDecoder decoder = demuxer.softwareVideo(1, CgMediaCaps.local().maxPixels());
             CgDemuxer.Packet packet = demuxer.packet()) {
            if (decoder == null) throw new IOException("no video to take a picture of");
            byte[] rgba = null;
            int width = 0, height = 0;
            for (double place : PLACES) {
                if (seeks) {
                    demuxer.seek((long) (duration * place));
                    decoder.flush();
                }
                if (!decode(demuxer, decoder, packet, frame)) break;
                width = Math.min(WIDTH, frame.displayWidth());
                height = Math.max(1, Math.round(width * frame.displayHeight() / (float) frame.displayWidth()));
                rgba = CgVideoPixels.rgba(frame, width, height);
                if (!seeks || !blank(rgba)) break;
            }
            if (rgba == null) throw new IOException("no picture could be decoded");
            return CgPngEncoder.encode(rgba, width, height);
        }
    }

    private static boolean decode(CgDemuxer demuxer, CgDemuxer.VideoDecoder decoder, CgDemuxer.Packet packet,
                                  CgVideoFrame frame) throws IOException {
        int video = demuxer.info().videoTrack();
        boolean held = false, ended = false;
        for (int reads = 0; reads < PACKETS; ) {
            int result = decoder.decode(frame);
            if (result > 0) return frame.planes() > 0;
            if (result < 0) return false;
            if (!held && !ended) {
                ended = !demuxer.read(packet);
                reads++;
                if (!ended && packet.track() != video) continue;
                held = !ended;
            }
            if (decoder.send(ended ? null : packet)) held = false;
        }
        return false;
    }

    /** Whether it is all but one shade: a black or a white frame says nothing of the video. */
    static boolean blank(byte[] rgba) {
        long sum = 0, squares = 0, count = 0;
        // Every 16th pixel is plenty
        for (int i = 0; i + 2 < rgba.length; i += 64) {
            int light = ((rgba[i] & 0xFF) * 54 + (rgba[i + 1] & 0xFF) * 183 + (rgba[i + 2] & 0xFF) * 19) >> 8;
            sum += light;
            squares += (long) light * light;
            count++;
        }
        double mean = sum / (double) count;
        return Math.sqrt(Math.max(0, squares / (double) count - mean * mean)) < BLANK;
    }
}
