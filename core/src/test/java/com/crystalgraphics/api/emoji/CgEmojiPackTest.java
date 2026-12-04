package com.crystalgraphics.api.emoji;

import com.crystalgraphics.asset.kind.CgGameplayKinds;
import com.crystalgraphics.asset.kind.CgLookKinds;
import com.crystalgraphics.asset.load.CgAssetRef;
import com.crystalgraphics.asset.load.CgAssetState;
import com.crystalgraphics.asset.load.CgLoadPriority;
import com.crystalgraphics.asset.load.CgVfxAssets;
import com.crystalgraphics.asset.registry.CgAssetRegistry;
import com.crystalgraphics.asset.registry.CgAssetSource;
import com.crystalgraphics.asset.tree.CgAssetException;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class CgEmojiPackTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private CgAssetRegistry registry;
    private CgVfxAssets assets;

    @Before
    public void install() {
        CgEmojiPacks.install();
        registry = new CgAssetRegistry();
        assets = new CgVfxAssets(registry);
        CgVfxAssets.install(assets);
    }

    @After
    public void forget() {
        CgVfxAssets.install(new CgVfxAssets(new CgAssetRegistry()));
    }

    @Test
    public void aFolderOfPicturesIsAPackNamedByItsFiles() throws Exception {
        Path ns = folder.newFolder("shop").toPath();
        write(ns.resolve("ui/emoji/kek.png"), picture(64, 32, "png"));
        write(ns.resolve("ui/emoji/pepe-sad.jpg"), picture(8, 8, "jpg"));
        write(ns.resolve("ui/emoji/icon.png"), picture(8, 8, "png"));
        registry.scan("shop", ns, CgAssetSource.DEV);

        CgEmojiPack pack = load("shop");

        assertEquals("shop", pack.name());
        assertEquals(List.of("kek", "pepe_sad"), names(pack));
        assertEquals(CgEmojiPack.ICON, pack.icon().name());
        assertSame(pack.icon(), pack.find(CgEmojiPack.ICON));
        assertEquals("<shop:kek>", pack.find("KEK").token());
        assertEquals(64, pack.find("kek").width());
        assertEquals(32, pack.find("kek").height());
        assertTrue(pack.find("kek").image().pixels().isReadOnly());
        assertSame(pack.find("kek"), CgEmojiPacks.find("shop", "kek"));
        assertEquals(List.of(pack), CgEmojiPacks.all());
    }

    @Test
    public void theManifestNamesThePackAndGivesItsList() throws Exception {
        Path ns = folder.newFolder("shop").toPath();
        write(ns.resolve("ui/emoji/pack.yaml"), ("_v: 1\nname: Pakacord!\n"
                + "emoji: { zed: art/2.png, abe: art/1.png, gone: art/9.png, out: ../../secret.png }\n")
                .getBytes(StandardCharsets.UTF_8));
        write(ns.resolve("ui/emoji/art/1.png"), picture(8, 8, "png"));
        write(ns.resolve("ui/emoji/art/2.png"), picture(8, 8, "png"));
        write(ns.resolve("ui/emoji/unlisted.png"), picture(8, 8, "png"));
        write(folder.getRoot().toPath().resolve("secret.png"), picture(8, 8, "png"));
        registry.scan("shop", ns, CgAssetSource.DEV);

        CgEmojiPack pack = load("shop");

        assertEquals("Pakacord!", pack.name());
        assertEquals(List.of("zed", "abe"), names(pack));
        assertSame("no icon: the first emoji", pack.emoji().get(0), pack.icon());
    }

    @Test
    public void whatDoesNotFitIsLeftOut() throws Exception {
        Path ns = folder.newFolder("shop").toPath();
        Path emoji = ns.resolve("ui/emoji");
        write(emoji.resolve("fine.gif"), picture(8, 8, "gif"));
        write(emoji.resolve("a.png"), picture(8, 8, "png"));
        write(emoji.resolve("wide.png"), picture(129, 1, "png"));
        write(emoji.resolve("bitmap.png"), picture(8, 8, "bmp"));
        write(emoji.resolve("broken.png"), new byte[]{1, 2, 3});
        write(emoji.resolve("heavy.png"), padded(picture(8, 8, "png"), 256 * 1024));
        write(emoji.resolve("huge.png"), new byte[CgEmojiPack.MAX_FILE_BYTES + 1]);
        write(emoji.resolve("déjà.png"), picture(8, 8, "png"));
        registry.scan("shop", ns, CgAssetSource.DEV);

        assertEquals(List.of("fine"), names(load("shop")));
    }

    @Test
    public void anIconOverAnEmojisSideIsShrunk() throws Exception {
        Path ns = folder.newFolder("shop").toPath();
        write(ns.resolve("ui/emoji/kek.png"), picture(128, 128, "png"));
        write(ns.resolve("ui/emoji/icon.png"), picture(256, 128, "png"));
        registry.scan("shop", ns, CgAssetSource.DEV);

        CgEmojiPack pack = load("shop");

        assertEquals(128, pack.find("kek").width());
        assertEquals(128, pack.icon().width());
        assertEquals(64, pack.icon().height());
    }

    @Test
    public void aPackWithNoUsableEmojiFails() throws Exception {
        Path ns = folder.newFolder("shop").toPath();
        write(ns.resolve("ui/emoji/icon.png"), picture(8, 8, "png"));
        registry.scan("shop", ns, CgAssetSource.DEV);

        CgAssetRef<CgEmojiPack> ref = assets.declare(CgLookKinds.EMOJI_PACK, "shop:pack");
        assets.load(Collections.singletonList(ref), CgLoadPriority.PREFETCH);
        until(() -> ref.state() == CgAssetState.FAILED);
        assertTrue(CgEmojiPacks.all().isEmpty());
    }

    @Test
    public void aPlayersZipIsAPackOfItsPicturesAlone() throws Exception {
        Path player = folder.newFolder("emoji").toPath();
        // A zip of the folder rather than its files, with an asset of another kind slipped in
        write(player.resolve("Pakacord.zip"), zip("Pakacord/kek.png", picture(8, 8, "png"),
                "Pakacord/cues/boom.yaml", "_v: 1\ntag: pakacord:cue.boom\n".getBytes(StandardCharsets.UTF_8)));

        CgAssetRef<CgEmojiPack> ref = CgEmojiPacks.mount(player.resolve("Pakacord.zip"));
        assertNotNull(ref);
        until(() -> ref.loaded() != null);

        assertEquals(List.of("kek"), names(ref.loaded()));
        assertTrue(registry.entries(CgGameplayKinds.CUE).isEmpty());
        assertEquals(CgAssetSource.PLAYER, registry.entry(CgLookKinds.EMOJI_PACK, "pakacord:pack").source());
        assertEquals("not in the login hash", new CgAssetRegistry().hash("pakacord"), registry.hash("pakacord"));
        try {
            CgEmojiPacks.mount(player.resolve("Pakacord.zip"));
            fail("a second pack under one namespace");
        } catch (CgAssetException expected) {
            // refused
        }
        assertNull(CgEmojiPacks.mount(player.resolve("x.zip").getParent().resolve("x")));
    }

    @Test
    public void aPictureSavedReloadsThePack() throws Exception {
        Path ns = folder.newFolder("assets", "shop").toPath();
        write(ns.resolve("ui/emoji/kek.png"), picture(8, 8, "png"));
        registry.scan("shop", ns, CgAssetSource.DEV);
        CgEmojiPack first = load("shop");
        int generation = CgEmojiPacks.generation();

        write(ns.resolve("ui/emoji/pog.png"), picture(8, 8, "png"));
        assets.saved("shop:ui/emoji/pog.png");
        until(() -> CgEmojiPacks.pack("shop") != first);

        assertEquals(List.of("kek", "pog"), names(CgEmojiPacks.pack("shop")));
        assertTrue(CgEmojiPacks.generation() > generation);
    }

    @Test
    public void thePlayersFolderIsFollowedAsPacksComeAndGo() throws Exception {
        Path player = folder.newFolder("player").toPath();
        Path zip = player.resolve("pakacord.zip");
        write(zip, zip("kek.png", picture(8, 8, "png")));
        CgAssetRef<CgEmojiPack> ref = CgEmojiPacks.mount(zip);
        until(() -> ref.loaded() != null);

        // Read whole and closed: the file can be replaced
        write(zip, zip("pog.png", picture(8, 8, "png")));
        CgEmojiPack first = ref.loaded();
        assets.saved("pakacord:ui/emoji/");
        until(() -> ref.loaded() != first);

        assertEquals(List.of("pog"), names(ref.loaded()));
        Files.delete(zip);
        registry.remove(CgLookKinds.EMOJI_PACK, "pakacord:pack");
        assertTrue(CgEmojiPacks.all().isEmpty());
    }

    @Test
    public void namespacesComeFromFileNames() {
        assertEquals("my_pack", CgEmojiPack.namespaceFor("My Pack.zip"));
        assertNull(CgEmojiPack.namespaceFor("x.zip"));
        assertNull(CgEmojiPack.namespaceFor(".."));
    }

    private CgEmojiPack load(String namespace) throws InterruptedException {
        CgAssetRef<CgEmojiPack> ref = assets.declare(CgLookKinds.EMOJI_PACK, namespace + ":pack");
        assets.load(Collections.singletonList(ref), CgLoadPriority.PREFETCH);
        until(() -> ref.loaded() != null || ref.state() == CgAssetState.FAILED);
        assertNotNull(ref.failure(), ref.loaded());
        return ref.loaded();
    }

    private void until(BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!done.getAsBoolean()) {
            assets.drain();
            assets.publish();
            assertTrue("did not settle", System.nanoTime() < deadline);
            Thread.sleep(1);
        }
    }

    private static List<String> names(CgEmojiPack pack) {
        return pack.emoji().stream().map(CgEmoji::name).toList();
    }

    private static void write(Path file, byte[] bytes) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
    }

    private static byte[] picture(int width, int height, String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, out));
        return out.toByteArray();
    }

    /** {@code png} grown past {@code bytes} by a comment chunk it still reads with. */
    private static byte[] padded(byte[] png, int bytes) throws IOException {
        byte[] body = new byte[bytes];
        body[0] = 'c';
        CRC32 crc = new CRC32();
        crc.update("tEXt".getBytes(StandardCharsets.US_ASCII));
        crc.update(body);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int end = png.length - 12;                       // before IEND
        out.write(png, 0, end);
        DataOutputStream chunk = new DataOutputStream(out);
        chunk.writeInt(body.length);
        chunk.writeBytes("tEXt");
        chunk.write(body);
        chunk.writeInt((int) crc.getValue());
        out.write(png, end, 12);
        return out.toByteArray();
    }

    /** Names and bytes in turn. */
    private static byte[] zip(Object... entries) throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) files.put((String) entries[i], (byte[]) entries[i + 1]);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> e : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
