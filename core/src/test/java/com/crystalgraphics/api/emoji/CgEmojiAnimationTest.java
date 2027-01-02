package com.crystalgraphics.api.emoji;

import com.crystalgraphics.api.canvas.CgCanvas;
import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.font.CgGlyphPlacement;
import com.crystalgraphics.api.text.CgText;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.asset.load.CgAssetRef;
import com.crystalgraphics.asset.load.CgLoadPriority;
import com.crystalgraphics.asset.load.CgVfxAssets;
import com.crystalgraphics.asset.registry.CgAssetRegistry;
import com.crystalgraphics.asset.registry.CgAssetSource;
import com.crystalgraphics.asset.kind.CgLookKinds;
import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.gpu.resource.CgTextureDesc;
import com.crystalgraphics.platform.rhi.CgRHI;
import com.crystalgraphics.platform.rhi.format.CgFormat;
import com.crystalgraphics.platform.rhi.nulldrv.CgNullRHI;
import com.crystalgraphics.render.graph.CgGraphTexture;
import com.crystalgraphics.render.graph.CgLoad;
import com.crystalgraphics.render.graph.CgRecording;
import com.crystalgraphics.settings.CgGraphicsSettings;
import com.crystalgraphics.text.cache.CgFontRegistry;
import com.crystalgraphics.util.io.CgTextureIO.CgImageData;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

