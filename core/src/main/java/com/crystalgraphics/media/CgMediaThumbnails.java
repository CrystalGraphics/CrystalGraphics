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
 * A seek bar's hover pictures: up to a hundred along a video, each the keyframe at or before its time, {@value #WIDTH}
 * pixels wide. They have their own reader and software decoder, so hovering never touches what is playing; a stream's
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
    /** Packets read looking for one picture before giving up: a damaged stretch must not read the file through. */
    private static final int PACKETS = 2000;

    private final CgMediaPlayer.Opener opener;
    private final CgTexture2D[] pictures = new CgTexture2D[COUNT];
    /** The ones that could not be made, not asked for again. */
    private final boolean[] missed = new boolean[COUNT];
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
    private final CgVideoFrame frame = new CgVideoFrame();
    @Nullable
    private volatile Closeable bytes;

    CgMediaThumbnails(CgMediaPlayer.Opener opener, double duration) {
        this.opener = opener;
        step = Math.max(1, duration / COUNT);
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
        int index = (int) Math.max(0, Math.min(COUNT - 1, seconds / step));
        if (pictures[index] != null) return pictures[index];
        if (!failed && !missed[index]) {
            wanted = index;
            if (!running) {
                running = true;
                CgJob.executor(CgJobLane.BACKGROUND).execute(this::make);
            }
        }
        for (int away = 1; away < COUNT; away++) {
            if (index - away >= 0 && pictures[index - away] != null) return pictures[index - away];
            if (index + away < COUNT && pictures[index + away] != null) return pictures[index + away];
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
        demuxer.seek(micros);
        decoder.flush();
        boolean held = false, ended = false;
        for (int reads = 0; reads < PACKETS; ) {
            int result = decoder.decode(frame);
            if (result > 0) break;
            if (result < 0) return null;
            if (!held && !ended) {
                ended = !demuxer.read(packet);
                reads++;
                if (!ended && packet.track() != video) continue;
                held = !ended;
            }
            if (decoder.send(ended ? null : packet)) held = false;
        }
        if (frame.planes() == 0) return null;
        int tall = Math.max(1, Math.round(WIDTH * frame.height() / (float) frame.width()));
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
            for (int i = 0; i < COUNT; i++) {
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
