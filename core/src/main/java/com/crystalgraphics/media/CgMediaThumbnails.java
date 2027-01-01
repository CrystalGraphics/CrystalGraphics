package com.crystalgraphics.media;

import com.crystalgraphics.api.texture.CgTexture;
import com.crystalgraphics.gpu.resource.CgTexture2D;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;
import com.crystalgraphics.media.demux.CgDemuxer;
import com.crystalgraphics.media.gpu.CgVideoPixels;
import com.crystalgraphics.media.video.CgVideoFrame;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import org.apache.logging.log4j.LogManager;

import javax.annotation.Nullable;
import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * A seek bar's hover pictures, {@value #WIDTH} pixels wide: up to a hundred along a file, each the keyframe at or before
 * its time; along a stream one every two seconds (further apart past twenty minutes), each of its very time. They have their own reader and software decoder, so hovering never touches what is playing; a stream's
 * are read from its smallest variant. From {@link CgMediaPlayer#thumbnails()}; released with the player.
 *
 * <pre>{@code
 * CgTexture picture = player.thumbnails().at(hoveredSeconds);   // every redraw while hovered
 * if (picture != null) draw(picture, thumbnails.width(), thumbnails.height());
 * }</pre>
 *
 * <ul>
 *   <li>{@link #at} never waits: until a time's picture is made it answers the nearest one that is, and null before the
 *       first. Only the last time asked for is made next.</li>
 *   <li>A file with no video, or one that cannot seek, only ever answers null.</li>
 * </ul>
 */
public final class CgMediaThumbnails {

    public static final int WIDTH = 160;
    private static final int COUNT = 100;
    /** A stream's, whose seek costs a fetch: decoded to the exact time, so there is something to gain by more. */
    private static final int STREAM_COUNT = 600;
    private static final double STREAM_STEP = 2;
    /** A stream's reader goes on to a time this close ahead of it rather than seeking, in microseconds. */
    private static final long ON = 8_000_000;
    /** Packets read looking for one picture before giving up: a damaged stretch must not read the file through. */
    private static final int PACKETS = 2000;

    private final CgMediaPlayer.Opener opener;
    private final boolean stream;
    private final CgTexture2D[] pictures;
    /** The ones that could not be made, not asked for again. */
    private final boolean[] missed;
    private int wanted = -1, height;
    private double step;
    private boolean running, released, failed;

    // The job's
    @Nullable
    private CgMediaPlayer.Opened opened;
    @Nullable
    private CgDemuxer.VideoDecoder decoder;
    @Nullable
    private CgDemuxer.Packet packet;
    /** A packet the decoder has yet to take, the end of the stream, and the time decoded to; -1 before any. */
    private boolean held, ended;
    private long reached = -1;
    private final CgVideoFrame frame = new CgVideoFrame();
    @Nullable
    private volatile Closeable bytes;

    CgMediaThumbnails(CgMediaPlayer.Opener opener, double duration, boolean stream) {
        this.opener = opener;
        this.stream = stream;
        int count = stream ? STREAM_COUNT : COUNT;
        pictures = new CgTexture2D[count];
        missed = new boolean[count];
        step = Math.max(stream ? STREAM_STEP : 1, duration / count);
        if (!(duration > 0)) failed = true;
    }

    public int width() {
        return WIDTH;
    }

    /** 0 until the first one is made. */
    public synchronized int height() {
        return height;
    }

    /** The picture for {@code seconds}, or the nearest made while that one is being made off this thread. */
    @Nullable
    public synchronized CgTexture at(double seconds) {
        if (released) return null;
        int count = pictures.length;
        // A file's is the keyframe at or before its time; a stream's is of its time, so the nearest one is closest
        double place = stream ? seconds / step + 0.5 : seconds / step;
        int index = (int) Math.max(0, Math.min(count - 1, place));
        if (pictures[index] != null) return pictures[index];
        if (!failed && !missed[index]) {
            wanted = index;
            if (!running) {
                running = true;
                CgJob.executor(CgJobLane.BACKGROUND).execute(this::make);
            }
        }
        for (int away = 1; away < count; away++) {
            if (index - away >= 0 && pictures[index - away] != null) return pictures[index - away];
            if (index + away < count && pictures[index + away] != null) return pictures[index + away];
        }
        return null;
    }

    private void make() {
        try {
            for (int index; (index = next()) >= 0; ) {
                CgTexture2D picture = picture((long) (index * step * 1e6));
                synchronized (this) {
                    if (released) {
                        if (picture != null) picture.release();
                        break;
                    }
                    pictures[index] = picture;
                    if (picture == null) missed[index] = true;
                }
            }
        } catch (IOException | RuntimeException | UnsatisfiedLinkError e) {
            LogManager.getLogger("CrystalGraphics").warn("[media] no thumbnails: {}", e.toString());
            synchronized (this) {
                failed = true;
                running = false;
            }
        }
        synchronized (this) {
            if (released) close();
        }
    }

    /** The index to make, or -1 having stood the job down. */
    private synchronized int next() {
        int index = wanted;
        wanted = -1;
        if (released || failed || index < 0 || pictures[index] != null || missed[index]) {
            running = false;
            return -1;
        }
        return index;
    }

    @Nullable
    private CgTexture2D picture(long micros) throws IOException {
        if (opened == null) {
            opened = opener.openForPictures(open -> bytes = open);
            CgDemuxer demuxer = opened.demuxer();
            decoder = demuxer.cheapSeeks() ? demuxer.softwareVideo(1, CgMediaCaps.local().maxPixels()) : null;
            packet = opened.demuxer().packet();
        }
        if (decoder == null) {
            synchronized (this) {
                failed = true;
            }
            return null;
        }
        CgDemuxer demuxer = opened.demuxer();
        int video = demuxer.info().videoTrack();
        if (!stream || reached < 0 || micros <= reached || micros - reached > ON) {
            demuxer.seek(micros);
            decoder.flush();
            held = ended = false;
            reached = -1;
        }
        boolean found = false;
        for (int reads = 0; reads < PACKETS; ) {
            int result = decoder.decode(frame);
            if (result > 0) {
                // A file's is the first after the seek; a stream's seek lands at a segment's start, so go on to the time
                if (stream) reached = frame.time();
                if (stream && reached < micros) continue;
                found = true;
                break;
            }
            if (result < 0) {
                reached = -1;
                return null;
            }
            if (!held && !ended) {
                ended = !demuxer.read(packet);
                reads++;
                if (!ended && packet.track() != video) continue;
                held = !ended;
            }
            if (decoder.send(ended ? null : packet)) held = false;
        }
        if (!found || frame.planes() == 0) return null;
        int tall = Math.max(1, Math.round(WIDTH * frame.displayHeight() / (float) frame.displayWidth()));
        byte[] rgba = CgVideoPixels.rgba(frame, WIDTH, tall);
        ByteBuffer pixels = ByteBuffer.allocateDirect(rgba.length);
        pixels.put(rgba).flip();
        CgTexture2D picture = CgTexture2D.create("crystalgraphics.video.thumbnail",
                CgTextureDesc.of(WIDTH, tall, CgFormat.RGBA8_UNORM));
        picture.write(0, 0, 0, WIDTH, tall, CgFormat.RGBA8_UNORM, pixels);
        synchronized (this) {
            height = tall;
        }
        return picture;
    }

    void release() {
        Closeable close;
        synchronized (this) {
            if (released) return;
            released = true;
            for (int i = 0; i < pictures.length; i++) {
                if (pictures[i] != null) pictures[i].release();
                pictures[i] = null;
            }
            close = bytes;
            if (running) {
                // Unblocks a read; the job closes the rest as it leaves
                closeQuietly(close);
                return;
            }
        }
        close();
    }

    private synchronized void close() {
        if (decoder != null) decoder.close();
        if (packet != null) packet.close();
        if (opened != null) {
            opened.demuxer().close();
            closeQuietly(opened.source());
        }
        decoder = null;
        packet = null;
        opened = null;
    }

    private static void closeQuietly(@Nullable Closeable close) {
        try {
            if (close != null) close.close();
        } catch (IOException ignored) {
            // closing to get out of the way
        }
    }
}
