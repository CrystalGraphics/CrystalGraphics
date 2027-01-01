package com.crystalgraphics.media.demux;

import com.crystalgraphics.media.CgMediaCaps;
import com.crystalgraphics.media.CgMediaTrack;
import com.crystalgraphics.media.ffmpeg.FfDecoder;
import com.crystalgraphics.media.ffmpeg.FfDemuxer;
import com.crystalgraphics.media.ffmpeg.FfFrame;
import com.crystalgraphics.media.ffmpeg.Ffmpeg;
import com.crystalgraphics.media.ffmpeg.FfSurface;
import com.crystalgraphics.media.gpu.CgVideoTexture;
import com.crystalgraphics.media.video.CgVideoSurface;
import com.crystalgraphics.gpu.CgDeferral;
import com.crystalgraphics.platform.rhi.CgRHI;
import com.crystalgraphics.platform.rhi.resource.CgGpuTexture;
import com.crystalgraphics.platform.rhi.resource.CgTextureRegion;
import com.crystalgraphics.media.ffmpeg.FfInput;
import com.crystalgraphics.media.ffmpeg.FfPacket;
import com.crystalgraphics.media.ffmpeg.FfStream;
import com.crystalgraphics.media.video.CgVideoFrame;
import com.crystalgraphics.storage.web.CgByteSource;
import com.crystalgraphics.variable.CgVar;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import javax.annotation.Nullable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import com.crystalgraphics.media.CgMediaChapter;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@link CgDemuxer} over FFmpeg and a {@link CgByteSource}. The source stays its opener's to close.
 *
 * <pre>{@code
 * try (CgByteSource source = CgByteSource.open("https://example.com/clip.webm");
 *      CgDemuxer file = CgFfmpegDemuxer.open(source)) {
 *     ...
 * }
 * }</pre>
 *
 * <p>{@link CgMediaCaps} bound what it opens: {@link CgMediaCaps#strict()} unless others are given.</p>
 */
public final class CgFfmpegDemuxer implements CgDemuxer {

    private static final Logger LOGGER = LogManager.getLogger("CgFfmpegDemuxer");

    private enum Hardware { AUTO, ON, OFF }

    private static final CgVar.Choice<Hardware> HARDWARE = CgVar.choice("crystalgraphics.media.hardware", Hardware.AUTO,
            "Decode video on the GPU. AUTO from 720p, or from 1080p where frames have to be copied back");
    /**
     * Where AUTO starts. Under 720p the GPU saves little CPU and shows the first picture later; a frame copied back
     * costs about what decoding it did until 1080p.
     */
    private static final long SHARED_PIXELS = 1280L * 720, COPIED_PIXELS = 1920L * 1080;

    /** Subtitle codecs that are text, ASS among them; pictures (PGS) are not read. */
    private static final Set<String> TEXT = Set.of("subrip", "webvtt", "mov_text", "text", "ass");
    /** The most a file's attached fonts may hold together. */
    private static final long MOST_FONT_BYTES = 64L << 20;

    private static final String[] TAGS = {"title", "artist", "album", "album_artist", "composer", "genre", "date",
            "track", "disc", "comment", "replaygain_track_gain", "r128_track_gain"};

    private final FfDemuxer file;
    private final Info info;
    private long start;
    private final long maxPixels;
    private long expected;

    private CgFfmpegDemuxer(FfDemuxer file, long maxPixels) {
        this.file = file;
        this.maxPixels = maxPixels;
        FfStream audio = pick(FfStream.Type.AUDIO);
        FfStream video = pick(FfStream.Type.VIDEO);
        this.start = file.startTime() == FfDemuxer.NO_TIME ? 0 : file.startTime();
        this.info = new Info(file.duration() == FfDemuxer.NO_TIME ? -1 : file.duration(),
                audio == null ? -1 : audio.index(), video == null ? -1 : video.index(),
                // As shown, which is what a view lays out by
                video == null ? 0 : CgVideoFrame.displayWidth(video.width(), video.height(), video.rotation(), video.pixelAspect()),
                video == null ? 0 : CgVideoFrame.displayHeight(video.width(), video.height(), video.rotation(), video.pixelAspect()), video == null ? 0 : video.frameRate(), file.tag("title"));
    }

    public static CgFfmpegDemuxer open(CgByteSource source) throws IOException {
        return open(source, CgMediaCaps.strict());
    }

    public static CgFfmpegDemuxer open(final CgByteSource source, CgMediaCaps caps) throws IOException {
        FfDemuxer file = FfDemuxer.open(new FfInput() {
            @Override
            public int read(long position, ByteBuffer into) throws IOException {
                return source.read(position, into);
            }

            @Override
            public long length() {
                return source.length();
            }

            @Override
            public boolean seekable() {
                return source.seekable();
            }
        }, caps.maxStreams(), caps.maxPixels());
        CgFfmpegDemuxer opened = new CgFfmpegDemuxer(file, caps.maxPixels());
        int width = opened.info.width(), height = opened.info.height();
        if (width > caps.maxSide() || height > caps.maxSide() || (long) width * height > caps.maxPixels()) {
            file.close();
            throw new IOException(width + "x" + height + " video is over what may be played");
        }
        if (opened.info.audioTrack() < 0 && opened.info.videoTrack() < 0) {
            file.close();
            throw new IOException("Nothing in it that can be played");
        }
        return opened;
    }

    /** The file's default track of {@code type} that decodes, else its first that does. */
    @Nullable
    private FfStream pick(FfStream.Type type) {
        FfStream first = null;
        for (FfStream stream : file.streams()) {
            if (stream.type() != type || stream.isAttachedPicture() || !stream.decodable()) continue;
            if (stream.isDefault()) return stream;
            if (first == null) first = stream;
        }
        return first;
    }

    /** The file's own first timestamp, in microseconds, which every time here counts from. */
    public long startTime() {
        return start;
    }

    /** Counts times from another file's first: for a stream read in pieces. Before any packet or decoder is made. */
    public void startAt(long micros) {
        start = micros;
    }

    /** The video this is one variant of goes up to this many pixels: a decoder made now is chosen for that. */
    public void expect(long pixels) {
        expected = pixels;
    }

    /**
     * Loads FFmpeg and makes the device pictures are decoded on, so the first file does not wait for them. Any thread;
     * {@code CgMedia.warm()} runs it on a worker.
     */
    public static void warm() {
        Ffmpeg.load();
        shareSurfaces();
        FfSurface.prepare();
    }

    private static void shareSurfaces() {
        boolean shares = CgVideoTexture.takesSurfaces();
        FfSurface.sharing(shares, shares ? CgRHI.get().d3d11Adapter() : 0);
    }

    /** Whether {@link #describe} works: a native library built before it has not got it. */
    public static boolean canDescribe() {
        return FfPacket.canSetUp();
    }

    /**
     * Puts this file's codec setup for a packet's track into the packet, so that a decoder made for another variant of
     * the stream takes it from here on. Before {@link #numberFrom} moves the packet's track.
     */
    public void describe(Packet packet) {
        Held held = (Held) packet;
        byte[] setup = file.codecData(held.packet.stream());
        if (setup.length > 0) held.packet.setup(setup);
    }

    /** Numbers a packet's track from {@code base}: for a stream read from two files at once. */
    public static void numberFrom(Packet packet, int base) {
        ((Held) packet).base = base;
    }

    @Override
    public Info info() {
        return info;
    }

    @Override
    public List<CgMediaTrack> tracks() {
        List<CgMediaTrack> tracks = new ArrayList<>();
        for (FfStream stream : file.streams()) {
            CgMediaTrack.Kind kind;
            if (stream.index() == info.videoTrack()) kind = CgMediaTrack.Kind.VIDEO;
            else if (stream.type() == FfStream.Type.AUDIO && stream.decodable()) kind = CgMediaTrack.Kind.AUDIO;
            else if (stream.type() == FfStream.Type.SUBTITLE && TEXT.contains(stream.codec())) kind = CgMediaTrack.Kind.TEXT;
            else continue;
            tracks.add(new CgMediaTrack(stream.index(), kind, stream.codec(), stream.language(), stream.title(),
                    stream.isDefault()));
        }
        return tracks;
    }

    @Override
    public List<CgMediaTrack> refused() {
        List<CgMediaTrack> refused = new ArrayList<>();
        for (FfStream stream : file.streams()) {
            CgMediaTrack.Kind kind;
            if (stream.isAttachedPicture()) continue;
            if (stream.type() == FfStream.Type.VIDEO && !stream.decodable()) kind = CgMediaTrack.Kind.VIDEO;
            else if (stream.type() == FfStream.Type.AUDIO && !stream.decodable()) kind = CgMediaTrack.Kind.AUDIO;
            else if (stream.type() == FfStream.Type.SUBTITLE && !TEXT.contains(stream.codec())) kind = CgMediaTrack.Kind.TEXT;
            else continue;
            refused.add(new CgMediaTrack(stream.index(), kind, stream.codec(), stream.language(), stream.title(),
                    stream.isDefault()));
        }
        return refused;
    }

    @Override
    public synchronized List<CgMediaChapter> chapters() {
        if (closed) return List.of();
        List<CgMediaChapter> chapters = new ArrayList<>();
        long[] times = file.chapters();
        for (int i = 0; i * 2 + 1 < times.length; i++) {
            chapters.add(new CgMediaChapter(Math.max(0, times[i * 2] - start) / 1e6,
                    Math.max(0, times[i * 2 + 1] - start) / 1e6, file.chapterTitle(i)));
        }
        return chapters;
    }

    @Override
    public synchronized Map<String, String> tags() {
        if (closed) return Collections.emptyMap();
        Map<String, String> tags = new LinkedHashMap<>();
        for (String key : TAGS) {
            String value = file.tag(key);
            // Ogg keeps them on the stream rather than the file
            if (value.isEmpty() && info.audioTrack() >= 0) value = file.tag(info.audioTrack(), key);
            if (!value.isEmpty()) tags.put(key, value);
        }
        return tags;
    }

    @Override
    @Nullable
    public synchronized byte[] artwork() {
        if (closed) return null;
        for (FfStream stream : file.streams()) {
            if (stream.isAttachedPicture()) return file.attachedPicture(stream.index());
        }
        return null;
    }

    @Override
    public AudioDecoder audio(int stream, int sampleRate, int channels) throws IOException {
        return new Sound(FfDecoder.audio(file, file.streams().get(stream), sampleRate, channels), channels);
    }

    @Override
    public byte[] codecData(int stream) {
        return file.codecData(stream);
    }

    /** Read when first asked for, which may be off the demux thread: the streams holding them never change. */
    private List<Font> heldFonts;
    private boolean closed;

    @Override
    public synchronized List<Font> fonts() {
        if (heldFonts != null || closed) return heldFonts == null ? List.of() : heldFonts;
        List<Font> fonts = new ArrayList<>();
        long bytes = 0;
        for (FfStream stream : file.streams()) {
            if (stream.type() != FfStream.Type.ATTACHMENT) continue;
            String name = file.tag(stream.index(), "filename"), lower = name.toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".ttf") && !lower.endsWith(".otf") && !lower.endsWith(".ttc")) continue;
            byte[] data = file.codecData(stream.index());
            if ((bytes += data.length) > MOST_FONT_BYTES) break;
            fonts.add(new Font(name, data));
        }
        return heldFonts = fonts;
    }

    @Override
    public Packet packet() {
        return new Held(start);
    }

    @Override
    public boolean read(Packet into) throws IOException {
        Held held = (Held) into;
        // One packet serves every file a stream is read from, and each counts from its own start
        held.start = start;
        return file.read(held.packet);
    }

    @Override
    public void seek(long micros) throws IOException {
        // A transport stream seeks by time alone, not to a keyframe: start far enough back to pass one. Before the
        // first timestamp is the file's beginning; at it, a decode time already lies past the first keyframe
        boolean transport = file.format().contains("mpegts");
        long back = transport ? 10_000_000 : 0;
        file.seek(start + Math.max(transport ? -1_000_000 : 0, micros - back));
    }

    @Override
    @Nullable
    public AudioDecoder audio(int sampleRate, int channels) throws IOException {
        if (info.audioTrack() < 0) return null;
        return audio(info.audioTrack(), sampleRate, channels);
    }

    @Override
    @Nullable
    public VideoDecoder video(int threads, long most) throws IOException {
        Hardware wanted = HARDWARE.get();
        long from = CgVideoTexture.takesSurfaces() ? SHARED_PIXELS : COPIED_PIXELS;
        return decoder(threads, most, wanted == Hardware.ON
                || wanted == Hardware.AUTO && Math.max(expected, (long) info.width() * info.height()) >= from);
    }

    @Override
    @Nullable
    public VideoDecoder softwareVideo(int threads, long most) throws IOException {
        return decoder(threads, most, false);
    }

    @Nullable
    private VideoDecoder decoder(int threads, long most, boolean gpu) throws IOException {
        if (info.videoTrack() < 0) return null;
        shareSurfaces();
        return new Pictures(FfDecoder.video(file, file.streams().get(info.videoTrack()), threads, Math.min(most, maxPixels), gpu));
    }

    @Override
    public synchronized void close() {
        closed = true;
        file.close();
    }

    private static final class Held implements Packet {
        private final FfPacket packet = new FfPacket();
        private long start;
        private int base;

        private Held(long start) {
            this.start = start;
        }

        @Override
        public long time() {
            return packet.pts() == FfDemuxer.NO_TIME ? Long.MIN_VALUE : packet.pts() - start;
        }

        @Override
        public long duration() {
            return Math.max(0, packet.duration());
        }

        @Override
        public byte[] bytes() {
            byte[] bytes = new byte[packet.size()];
            packet.data(bytes);
            return bytes;
        }

        @Override
        public int track() {
            return base + packet.stream();
        }

        @Override
        public int size() {
            return packet.size();
        }

        @Override
        public boolean key() {
            return packet.isKey();
        }

        @Override
        public void close() {
            packet.close();
        }
    }

    private final class Pictures implements VideoDecoder {
        private final FfDecoder decoder;
        private final FfFrame frame = new FfFrame();
        private final int rotation;
        private final double pixelAspect;

        /* A stream of periods starts its timestamps over, so a picture is timed by the packet it came from */
        private static final int SENT = 64;
        private final long[] sentAt = new long[SENT], sentStart = new long[SENT];
        private int sent;
        private long latestStart = start;

        private boolean unsharable;
        /** Surfaces taken from a frame while the card was still copying from them. */
        private final List<SharedSurface> spares = new ArrayList<>();

        @Override
        public boolean hardware() {
            return decoder.hardware();
        }

        private long startOf(long pts) {
            for (int i = 1; i <= Math.min(sent, SENT); i++) {
                int at = (sent - i) % SENT;
                if (sentAt[at] == pts) return sentStart[at];
            }
            return latestStart;
        }

        private Pictures(FfDecoder decoder) {
            this.decoder = decoder;
            FfStream stream = file.streams().get(info.videoTrack());
            rotation = stream.rotation();
            pixelAspect = stream.pixelAspect();
        }

        @Override
        public void keepOnGpu(boolean keep) {
            decoder.keepOnGpu(keep && !unsharable);
        }

        private boolean share(CgVideoFrame into) {
            CgVideoSurface kept = into.kept();
            SharedSurface surface = kept instanceof SharedSurface ? (SharedSurface) kept : null;
            // A surface is one size and depth
            if (surface != null && !surface.fits(into)) {
                surface.release();
                surface = null;
            }
            if (surface != null && surface.held()) {
                spares.add(surface);
                surface = null;
            }
            if (surface == null) surface = spare(into);
            if (!surface.surface.take(decoder)) {
                surface.release();
                return false;
            }
            into.surface(surface);
            return true;
        }

        /** A free surface of {@code like}'s size: a spare one the card is done with, or a new one. */
        private SharedSurface spare(CgVideoFrame like) {
            for (int i = spares.size() - 1; i >= 0; i--) {
                SharedSurface spare = spares.get(i);
                if (spare.held()) continue;
                spares.remove(i);
                if (spare.fits(like)) return spare;
                spare.release();
            }
            return new SharedSurface(like);
        }

        @Override
        public boolean send(@Nullable Packet packet) throws IOException {
            if (packet == null) return decoder.send(null);
            Held held = (Held) packet;
            long pts = held.packet.pts();
            if (!decoder.send(held.packet)) return false;
            sentAt[sent % SENT] = pts;
            sentStart[sent % SENT] = latestStart = held.start;
            sent++;
            return true;
        }

        @Override
        public int decode(CgVideoFrame into) throws IOException {
            if (!decoder.receive(frame)) return decoder.drained() ? -1 : 0;
            if (frame.planes() == 0) throw new IOException("Pictures of a kind that cannot be drawn: " + frame.pixelFormat());
            long pts = frame.pts() == FfDemuxer.NO_TIME ? 0 : frame.pts() - startOf(frame.pts());
            into.describe(pts, Math.max(0, frame.duration()), frame.width(), frame.height(), frame.bitDepth());
            into.colour(frame.matrix(), frame.fullRange(), frame.primaries(), frame.transfer(), frame.chromaLocation());
            into.semiPlanar(frame.semiPlanar());
            into.shape(rotation, pixelAspect, frame.interlaced());
            for (int i = 0; i < frame.planes(); i++) {
                into.plane(i, frame.planeWidth(i), frame.planeHeight(i), frame.planeBytes(i));
            }
            if (!frame.onGpu()) {
                frame.copy(into.pixels(frame.bytes()));
            } else if (!share(into)) {
                // The card would not split it: this picture is lost, and the next come through memory
                unsharable = true;
                decoder.keepOnGpu(false);
                frame.unref();
                return 0;
            }
            frame.unref();
            return 1;
        }

        @Override
        public void hurry(boolean on) {
            decoder.hurry(on);
        }

        @Override
        public void flush() {
            decoder.flush();
        }

        @Override
        public void close() {
            decoder.close();
            frame.close();
            for (SharedSurface spare : spares) spare.release();
            spares.clear();
        }
    }

    private static final class SharedSurface implements CgVideoSurface {
        private final FfSurface surface = new FfSurface();
        /** Copied from and freed on the device thread. */
        private final CgDeferral device = new CgDeferral();
        private final int width, height, bitDepth;
        private volatile boolean released;
        private final AtomicInteger holds = new AtomicInteger();
        /** The planes as a Vulkan device's textures, made at its first copy. Device thread. */
        private CgGpuTexture[] imported;

        private SharedSurface(CgVideoFrame like) {
            width = like.width();
            height = like.height();
            bitDepth = like.bitDepth();
        }

        private boolean fits(CgVideoFrame frame) {
            return !released && width == frame.width() && height == frame.height() && bitDepth == frame.bitDepth();
        }

        @Override
        public void hold() {
            holds.incrementAndGet();
        }

        @Override
        public void letGo() {
            holds.decrementAndGet();
        }

        @Override
        public boolean held() {
            return holds.get() > 0;
        }

        @Override
        public boolean copy(CgGpuTexture luma, CgGpuTexture chroma) {
            // A release that ran first leaves nothing to draw, which is not the driver refusing
            if (released) return true;
            CgRHI rhi = CgRHI.get();
            if (rhi.namesTextures()) return surface.copy(rhi.textureName(luma), rhi.textureName(chroma));
            try {
                if (imported == null) imported = new CgGpuTexture[2];
                for (int i = 0; i < 2; i++) {
                    CgGpuTexture into = i == 0 ? luma : chroma;
                    CgGpuTexture.Desc desc = into.desc();
                    if (imported[i] == null) {
                        long handle = surface.handle(i);
                        if (handle == 0) return false;
                        imported[i] = rhi.importD3D11(handle, new CgGpuTexture.Desc("video.shared", CgGpuTexture.Kind.D2,
                                desc.format(), desc.width(), desc.height(), 1, 1, 1, EnumSet.of(CgGpuTexture.Usage.COPY_SRC)));
                    }
                    CgTextureRegion all = CgTextureRegion.of2D(0, 0, 0, desc.width(), desc.height());
                    rhi.encoder().copyTexture(imported[i], all, into, all);
                }
                return true;
            } catch (RuntimeException e) {
                LOGGER.warn("A decoded picture could not be imported", e);
                return false;
            }
        }

        @Override
        public boolean read(ByteBuffer into) {
            return !released && surface.read(into);
        }

        @Override
        public void release() {
            released = true;
            device.run(() -> {
                for (int i = 0; imported != null && i < 2; i++) {
                    if (imported[i] != null) CgRHI.get().release(imported[i]);
                }
                imported = null;
                surface.close();
            });
        }
    }

    private final class Sound implements AudioDecoder {
        private final FfDecoder decoder;
        private final FfFrame frame = new FfFrame();
        private final ByteBuffer pcm;
        private final FloatBuffer floats;
        private final int channels;
        private long time = Long.MIN_VALUE;
        /* Of the last packet's file, not this one's: packed audio counts from 0 again in the file a seek opens */
        private long from = start;
        /** The resampler may still hold sound of the last frame. */
        private boolean holding;

        private Sound(FfDecoder decoder, int channels) {
            this.decoder = decoder;
            this.channels = channels;
            this.pcm = ByteBuffer.allocateDirect(8192 * channels * 4).order(ByteOrder.nativeOrder());
            this.floats = pcm.asFloatBuffer();
        }

        @Override
        public boolean send(@Nullable Packet packet) throws IOException {
            if (packet != null) from = ((Held) packet).start;
            return decoder.send(packet == null ? null : ((Held) packet).packet);
        }

        @Override
        public int decode(float[] into) throws IOException {
            int frames = holding ? decoder.samples(null, pcm) : 0;
            while (frames == 0) {
                if (!decoder.receive(frame)) return decoder.drained() ? -1 : 0;
                time = frame.pts() == FfDemuxer.NO_TIME ? Long.MIN_VALUE : frame.pts() - from;
                frames = decoder.samples(frame, pcm);
            }
            holding = frames == pcm.capacity() / (channels * 4);
            floats.clear();
            floats.get(into, 0, frames * channels);
            return frames;
        }

        @Override
        public long time() {
            return time;
        }

        @Override
        public void flush() {
            decoder.flush();
            holding = false;
            time = Long.MIN_VALUE;
        }

        @Override
        public void close() {
            decoder.close();
            frame.close();
        }
    }
}
