package com.crystalgraphics.media.image;

import com.crystalgraphics.media.image.frames.CgImageFrames;
import com.crystalgraphics.media.image.codec.CgDecodeRequest;
import com.crystalgraphics.media.image.codec.CgDecodedImage;
import com.crystalgraphics.media.image.codec.CgFrameReader;
import com.crystalgraphics.media.image.codec.CgImageCaps;
import com.crystalgraphics.media.image.codec.CgImageCodecs;
import com.crystalgraphics.media.image.codec.CgImageException;
import com.crystalgraphics.media.image.codec.CgImageInfo;
import org.junit.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Every fixture of a format the codecs read, against its reference frames. */
public class CgImageCodecTest {

    private static final String[] READ = {"png", "jpg", "bmp", "gif", "webp", "avif", "ico", "cur", "jxl"};


    @Test
    public void aCursorSaysWhereItPointsAndAnIconDoesNot() throws IOException {
        for (CgImageFixtures.Fixture fixture : CgImageFixtures.of("ico", "cur")) {
            boolean cursor = fixture.name().endsWith(".cur");
            CgImageInfo info = CgImageCodecs.info(fixture.bytes(), CgDecodeRequest.of(fixture.name()));
            assertEquals(fixture.name(), cursor ? 6 : -1, info.hotspotX());
            assertEquals(fixture.name(), cursor ? 2 : -1, info.hotspotY());
        }
    }

    @Test
    public void everyFixtureDecodesToItsReference() throws IOException {
        List<String> faults = new ArrayList<>();
        int checked = 0;
        for (CgImageFixtures.Fixture fixture : CgImageFixtures.of(READ)) {
            if (fixture.expect().equals("refuse")) continue;
            checked++;
            try {
                check(fixture, faults);
            } catch (CgImageException e) {
                faults.add(e.getMessage());
            }
        }
        assertEquals(String.join("\n", faults), 0, faults.size());
        assertTrue("fixtures found: " + checked, checked >= 40);
    }

    /** A fixture too large to hold whole, read a frame at a time. */
    private static void stream(CgImageFixtures.Fixture fixture, List<String> faults) throws IOException {
        int frames = 0;
        try (CgFrameReader reader = CgImageCodecs.open(fixture.bytes(), CgDecodeRequest.of(fixture.name()))) {
            while (reader.next()) {
                if (reader.durationMs() != fixture.durations()[frames]) faults.add(fixture.name() + ": timing");
                compare(fixture, frames++, ByteBuffer.wrap(reader.pixels()), faults);
            }
            if (frames != fixture.durations().length || reader.problem() != null) {
                faults.add(fixture.name() + ": " + frames + " frames, " + reader.problem());
            }
        }
    }

    private static void check(CgImageFixtures.Fixture fixture, List<String> faults) throws IOException {
        if (4L * fixture.width() * fixture.height() * fixture.durations().length
                > CgImageCaps.strict().maxDecodedBytes()) {
            stream(fixture, faults);
            return;
        }
        CgDecodedImage image = CgImageCodecs.decode(fixture.bytes(), CgDecodeRequest.of(fixture.name()));
        CgImageFrames frames = image.frames();
        String name = fixture.name();
        if (frames.width() != fixture.width() || frames.height() != fixture.height()) {
            faults.add(name + ": " + frames.width() + "x" + frames.height());
            return;
        }
        int whole = frames.count();
        if (fixture.expect().startsWith("partial:")) {
            whole = Integer.parseInt(fixture.expect().substring(8));
            if (image.problem() == null || frames.count() < whole) {
                faults.add(name + ": " + frames.count() + " frames, problem " + image.problem());
                return;
            }
        } else {
            if (image.problem() != null) faults.add(name + ": " + image.problem());
            if (frames.count() != fixture.durations().length) {
                faults.add(name + ": " + frames.count() + " frames, not " + fixture.durations().length);
                return;
            }
            if (frames.loopCount() != fixture.plays()) {
                faults.add(name + ": plays " + frames.loopCount() + ", not " + fixture.plays());
            }
        }
        for (int i = 0; i < whole; i++) {
            if (frames.durationMs(i) != fixture.durations()[i]) {
                faults.add(name + " frame " + i + ": " + frames.durationMs(i) + " ms, not " + fixture.durations()[i]);
            }
            compare(fixture, i, frames.pixels(i), faults);
        }
    }

    private static void compare(CgImageFixtures.Fixture fixture, int frame, ByteBuffer got, List<String> faults)
            throws IOException {
        byte[] expected = fixture.reference(frame);
        if (expected == null) return;
        int wrong = 0;
        for (int p = 0; p < expected.length; p += 4) {
            boolean differs = Math.abs((got.get(p + 3) & 0xFF) - (expected[p + 3] & 0xFF)) > fixture.tolerance();
            // A fully transparent pixel's colour shows nowhere
            for (int k = 0; k < 3 && expected[p + 3] != 0; k++) {
                differs |= Math.abs((got.get(p + k) & 0xFF) - (expected[p + k] & 0xFF)) > fixture.tolerance();
            }
            if (differs) wrong++;
        }
        if (wrong != 0) faults.add(fixture.name() + " frame " + frame + ": " + wrong + " pixels differ");
    }

