package com.crystalgraphics.api.emoji;

import com.crystalgraphics.api.text.CgGlyphPicture;
import com.crystalgraphics.api.text.CgGlyphSerials;
import com.crystalgraphics.media.image.frames.CgImageFrames;
import com.crystalgraphics.media.image.frames.CgImagePlayback;
import com.crystalgraphics.media.image.frames.CgImageTimeline;
import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgImageCaps;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.settings.CgGraphicsSettings;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.util.io.CgTextureIO;
import com.crystalgraphics.util.io.CgTextureIO.CgImageData;
import org.apache.logging.log4j.LogManager;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * One picture emoji of a {@link CgEmojiPack}.
 *
 * <pre>{@code
 * CgEmoji kek = CgEmojiPacks.find("pakacord", "kek");
 * String written = kek.token();                 // "<pakacord:kek>", what goes into a string
 * CgImageData pixels = kek.image();             // RGBA, its first frame where it moves; decoded now, once
 * }</pre>
 *
 * <p>Loading a pack reads names, sizes and frame times only. Pixels are decoded when first asked for, which text does
 * on a worker.</p>
 *
 * <p>An animated one plays in text on its own clock, the same for every place it is drawn, started the first time it
 * is drawn; {@link CgGraphicsSettings#ANIMATE_PICTURES} stills it on its first frame.</p>
 *
 * <pre>{@code
 * CgEmoji party = CgEmojiPacks.find("pakacord", "party");
 * if (party.frames() > 1) party.playback().restart();     // from its first frame
 * }</pre>
 */
public final class CgEmoji implements CgGlyphPicture {

    private static final CgImageData FAILED = new CgImageData(ByteBuffer.allocate(0), 0, 0, 4);

    private final String namespace, name;
    private final int width, height;
    /** Its first frame, once something has asked; {@link #FAILED} where it would not decode. */
    @Nullable
    private volatile CgImageData image;
    /** The picture as kept, decoded for its cells. */
    private final byte[] file;
    @Nullable
    private final CgImageTimeline timeline;
    private final CgImagePlayback playback = new CgImagePlayback();
    private final int serial;

    CgEmoji(String namespace, String name, int width, int height, byte[] file, @Nullable CgImageTimeline timeline) {
        this.namespace = namespace;
        this.name = name;
        this.width = width;
        this.height = height;
        this.file = file;
        this.timeline = timeline;
        this.serial = CgGlyphSerials.take(frames());
    }

    /** How far above the baseline a pack emoji's square starts, in ems: Twemoji's box, an eighth below it. */
    private static final float ASCENT = 0.875f;

    @Override
    public float boxLeft() {
        return 0f;
    }

    @Override
    public float boxTop() {
        return ASCENT;
    }

    @Override
    public float boxWidth() {
        return 1f;
    }

    @Override
    public float boxHeight() {
        return 1f;
    }

    /** The kept picture's longer side: drawn larger, it is magnified. */
    @Override
    public int maxPx() {
        return Math.max(width(), height());
    }

    @Override
    @Nullable
    public CgImageData pixels(int emPx) {
        return image();
    }

    @Override
    @Nullable
    public CgImageData[] framePixels(int emPx) {
        if (timeline == null) {
            CgImageData still = image();
            return still == null ? null : new CgImageData[]{still};
        }
        CgImageFrames frames;
        try {
            // Checked as it loaded, so only its decode caps apply now
            frames = CgImageCodecs.decode(file, CgDecodeRequest.of(token()).caps(CgImageCaps.strict())).frames();
        } catch (CgImageException e) {
            LogManager.getLogger("CrystalGraphics").warn("[crystalgraphics] emoji: {}", e.getMessage());
            return null;
        }
        CgImageData[] all = new CgImageData[frames()];
        for (int i = 0; i < all.length; i++) {
            // A cut file decodes to as many frames as it did when it loaded
            all[i] = new CgImageData(frames.pixels(Math.min(i, frames.count() - 1)).order(ByteOrder.nativeOrder()),
                    frames.width(), frames.height(), 4);
        }
        return all;
    }

    @Override
    public int serial() {
        return serial;
    }

    /** How many frames it plays: 1 for a still. */
    @Override
    public int frames() {
        return timeline == null ? 1 : timeline.count();
    }

    @Override
    public int frameAt(double now) {
        if (timeline == null || !CgGraphicsSettings.ANIMATE_PICTURES.get()) return 0;
        return timeline.frameAt(playback.elapsedMs(now));
    }

    @Override
    public boolean animatingAt(double now) {
        if (timeline == null || playback.paused() || !CgGraphicsSettings.ANIMATE_PICTURES.get()) return false;
        return !timeline.endedAt(playback.elapsedMs(now));
    }

    /** The picture as kept, encoded. */
    byte[] file() {
        return file;
    }

    /** When each frame shows, or null for a still. */
    @Nullable
    public CgImageTimeline timeline() {
        return timeline;
    }

    /** Its clock, to pause, restart or seek: every place it is drawn plays by it. */
    public CgImagePlayback playback() {
        return playback;
    }

    /** Its pack's namespace. */
    public String namespace() {
        return namespace;
    }

    /** What a player types between colons. */
    public String name() {
        return name;
    }

    /** {@code <namespace:name>}, the form it takes in a string. */
    public String token() {
        return "<" + namespace + ":" + name + ">";
    }

    /**
     * The picture's pixels: 4 channels, straight alpha, rows top first, its first frame where it moves. Shared and
     * read-only; read it by index, never by moving its position.
     *
     * <p>The first call decodes it, on the calling thread. Null where the file would not decode.</p>
     */
    @Nullable
    public CgImageData image() {
        CgImageData first = image;
        // Two threads asking at once each decode it, and either copy serves
        if (first == null) image = first = decodeFirst();
        return first == FAILED ? null : first;
    }

    private CgImageData decodeFirst() {
        String problem;
        try (CgFrameReader frames = CgImageCodecs.open(file, CgDecodeRequest.of(token()).caps(CgImageCaps.strict()))) {
            if (frames.next()) return kept(frames.pixels(), frames.info().width(), frames.info().height());
            problem = frames.problem() == null ? "no frames" : frames.problem();
        } catch (CgImageException e) {
            problem = e.getMessage();
        }
        LogManager.getLogger("CrystalGraphics").warn("[crystalgraphics] emoji: {}: {}", token(), problem);
        return FAILED;
    }

    /** A read-only copy of a frame's pixels, shrunk to this emoji's size where the file is larger (an icon). */
    private CgImageData kept(byte[] rgba, int fileWidth, int fileHeight) {
        ByteBuffer pixels = ByteBuffer.allocateDirect(fileWidth * fileHeight * 4).order(ByteOrder.nativeOrder());
        pixels.put(rgba, 0, fileWidth * fileHeight * 4).flip();
        CgImageData data = new CgImageData(pixels, fileWidth, fileHeight, 4);
        if (fileWidth != width || fileHeight != height) data = CgTextureIO.resize(data, width, height, false);
        return new CgImageData(data.pixels().asReadOnlyBuffer().order(ByteOrder.nativeOrder()), data.width(),
                data.height(), 4);
    }

    /** The picture's width in pixels, as kept ({@link CgEmojiPack#KEPT_SIDE}). */
    public int width() {
        return width;
    }

    /** The picture's height in pixels, as kept. */
    public int height() {
        return height;
    }

    @Override
    public String toString() {
        return token();
    }
}
