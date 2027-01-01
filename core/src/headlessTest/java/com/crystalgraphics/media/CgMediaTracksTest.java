package com.crystalgraphics.media;

import java.nio.ByteBuffer;
import com.crystalgraphics.media.video.CgVideoFrame;
import com.crystalgraphics.media.gpu.CgVideoPixels;
import com.crystalgraphics.media.demux.CgDemuxer;
import com.crystalgraphics.media.demux.CgFfmpegDemuxer;
import com.crystalgraphics.media.subtitle.CgSubtitles;
import com.crystalgraphics.media.subtitle.CgTextCue;
import com.crystalgraphics.storage.web.CgByteSource;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

public class CgMediaTracksTest {

    @Test
    public void webVttAndSubRipReadAlike() {
        List<CgTextCue> vtt = parse("WEBVTT\n\nNOTE a comment\n\nintro\n00:01.000 --> 00:02.500 line:10% align:start\n"
                + "<v Ann>Hello</v>\nthere\n\n00:00:00.500 --> 00:00:00.900\nfirst\n");
        assertEquals(2, vtt.size());
        assertEquals("first", vtt.get(0).plain());
        CgTextCue second = vtt.get(1);
        assertEquals("Hello\nthere", second.plain());
        assertEquals(1, second.start(), 1e-9);
        assertEquals(2.5, second.end(), 1e-9);
        assertEquals(10, second.line(), 0);
        assertEquals(CgTextCue.Align.START, second.align());

        List<CgTextCue> srt = parse("\ufeff1\r\n00:00:01,000 --> 00:00:02,000\r\n{\\an8}<i>top</i> &amp; more\r\n\r\n"
                + "2\r\nnot a time --> 00:00:09,000\r\nskipped\r\n");
        assertEquals(1, srt.size());
        assertEquals("top & more", srt.get(0).plain());
        assertEquals(0, srt.get(0).line(), 0);
    }

    private static List<CgTextCue> parse(String file) {
        return CgSubtitles.parse(file.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void aFilesTracksAndItsEmbeddedCuesAreRead() throws IOException {
        byte[] bytes;
        try (InputStream in = getClass().getResourceAsStream("/media/tracks.mkv")) {
            bytes = in.readAllBytes();
        }
        try (CgByteSource source = CgByteSource.of(bytes); CgDemuxer file = CgFfmpegDemuxer.open(source)) {
            List<CgMediaTrack> tracks = file.tracks();
            assertEquals(3, tracks.size());
            assertEquals("jpn", tracks.get(1).language());
            assertEquals("Second", tracks.get(1).label());
            assertEquals(CgMediaTrack.Kind.TEXT, tracks.get(2).kind());

            CgMediaText text = new CgMediaText();
            text.add(tracks.get(2));
            try (CgDemuxer.AudioDecoder second = file.audio(tracks.get(1).stream(), 48_000, 2);
                 CgDemuxer.Packet packet = file.packet()) {
                assertNotNull(second);
                // Twice over, as a seek back reads them again
                for (int round = 0; round < 2; round++) {
                    while (file.read(packet)) {
                        if (text.takes(packet.track())) {
                            text.packet(packet.track(), packet.time(), packet.duration(), packet.bytes());
                        }
                    }
                    file.seek(0);
                }
            }
            text.show(0);
            List<CgTextCue> shown = new ArrayList<>();
            text.active(0.5, shown);
            assertEquals(1, shown.size());
            assertEquals("first line", shown.get(0).plain());
            assertEquals(0.2, shown.get(0).start(), 0.002);
            assertEquals(0.8, shown.get(0).end(), 0.002);
            shown.clear();
            assertEquals(0, text.active(0.9, shown));
            text.active(1.2, shown);
            assertEquals("second & last", shown.get(0).plain());
        }
    }

    @Test
    public void aFramesPixelsAreTheShadersOnTheCpu() {
        CgVideoFrame frame = new CgVideoFrame();
        frame.describe(0, 0, 4, 4, 8);
        frame.colour(1, false, 1, 1, 2);
        frame.plane(0, 4, 4, 16);
        frame.plane(1, 2, 2, 4);
        frame.plane(2, 2, 2, 4);
        ByteBuffer out = frame.pixels(frame.bytes());
        // Red in limited-range BT.709
        for (int i = 0; i < 16; i++) out.put((byte) 63);
        for (int i = 0; i < 4; i++) out.put((byte) 102);
        for (int i = 0; i < 4; i++) out.put((byte) 240);
        out.flip();
        byte[] small = CgVideoPixels.rgba(frame.copy(), 2, 2);
        assertEquals(255, small[0] & 0xFF, 2);
        assertEquals(0, small[1] & 0xFF, 2);
        assertEquals(0, small[2] & 0xFF, 2);
        assertEquals(255, small[3] & 0xFF);
    }

    @Test
    public void wovenFieldsBlendAndATurnedPictureTurnsClockwise() {
        CgVideoFrame frame = new CgVideoFrame();
        frame.describe(0, 0, 4, 4, 8);
        frame.colour(1, false, 1, 1, 2);
        frame.plane(0, 4, 4, 16);
        frame.plane(1, 2, 2, 4);
        frame.plane(2, 2, 2, 4);
        frame.shape(0, 1, true);
        ByteBuffer out = frame.pixels(frame.bytes());
        for (int i = 0; i < 16; i++) out.put((byte) (i / 4 % 2 == 0 ? 60 : 180));
        for (int i = 0; i < 8; i++) out.put((byte) 128);
        out.flip();
        // A middle line: 60 and 180 blend to 120, limited range
        assertEquals(121, CgVideoPixels.rgba(frame.copy(), 4, 4)[1 * 16] & 0xFF, 2);

        // Black top half, white bottom half, turned a quarter clockwise: white on the left
        frame.shape(90, 1, false);
        out = frame.pixels(frame.bytes());
        for (int i = 0; i < 16; i++) out.put((byte) (i < 8 ? 16 : 235));
        for (int i = 0; i < 8; i++) out.put((byte) 128);
        out.flip();
        byte[] turned = CgVideoPixels.rgba(frame.copy(), 4, 4);
        assertEquals(255, turned[0] & 0xFF, 2);
        assertEquals(0, turned[3 * 4] & 0xFF, 2);
    }
}