    @Test
    public void anAvifSeeksToAFrameAndCarriesOn() throws IOException {
        CgImageFixtures.Fixture fixture = CgImageFixtures.of("avif").stream()
                .filter(f -> f.name().equals("avif-delays.avif")).findFirst().orElseThrow(AssertionError::new);
        List<String> faults = new ArrayList<>();
        try (CgFrameReader reader = CgImageCodecs.open(fixture.bytes(), CgDecodeRequest.of(fixture.name()))) {
            for (int to : new int[]{2, 0, 3, 1}) {
                int at = reader.seek(to);
                assertTrue("seek " + to + " gave " + at, at >= 0 && at <= to);
                for (; at <= to; at++) assertTrue(reader.next());
                compare(fixture, to, ByteBuffer.wrap(reader.pixels()), faults);
            }
        }
        assertEquals(String.join("\n", faults), 0, faults.size());
    }

    @Test
    public void headerBombsAreRefusedFromTheHeader() throws IOException {
        int bombs = 0;
        for (CgImageFixtures.Fixture fixture : CgImageFixtures.of(READ)) {
            if (!fixture.expect().equals("refuse")) continue;
            bombs++;
            byte[] file = fixture.bytes();
            assertThrows(fixture.name(), CgImageException.class,
                    () -> CgImageCodecs.info(file, CgDecodeRequest.of(fixture.name())));
        }
        assertTrue(bombs >= 3);
    }

    @Test
    public void capsHold() throws IOException {
        byte[] file = CgImageFixtures.of("png").stream().filter(f -> f.name().equals("apng-delays.png"))
                .findFirst().orElseThrow(AssertionError::new).bytes();
        CgDecodeRequest request = CgDecodeRequest.of("apng-delays.png");
        CgImageCaps caps = request.caps();
        assertEquals(5, CgImageCodecs.info(file, request).frames());
        for (CgImageCaps tight : new CgImageCaps[]{caps.withMaxSide(20), caps.withMaxFrames(4),
                caps.withMaxDecodedBytes(24 * 16 * 4 * 5 - 1), caps.withMaxEncodedBytes(file.length - 1)}) {
            assertThrows(tight.toString(), CgImageException.class,
                    () -> CgImageCodecs.decode(file, request.caps(tight)));
        }
        // The header alone is enough for these
        assertThrows(CgImageException.class, () -> CgImageCodecs.info(file, request.caps(caps.withMaxSide(20))));
        assertThrows(CgImageException.class, () -> CgImageCodecs.info(file, request.caps(caps.withMaxFrames(4))));
        assertThrows(CancellationException.class,() -> CgImageCodecs.decode(file, request.cancelled(() -> true)));
    }

    @Test
    public void aFramePastItsTimeIsRefused() throws IOException {
        for (String extension : READ) {
            CgImageFixtures.Fixture fixture = CgImageFixtures.of(extension).stream()
                    .filter(f -> !f.expect().equals("refuse"))
                    .max(Comparator.comparingInt(f -> length(f))).orElseThrow(AssertionError::new);
            CgDecodeRequest request = CgDecodeRequest.of(fixture.name());
            byte[] file = fixture.bytes();
            assertThrows(fixture.name(), CgImageException.class,
                    () -> CgImageCodecs.decode(file, request.caps(request.caps().withMaxFrameMillis(0))));
        }
    }

    private static int length(CgImageFixtures.Fixture fixture) {
        try {
            return fixture.bytes().length;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    public void aSizeAskedForIsAveraged() throws IOException {
        byte[] file = CgImageFixtures.of("png").stream().filter(f -> f.name().equals("apng-delays.png"))
                .findFirst().orElseThrow(AssertionError::new).bytes();
        CgDecodedImage small = CgImageCodecs.decode(file, CgDecodeRequest.of("apng-delays.png").size(12, 8));
        CgImageInfo info = small.info();
        assertArrayEquals(new int[]{24, 16, 12, 8, 5},
                new int[]{info.width(), info.height(), small.frames().width(), small.frames().height(),
                        small.frames().count()});
        assertEquals(12 * 8 * 4, small.frames().pixels(0).remaining());
    }

    @Test
    public void whatIsNotAPictureFailsByName() {
        CgImageException e = assertThrows(CgImageException.class,
                () -> CgImageCodecs.decode("hello".getBytes(), CgDecodeRequest.of("a.png")));
        assertTrue(e.getMessage(), e.getMessage().contains("a.png"));
    }
}
