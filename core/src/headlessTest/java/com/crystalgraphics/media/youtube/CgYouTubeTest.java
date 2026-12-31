package com.crystalgraphics.media.youtube;

import com.crystalgraphics.storage.config.CgInMemoryConfigStorage;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class CgYouTubeTest {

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
        new CgYouTubeCache(storage).put("aXHecPdLqEs", new CgYouTubeVideo(stream, "", "A", false), 1000);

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
                new CgYouTubeVideo("https://googlevideo.com.example.org/x", "C:/secret", "A", false), 1000);
        assertNull(new CgYouTubeCache(storage).get("aXHecPdLqEs", 1000));
    }

    @Test
    public void whatItSaidLosesItsPrefixes() {
        assertEquals("Private video", CgYouTube.why("WARNING: x\nERROR: [youtube] aXHecPdLqEs: Private video\n"));
        assertTrue(CgYouTube.why("").length() > 0);
    }
}
