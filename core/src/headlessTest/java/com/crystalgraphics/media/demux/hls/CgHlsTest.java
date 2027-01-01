package com.crystalgraphics.media.demux.hls;

import com.crystalgraphics.storage.web.CgByteSource;
import org.junit.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class CgHlsTest {

    private final Map<String, byte[]> files = new HashMap<>();

    private void file(String name, String text) {
        files.put(name, text.getBytes(StandardCharsets.UTF_8));
    }

    private CgHlsSource at(String url) {
        return new CgHlsSource(url, name -> {
            byte[] bytes = files.get(name);
            if (bytes == null) throw new IOException("no " + name);
            return CgByteSource.of(bytes);
        });
    }

    private static String drain(CgByteSource stream) throws IOException {
        StringBuilder out = new StringBuilder();
        ByteBuffer block = ByteBuffer.allocate(3);
        long at = 0;
        for (int n; (n = stream.read(at, (ByteBuffer) block.clear())) >= 0; at += n) {
            out.append(new String(block.array(), 0, n, StandardCharsets.UTF_8));
        }
        return out.toString();
    }

    @Test
    public void aMasterListsVariantsAndItsSeparateAudio() throws IOException {
        CgHlsPlaylist list = CgHlsPlaylist.parse("#EXTM3U\r\n"
                + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Eng, main\",LANGUAGE=\"en\",DEFAULT=YES,URI=\"en.m3u8\"\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS=\"avc1.4d401e,mp4a.40.2\",AUDIO=\"a\"\n"
                + "low.m3u8\n");
        assertTrue(list.master());
        assertEquals(new CgHlsPlaylist.Variant("low.m3u8", 800000, 640, 360, "avc1.4d401e,mp4a.40.2", "a"),
                list.variants().get(0));
        assertEquals("Eng, main", list.audio().get(0).name());
    }

    @Test
    public void segmentsAreOneFileWithTheirInitialisationAndRanges() throws IOException {
        file("v/all", "IIaaabbb");
        file("v/last", "cc");
        file("v/list.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MAP:URI=\"all\",BYTERANGE=\"2@0\"\n"
                + "#EXTINF:4,\n#EXT-X-BYTERANGE:3@2\nall\n#EXTINF:4,\n#EXT-X-BYTERANGE:3\nall\n"
                + "#EXTINF:1.5,\nlast\n#EXT-X-ENDLIST\n");
        CgHlsSource at = at("v/list.m3u8");
        try (CgHlsStream stream = new CgHlsStream(at, at.load(), 0)) {
            assertEquals("IIaaabbbcc", drain(stream));
        }
        try (CgHlsStream stream = new CgHlsStream(at, at.load(), 2)) {
            assertEquals("IIcc", drain(stream));
        }
    }

    @Test
    public void aDiscontinuityNumbersWhatFollows() throws Exception {
        CgHlsPlaylist list = CgHlsPlaylist.parse("#EXTM3U\n#EXT-X-DISCONTINUITY-SEQUENCE:5\n"
                + "#EXTINF:1,\na.ts\n#EXT-X-DISCONTINUITY\n#EXTINF:1,\nb.ts\n#EXTINF:1,\nc.ts\n");
        assertEquals(5, list.segments().get(0).period());
        assertEquals(6, list.segments().get(1).period());
        assertEquals(6, list.segments().get(2).period());
    }

    @Test
    public void anAesSegmentIsDecrypted() throws Exception {
        byte[] key = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                new IvParameterSpec(ByteBuffer.allocate(16).putLong(8, 7).array()));
        files.put("k", key);
        files.put("s", cipher.doFinal("secret words".getBytes(StandardCharsets.UTF_8)));
        file("l.m3u8", "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:7\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:1,\ns\n#EXT-X-ENDLIST\n");
        CgHlsSource at = at("./l.m3u8");
        files.put("./k", files.get("k"));
        files.put("./s", files.get("s"));
        files.put("./l.m3u8", files.get("l.m3u8"));
        try (CgHlsStream stream = new CgHlsStream(at, at.load(), 7)) {
            assertEquals("secret words", drain(stream));
        }
    }

    @Test
    public void aLivePlaylistIsReadAgainForMore() throws IOException {
        file("v/a", "a");
        file("v/b", "b");
        file("v/live.m3u8", "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXTINF:1,\na\n");
        CgHlsSource at = at("v/live.m3u8");
        try (CgHlsStream stream = new CgHlsStream(at, at.load(), 0)) {
            file("v/live.m3u8", "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:1\n#EXTINF:1,\nb\n#EXT-X-ENDLIST\n");
            assertEquals("ab", drain(stream));
        }
    }

    @Test
    public void addressesStayWithinWhatThePlaylistMayName() throws IOException {
        assertEquals("https://h/v/a.ts", at("https://h/v/l.m3u8").resolve("a.ts"));
        assertEquals("mymod:v/a.ts", at("mymod:v/l.m3u8").resolve("a.ts"));
        assertEquals("mymod:a.ts", at("mymod:l.m3u8").resolve("a.ts"));
        for (String outside : new String[] {"/etc/passwd", "C:/secret", "file:///secret"}) {
            try {
                at("mymod:v/l.m3u8").resolve(outside);
                fail(outside);
            } catch (IOException expected) {
                // refused
            }
        }
    }

    @Test(expected = IOException.class)
    public void sampleEncryptionIsRefusedByName() throws IOException {
        CgHlsPlaylist.parse("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\"\n");
    }

    @Test
    public void theOriginalSoundStartsWhereNoneIsTheDefault() throws IOException {
        // As YouTube writes it: every language AUTOSELECT, none DEFAULT, the original said in a tag or the name
        CgHlsPlaylist master = CgHlsPlaylist.parse("#EXTM3U\n"
                + "#EXT-X-MEDIA:URI=\"ar\",TYPE=AUDIO,GROUP-ID=\"a\",LANGUAGE=\"ar\",NAME=\"x - dubbed-auto\",DEFAULT=NO\n"
                + "#EXT-X-MEDIA:URI=\"en\",TYPE=AUDIO,GROUP-ID=\"a\",LANGUAGE=\"en-US\",NAME=\"American English - original\",DEFAULT=NO\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=\"a\"\nv\n");
        List<CgHlsPlaylist.Rendition> heard = CgHlsDemuxer.audioOf(master, master.variants().get(0));
        assertEquals("en", heard.get(0).uri());
        assertEquals("English (US) original", CgHlsDemuxer.label(heard.get(0)));
        assertEquals("Arabic (auto-dubbed)", CgHlsDemuxer.label(heard.get(1)));
    }

    @Test
    public void packedAudioSaysWhereItBegins() {
        byte[] owner = "com.apple.streaming.transportStreamTimestamp\0".getBytes(StandardCharsets.US_ASCII);
        int frame = owner.length + 8;
        // ID3v2.4: a header, then one PRIV frame of 90 kHz ticks
        ByteBuffer tag = ByteBuffer.allocate(10 + 10 + frame + 2);
        tag.put("ID3".getBytes(StandardCharsets.US_ASCII)).put((byte) 4).put((byte) 0).put((byte) 0).putInt(10 + frame);
        tag.put("PRIV".getBytes(StandardCharsets.US_ASCII)).putInt(frame).putShort((short) 0).put(owner).putLong(900_000);
        assertEquals(10_000_000L, CgHlsStream.packedTime(tag.array()));
        assertEquals("a transport stream has its own", -1, CgHlsStream.packedTime(new byte[] {0x47, 0x40, 0, 0x10, 0, 0, 0, 0, 0, 0, 0}));
        assertEquals(-1, CgHlsStream.packedTime(new byte[] {'I', 'D', '3', 4, 0, 0, 127, 127, 127, 127, 'P', 'R'}));
    }
}
