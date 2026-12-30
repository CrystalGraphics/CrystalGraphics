package com.crystalgraphics.media.image;

import com.crystalgraphics.media.image.codec.CgImageCaps;
import com.crystalgraphics.storage.web.CgWeb;
import com.crystalgraphics.svg.SvgPicture;
import com.crystalgraphics.svg.style.SvgBasicStyleSource;
import com.crystalgraphics.util.io.CgIO;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.Executor;
import java.util.function.IntSupplier;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Who a picture is from decides how large it may be. Headers only: nothing here decodes a large one. */
public class CgImageOriginTest {

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    private Executor before;
    private Path folder;

    @Before
    public void setUp() throws IOException {
        before = CgImages.workers;
        CgImages.workers = Runnable::run;
        folder = temp.newFolder("origin").toPath();
        CgIO.mount("origintest", folder);
    }

    @After
    public void tearDown() {
        CgImages.workers = before;
    }

    @Test
    public void onlyOurOwnPicturesMayPass256MiB() throws IOException {
        // 10240 x 10240 is 400 MiB decoded
        byte[] png = png(10240, 10240);
        Files.write(folder.resolve("huge.png"), png);
        String data = "data:image/png;base64," + Base64.getEncoder().encodeToString(png);

        assertReads("origintest:huge.png");
        assertReads(data);
        assertRefused(CgWeb.ofServer(data));
        assertEquals(CgImageCaps.web(), CgImageCaps.forPath("https://example.com/huge.png"));
        assertEquals(CgImageCaps.web(), CgImageCaps.forPath(CgWeb.ofServer("https://example.com/huge.png")));
    }

    @Test
    public void ourOwnIsStillHeldToWhatOneBufferCanHold() throws IOException {
        Files.write(folder.resolve("over.png"), png(30000, 30000));
        assertRefused("origintest:over.png");
        Files.write(folder.resolve("long.png"), png(40000, 100));
        assertReads("origintest:long.png");
    }

    @Test
    public void anSvgFromOutsideMarksThePicturesInsideIt() throws Exception {
        String data = "data:image/png;base64,AAAA";
        String svg = "<svg xmlns='http://www.w3.org/2000/svg' width='10' height='10'><image href='" + data + "'/></svg>";
        assertEquals(CgWeb.ofServer(data), SvgPicture.untrusted(svg, "theirs", null).document().pictureHref(data));
        assertEquals(data, SvgPicture.parse(svg).document().pictureHref(data));
        // The copy a running engine draws is read again, and is still theirs
        assertEquals(CgWeb.ofServer(data),
                SvgPicture.untrusted(svg, "theirs", null).styled(new SvgBasicStyleSource()).pictureHref(data));
        assertEquals("origintest:a.png", SvgPicture.untrusted(svg, "theirs", null).document().pictureHref("origintest:a.png"));
    }

    @Test
    public void runningOutOfMemoryFailsThePicture() throws IOException {
        Files.write(folder.resolve("any.png"), png(8, 8));
        IntSupplier device = CgImage.deviceSide;
        CgImage.deviceSide = () -> {
            throw new OutOfMemoryError("test");
        };
        try {
            CgImage image = CgImages.of("origintest:any.png");
            assertFalse(image.ready());
            assertNotNull(image.error());
            assertTrue(image.error(), image.error().contains("memory"));
            image.release();
        } finally {
            CgImage.deviceSide = device;
        }
    }

    private static void assertReads(String path) {
        CgImage image = CgImages.of(path);
        image.width();                                // the first ask reads the header
        assertTrue(path + ": " + image.error(), image.width() > 0);
        assertNull(image.error());
        image.release();
    }

    private static void assertRefused(String path) {
        CgImage image = CgImages.of(path);
        image.width();
        assertNotNull(image.error());
        image.release();
    }

    /** A PNG with a true header and no pixels. */
    private static byte[] png(int width, int height) throws IOException {
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        DataOutputStream ihdr = new DataOutputStream(header);
        ihdr.writeInt(width);
        ihdr.writeInt(height);
        ihdr.write(new byte[] {8, 6, 0, 0, 0});
        ByteArrayOutputStream pixels = new ByteArrayOutputStream();
        try (DeflaterOutputStream zip = new DeflaterOutputStream(pixels, new Deflater())) {
            zip.write(new byte[64]);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[] {(byte) 137, 'P', 'N', 'G', 13, 10, 26, 10});
        chunk(out, "IHDR", header.toByteArray());
        chunk(out, "IDAT", pixels.toByteArray());
        chunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static void chunk(ByteArrayOutputStream out, String type, byte[] body) throws IOException {
        DataOutputStream data = new DataOutputStream(out);
        byte[] name = type.getBytes(StandardCharsets.US_ASCII);
        CRC32 crc = new CRC32();
        crc.update(name);
        crc.update(body);
        data.writeInt(body.length);
        data.write(name);
        data.write(body);
        data.writeInt((int) crc.getValue());
    }
}
