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
import com.crystalgraphics.util.io.CgTextureIO.CgImageData;
import org.apache.logging.log4j.LogManager;

import javax.annotation.Nullable;
import java.nio.ByteOrder;

/**
 * One picture emoji of a {@link CgEmojiPack}.
 *
 * <pre>{@code
 * CgEmoji kek = CgEmojiPacks.find("pakacord", "kek");
 * String written = kek.token();                 // "<pakacord:kek>", what goes into a string
 * CgImageData pixels = kek.image();             // RGBA, its first frame where it moves
 * }</pre>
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

    private final String namespace, name;
    private final CgImageData image;
    /** The picture as kept, decoded again for its cells. */
    private final byte[] file;
    @Nullable
    private final CgImageTimeline timeline;
    private final CgImagePlayback playback = new CgImagePlayback();
    private final int serial;

    CgEmoji(String namespace, String name, CgImageData image, byte[] file, @Nullable CgImageTimeline timeline) {
        this.namespace = namespace;
        this.name = name;
        this.image = image;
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
    public CgImageData pixels(int emPx) {
        return image;
    }

    @Override
    @Nullable
    public CgImageData[] framePixels(int emPx) {
        if (timeline == null) return new CgImageData[]{image};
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
     */
    public CgImageData image() {
        return image;
    }

    /** The picture's width in pixels, as kept ({@link CgEmojiPack#KEPT_SIDE}). */
    public int width() {
        return image.width();
    }

    /** The picture's height in pixels, as kept. */
    public int height() {
        return image.height();
    }

    @Override
    public String toString() {
        return token();
    }
}
