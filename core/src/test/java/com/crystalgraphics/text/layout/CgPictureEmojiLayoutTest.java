package com.crystalgraphics.text.layout;

import com.crystalgraphics.api.emoji.CgEmoji;
import com.crystalgraphics.api.emoji.CgEmojiPack;
import com.crystalgraphics.api.emoji.CgEmojiPacks;
import com.crystalgraphics.api.font.CgFont;
import com.crystalgraphics.api.font.CgFontFamily;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.text.CgBakedGlyphs;
import com.crystalgraphics.api.text.CgTextLayout;
import com.crystalgraphics.asset.load.CgAssetRef;
import com.crystalgraphics.asset.load.CgVfxAssets;
import com.crystalgraphics.asset.registry.CgAssetRegistry;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** A {@code <:name:namespace>} token is one glyph an em wide, its picture's. */
public class CgPictureEmojiLayoutTest {

    private static final String TOKEN = "<:kek:testpack>";

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private CgFont plex;
    private CgVfxAssets assets;

    @Before
    public void install() throws Exception {
        assets = new CgVfxAssets(new CgAssetRegistry());
        CgVfxAssets.install(assets);
        try (InputStream in = CgPictureEmojiLayoutTest.class.getResourceAsStream("/fonts/IBMPlexSans-Regular.ttf")) {
            plex = CgFont.load(in.readAllBytes(), "/fonts/IBMPlexSans-Regular.ttf", CgFontStyle.REGULAR, 32);
        }
    }

    @After
    public void forget() {
        plex.dispose();
        CgVfxAssets.install(new CgVfxAssets(new CgAssetRegistry()));
    }

    @Test
    public void aTokenIsOneGlyphAnEmWide() throws Exception {
        CgEmoji kek = loadPack();
        CgTextLayout layout = layout("ab " + TOKEN + " cd");
        CgBakedGlyphs baked = layout.baked();

        assertEquals("a b space, the picture, space c d", 7, baked.glyphCount());
        assertSame(kek, baked.emoji()[3]);
        assertNull(baked.emoji()[2]);
        assertEquals("one em", layout("ab ").totalWidth() + 32f + layout(" cd").totalWidth(), layout.totalWidth(), 0.5f);
    }

    @Test
    public void textLaidOutBeforeItsPackIsLaidOutAgain() throws Exception {
        assertEquals("no pack: the token is its own characters", TOKEN.length(), layout(TOKEN).baked().glyphCount());
        assertNull(layout(TOKEN).baked().emoji());

        loadPack();

        assertEquals(1, layout(TOKEN).baked().glyphCount());
    }

    @Test
    public void aTokenNamingNothingAndOneNotAskedForStayText() throws Exception {
        loadPack();
        assertNull(layout("<:nope:testpack>").baked().emoji());
        assertNull(CgTextLayout.of(TOKEN, family()).emoji(false).build().baked().emoji());
    }

    @Test
    public void aLineNeverBreaksInsideOne() throws Exception {
        loadPack();
        CgTextLayout layout = CgTextLayout.of("aaaa " + TOKEN + TOKEN, family()).maxWidth(40f).build();

        int pictures = 0;
        for (int i = 0; i < layout.baked().glyphCount(); i++) {
            if (layout.baked().emoji()[i] != null) pictures++;
        }
        assertEquals(2, pictures);
        assertTrue("each on a line of its own", layout.baked().lineStart().length - 1 >= 3);
    }

    private CgFontFamily family() {
        return CgFontFamily.of(plex);
    }

    private CgTextLayout layout(String text) {
        return CgTextLayout.of(text, family()).build();
    }

    private CgEmoji loadPack() throws Exception {
        Path pack = folder.newFolder("testpack").toPath();
        ImageIO.write(new BufferedImage(48, 48, BufferedImage.TYPE_INT_ARGB), "png", Files.createFile(pack.resolve("kek.png")).toFile());
        CgAssetRef<CgEmojiPack> ref = CgEmojiPacks.mount(pack);
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (ref.loaded() == null) {
            assets.drain();
            assertTrue("did not load: " + ref.failure(), System.nanoTime() < deadline);
            Thread.sleep(1);
        }
        return ref.loaded().find("kek");
    }
}
