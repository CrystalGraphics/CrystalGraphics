package com.crystalgraphics.media.youtube;

import java.util.Base64;
import com.crystalgraphics.storage.config.CgInMemoryConfigStorage;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class CgYouTubeTest {

    @Test
    public void theChannelsPictureIsReadFromTheWatchPage() {
        String page = "<!DOCTYPE html>{\"videoOwnerRenderer\":{\"thumbnail\":{\"thumbnails\":[{\"url\":"
                + "\"https://yt3.ggpht.com/abc=s48-c-k\",\"width\":48}]}}}";
        String printed = "log\n" + Base64.getEncoder().encodeToString(page.getBytes(StandardCharsets.UTF_8)) + "\n{}\n";
        assertEquals("https://yt3.ggpht.com/abc=s176-c-k", CgYouTube.avatar(printed));
    }

    @Test
    public void onlyAVideoPageIsOne() {
        String id = "aXHecPdLqEs";
        for (String link : new String[] {
                "https://www.youtube.com/watch?v=" + id,
                "https://youtube.com/watch?t=5&v=" + id + "&list=x",
                "https://m.youtube.com/shorts/" + id,
                "https://youtu.be/" + id + "?si=abc",
                "https://www.youtube.com/watch?v=" + id + "]"}) {
            assertEquals(link, id, CgYouTube.id(link));
        }
        assertNull(CgYouTube.id("https://www.youtube.com/@channel"));
        assertNull(CgYouTube.id("https://youtube.com.example.org/watch?v=" + id));
        assertNull(CgYouTube.id("https://example.org/?u=https://youtu.be/" + id));
        assertNull(CgYouTube.id("https://youtu.be/" + id + "x"));
        assertFalse(CgYouTube.plays("file:///etc/passwd"));
    }

    @Test
    public void theMasterPlaylistAndTheTallestWholeFileAreTaken() {
        CgYouTubeVideo found = CgYouTube.read("{\"title\":\"A\",\"is_live\":false,\"formats\":["
                + "{\"protocol\":\"mhtml\",\"ext\":\"mhtml\",\"vcodec\":\"none\",\"acodec\":\"none\"},"
                + "{\"protocol\":\"m3u8_native\",\"ext\":\"mp4\",\"manifest_url\":\"https://m/hls.m3u8\"},"
                + "{\"protocol\":\"https\",\"ext\":\"mp4\",\"vcodec\":\"avc1\",\"acodec\":\"none\",\"height\":1080,\"url\":\"https://f/silent\"},"
                + "{\"protocol\":\"https\",\"ext\":\"mp4\",\"vcodec\":\"avc1\",\"acodec\":\"mp4a\",\"height\":360,\"url\":\"https://f/whole\"}]}");
        assertEquals("https://m/hls.m3u8", found.stream());
        assertEquals("https://f/whole", found.file());
        assertEquals("A", found.title());
        assertFalse(found.live());
        assertEquals(found.stream(), found.best());
    }

    @Test(expected = IllegalStateException.class)
    public void anAddressThatIsNotTheWebIsNotTaken() {
        CgYouTube.read("{\"formats\":[{\"protocol\":\"m3u8\",\"manifest_url\":\"C:/secret\"}]}");
    }

    @Test
    public void anAnswerIsKeptAcrossRunsWhileItsAddressLasts() {
        CgInMemoryConfigStorage storage = new CgInMemoryConfigStorage();
        String stream = "https://manifest.googlevideo.com/api/manifest/hls_variant/expire/20000/x.m3u8";
        new CgYouTubeCache(storage).put("aXHecPdLqEs", new CgYouTubeVideo(stream, "", "A", "", "", false, List.of()), 1000);

        CgYouTubeCache next = new CgYouTubeCache(storage);
        assertEquals(stream, next.get("aXHecPdLqEs", 1000).stream());
        assertNull("an hour is left on it", next.get("aXHecPdLqEs", 20000 - 3600));
        next.drop("aXHecPdLqEs");
        assertNull(next.get("aXHecPdLqEs", 1000));
    }

    @Test
    public void aKeptAddressThatIsNotYouTubesIsNotUsed() {
        CgInMemoryConfigStorage storage = new CgInMemoryConfigStorage();
        new CgYouTubeCache(storage).put("aXHecPdLqEs",
                new CgYouTubeVideo("https://googlevideo.com.example.org/x", "C:/secret", "A", "", "", false, List.of()), 1000);
        assertNull(new CgYouTubeCache(storage).get("aXHecPdLqEs", 1000));
    }

    @Test
    public void captionsAreTheUploadersAndWhatWasHeard() {
        CgYouTubeVideo found = CgYouTube.read("{\"formats\":[{\"protocol\":\"m3u8\",\"manifest_url\":\"https://m/a\","
                + "\"language\":\"en-US\",\"language_preference\":10}],\"automatic_captions\":{"
                + "\"ar-orig\":[{\"ext\":\"vtt\",\"url\":\"https://y/ar\",\"name\":\"Arabic (Original)\"}],"
                + "\"en\":[{\"ext\":\"vtt\",\"url\":\"https://y/translated\",\"name\":\"English\"}],"
                + "\"en-orig\":[{\"ext\":\"srt\",\"url\":\"https://y/srt\"},{\"ext\":\"vtt\",\"url\":\"https://y/en\",\"name\":\"English (Original)\"}]}}");
        assertEquals(List.of(new CgYouTubeVideo.Caption("https://y/en", "en", "English (auto-generated)"),
                new CgYouTubeVideo.Caption("https://y/ar", "ar", "Arabic (auto-generated)")), found.captions());
    }

    @Test
    public void rollingCaptionsKeepTheirWordsAlone() {
        String said = "WEBVTT\n\n00:00:04.640 --> 00:00:08.750 align:start position:0%\n \nM<00:00:05.640><c> um</c>\n\n"
                + "00:00:08.750 --> 00:00:08.760 align:start position:0%\nM um\n \n\n";
        assertEquals("WEBVTT\n\n00:00:04.640 --> 00:00:08.750\nM um\n", CgYouTube.tidy(said));
    }

    @Test
    public void layeredCaptionsAreSaidOnceOnTheirOwnLine() {
        String layer = "00:00:30.681 --> 00:00:31.915\n<c.colorDD1141>\u200B \u200BLipstick?\u200B \u200B</c>\n\n";
        String sung = "00:00:30.681 --> 00:00:30.748 line:0%\n<c.colorDD1141>rippu</c>\n\n";
        assertEquals("WEBVTT\n\n00:00:30.681 --> 00:00:30.748 line:0%\nrippu\n\n00:00:30.681 --> 00:00:31.915\nLipstick?\n",
                CgYouTube.tidy("WEBVTT\n\n" + sung + layer + sung + layer + layer));
    }

    @Test
    public void whatItSaidLosesItsPrefixes() {
        assertEquals("Private video", CgYouTube.why("WARNING: x\nERROR: [youtube] aXHecPdLqEs: Private video\n"));
        assertTrue(CgYouTube.why("").length() > 0);
    }

    @Test
    public void theAnswerAndThePlaylistAreFoundAmongThePagesPrinted() {
        String playlist = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlow.m3u8\n";
        String printed = "[youtube] x: Downloading webpage\n"
                + Base64.getEncoder().encodeToString("<html>".getBytes()) + "\n"
                + Base64.getEncoder().encodeToString(playlist.getBytes()) + "\n"
                + "[info] x: Downloading 1 format(s)\n"
                + "{\"title\": \"a\"}\n";
        assertEquals("{\"title\": \"a\"}", CgYouTube.answer(printed));
        assertEquals(playlist, new String(CgYouTube.master(printed)));
        assertEquals("", CgYouTube.answer("ERROR: nothing\n"));
        assertEquals("", CgYouTube.answer(""));
    }
}