/** A pack's animated emoji: every format taken, its frames the file's, playing in text on its own clock. */
public class CgEmojiAnimationTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private CgNullRHI device;
    private CgVfxAssets assets;
    private CgAssetRegistry registry;
    private CgFont font;

    @Before
    public void install() throws Exception {
        if (!CgRHI.installed()) {
            device = new CgNullRHI(64, 64).withoutLog();
            CgRHI.install(device);
        }
        CgEmojiPacks.install();
        registry = new CgAssetRegistry();
        assets = new CgVfxAssets(registry);
        CgVfxAssets.install(assets);
        try (InputStream in = CgEmojiAnimationTest.class.getResourceAsStream("/fonts/IBMPlexSans-Regular.ttf")) {
            font = CgFont.load(in.readAllBytes(), "/fonts/IBMPlexSans-Regular.ttf", CgFontStyle.REGULAR, 32);
        }
    }

    @After
    public void forget() {
        CgGraphicsSettings.ANIMATE_PICTURES.var().set(true);
        font.dispose();
        CgVfxAssets.install(new CgVfxAssets(new CgAssetRegistry()));
        if (device != null) {
            device.close();
            CgRHI.install(null);
        }
    }

    @Test
    public void everyFormatIsAnEmoji() throws Exception {
        CgEmojiPack pack = pack();

        assertEquals(30, pack.find("gif").frames());
        assertEquals(30, pack.find("webp").frames());
        assertEquals(5, pack.find("apng").frames());
        assertEquals(1, pack.find("png").frames());
        assertEquals(1, pack.find("jpg").frames());
        assertEquals(1, pack.find("still").frames());
        assertNull(pack.find("png").timeline());
        // Each frame its own atlas cell, no two emoji sharing one
        CgEmoji gif = pack.find("gif"), webp = pack.find("webp");
        assertTrue(gif.serial() + gif.frames() <= webp.serial() || webp.serial() + webp.frames() <= gif.serial());
    }

    @Test
    public void aGifsFramesAreItsOwn() throws Exception {
        CgImageData[] frames = pack().find("gif").framePixels(32);

        assertEquals(30, frames.length);
        for (int i : new int[]{0, 7, 29}) assertSameLook(reference("emoji-bounce.gif." + i + ".png"), frames[i]);
    }

    @Test
    public void onlyAGifOverTheLimitIsKeptAsWebp() throws Exception {
        CgEmojiPack pack = pack();

        assertEquals('G', pack.find("gif").file()[0]);
        assertEquals('R', pack.find("heavy").file()[0]);   // RIFF: the WebP drops the padding
        assertEquals(30, pack.find("heavy").frames());
    }

    @Test
    public void itPlaysByItsClock() throws Exception {
        CgEmoji gif = pack().find("gif");
        long each = gif.timeline().startMs(1);
        gif.playback().pause();
        gif.playback().seek(each * 7);

        assertEquals(7, gif.frameAt(0));
        assertFalse(gif.animatingAt(0));
        gif.playback().play();
        assertTrue(gif.animatingAt(0));
        assertFalse(pack().find("png").animatingAt(0));

        CgGraphicsSettings.ANIMATE_PICTURES.var().set(false);
        assertEquals(0, gif.frameAt(0));
        assertFalse(gif.animatingAt(0));
    }

    @Test
    public void theAtlasHoldsACellPerFrameAndGivesTheOneShowing() throws Exception {
        CgEmoji gif = pack().find("gif");
        long each = gif.timeline().startMs(1);
        gif.playback().pause();
        CgFontRegistry glyphs = new CgFontRegistry(1024);

        assertNull("made on a worker", glyphs.resolveEmoji(gif, 24, 1));
        assertTrue(glyphs.awaitAsyncGlyphs(10_000));
        glyphs.tickFrame(2);
        Object first = glyphs.resolveEmoji(gif, 24, 3);
        gif.playback().seek(each * 7);
        Object eighth = glyphs.resolveEmoji(gif, 24, 3);

        assertNotNull(first);
        assertNotNull("every frame was made at once", eighth);
        assertNotEquals(first, eighth);
        glyphs.releaseAll();
    }

    /** A zoom asks for a size not made yet: the last one made is drawn meanwhile, still or playing. */
    @Test
    public void anotherSizesCellStandsInWhileANewSizeIsMade() throws Exception {
        CgFontRegistry glyphs = new CgFontRegistry(1024);
        for (String name : new String[]{"gif", "png"}) {
            CgEmoji emoji = pack().find(name);
            int small = name.equals("png") ? 12 : 24;
            glyphs.resolveEmoji(emoji, small, 1);
            assertTrue(glyphs.awaitAsyncGlyphs(10_000));
            glyphs.tickFrame(2);
            assertNotNull(glyphs.resolveEmoji(emoji, small, 3));

            CgGlyphPlacement standIn = glyphs.resolveEmoji(emoji, small + 1, 3);
            assertNotNull(name + " left a hole", standIn);
            assertEquals(small, standIn.key().getFontKey().getTargetPx(), 0f);
            assertTrue(glyphs.isEmojiStandIn(emoji, small + 1, standIn));

            assertTrue(glyphs.awaitAsyncGlyphs(10_000));
            glyphs.tickFrame(4);
            CgGlyphPlacement made = glyphs.resolveEmoji(emoji, small + 1, 5);
            assertEquals(small + 1, made.key().getFontKey().getTargetPx(), 0f);
            assertFalse(glyphs.isEmojiStandIn(emoji, small + 1, made));
        }
        glyphs.releaseAll();
    }

    /** A stand-in is painted again and is no hole. */
    @Test
    public void textDrawnFromAStandInIsDegradedAndWhole() throws Exception {
        pack();
        CgText text = CgText.of(CgTextLayout.of("<shop:gif>", CgFontFamily.of(font)).build());
        CgCanvas canvas = canvas();
        draw(canvas, text);
        settleGlyphs();
        draw(canvas, text);

        long degraded = canvas.degradedDraws(), holes = canvas.incompleteDraws();
        canvas.save().scale(0.75f, 0.75f);
        draw(canvas, text);
        canvas.restore();
        assertEquals(holes, canvas.incompleteDraws());
        assertEquals(degraded + 1, canvas.degradedDraws());
    }

    @Test
    public void textHoldingOneIsDrawnAgainWhileItPlays() throws Exception {
        CgEmoji gif = pack().find("gif");
        CgText text = CgText.of(CgTextLayout.of("hi <shop:gif>", CgFontFamily.of(font)).build());
        CgCanvas canvas = canvas();
        draw(canvas, text);
        settleGlyphs();

        long live = canvas.liveDraws(), playback = canvas.playbackDraws();
        draw(canvas, text);
        assertEquals("the first of two draws playing", live + 1, canvas.liveDraws());
        assertEquals(playback + 1, canvas.playbackDraws());
        // The second draw comes from the placement cache and still counts
        draw(canvas, text);
        assertEquals(live + 2, canvas.liveDraws());

        gif.playback().pause();
        draw(canvas, text);
        assertEquals("held: nothing to redraw it for", live + 2, canvas.liveDraws());
        assertEquals("but a play would", playback + 3, canvas.playbackDraws());

        CgText still = CgText.of(CgTextLayout.of("hi <shop:png>", CgFontFamily.of(font)).build());
        draw(canvas, still);
        assertEquals(playback + 3, canvas.playbackDraws());
    }

    /** The shared registry's frames only go forward, whichever test ticks it. */
    private static long frame = 1_000;

    /** Glyphs stay pending until a frame commits them. */
    private void settleGlyphs() throws InterruptedException {
        until(() -> {
            CgFontRegistry.get().tickFrame(frame++);
            return CgFontRegistry.get().getPendingAsyncGlyphCount() == 0;
        });
    }

    private CgCanvas canvas() {
        CgCanvas canvas = new CgCanvas();
        canvas.begin(new CgRecording(), CgGraphTexture.requested("emoji", CgTextureDesc.of(256, 256, CgFormat.RGBA8_UNORM)),
                CgLoad.CLEAR, new CgCamera().screenLens(256, 256), 1f);
        return canvas;
    }

    private static void draw(CgCanvas canvas, CgText text) {
        canvas.text(text, 10, 10);
    }

    private CgEmojiPack pack() throws Exception {
        CgEmojiPack loaded = CgEmojiPacks.pack("shop");
        if (loaded != null) return loaded;
        Path ns = folder.newFolder("shop").toPath();
        Path emoji = ns.resolve("ui/emoji");
        Files.createDirectories(emoji);
        copy("emoji-bounce.gif", emoji.resolve("gif.gif"));
        copy("emoji-bounce.webp", emoji.resolve("webp.webp"));
        copy("apng-delays.png", emoji.resolve("apng.apng"));
        write(emoji.resolve("png.png"), "png");
        write(emoji.resolve("jpg.jpeg"), "jpg");
        write(emoji.resolve("still.gif"), "gif");
        tinyGif(emoji.resolve("tiny.gif"));
        padded(emoji.resolve("gif.gif"), emoji.resolve("heavy.gif"), 256 * 1024);
        registry.scan("shop", ns, CgAssetSource.DEV);
        CgAssetRef<CgEmojiPack> ref = assets.declare(CgLookKinds.EMOJI_PACK, "shop:pack");
        assets.load(Collections.singletonList(ref), CgLoadPriority.PREFETCH);
        until(() -> ref.loaded() != null);
        return ref.loaded();
    }

    /** {@code gif} grown past {@code bytes} by a comment it still plays with. */
    private static void padded(Path gif, Path into, int bytes) throws IOException {
        byte[] file = Files.readAllBytes(gif);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(file, 0, file.length - 1);               // before the trailer
        out.write(0x21);
        out.write(0xFE);
        for (int written = 0; written < bytes; written += 255) {
            out.write(255);
            out.write(new byte[255]);
        }
        out.write(0);
        out.write(0x3B);
        Files.write(into, out.toByteArray());
    }

    /** Two 2x2 frames, black then white. */
    private static void tinyGif(Path file) throws IOException {
        ImageWriter gif = ImageIO.getImageWritersByFormatName("gif").next();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(file.toFile())) {
            gif.setOutput(out);
            gif.prepareWriteSequence(null);
            for (int i = 0; i < 2; i++) {
                BufferedImage frame = new BufferedImage(2, 2, BufferedImage.TYPE_BYTE_BINARY);
                for (int x = 0; x < 2; x++) frame.setRGB(x, i, 0xFFFFFFFF);
                gif.writeToSequence(new IIOImage(frame, null, null), null);
            }
            gif.endWriteSequence();
        } finally {
            gif.dispose();
        }
    }

    private static void write(Path file, String format) throws IOException {
        ImageIO.write(new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), format, file.toFile());
    }

    private static void copy(String fixture, Path to) throws IOException {
        try (InputStream in = CgEmojiAnimationTest.class.getResourceAsStream("/images/" + fixture)) {
            Files.write(to, in.readAllBytes());
        }
    }

    private static BufferedImage reference(String name) throws IOException {
        try (InputStream in = CgEmojiAnimationTest.class.getResourceAsStream("/images/" + name)) {
            return ImageIO.read(in);
        }
    }

    /** The same colours and alpha, colour not counting where nothing shows. */
    private static void assertSameLook(BufferedImage want, CgImageData got) {
        assertEquals(want.getWidth(), got.width());
        assertEquals(want.getHeight(), got.height());
        for (int y = 0; y < got.height(); y++) {
            for (int x = 0; x < got.width(); x++) {
                int p = (y * got.width() + x) * 4, argb = want.getRGB(x, y);
                int a = got.pixels().get(p + 3) & 0xFF;
                assertEquals("alpha at " + x + "," + y, argb >>> 24, a);
                if (a == 0) continue;
                int rgb = (got.pixels().get(p) & 0xFF) << 16 | (got.pixels().get(p + 1) & 0xFF) << 8
                        | got.pixels().get(p + 2) & 0xFF;
                assertEquals("colour at " + x + "," + y, argb & 0xFFFFFF, rgb);
            }
        }
    }

    private void until(BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (!done.getAsBoolean()) {
            assets.drain();
            assets.publish();
            assertTrue("did not settle", System.nanoTime() < deadline);
            Thread.sleep(1);
        }
    }
}
