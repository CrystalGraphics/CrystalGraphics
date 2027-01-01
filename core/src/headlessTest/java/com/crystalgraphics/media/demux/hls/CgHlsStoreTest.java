package com.crystalgraphics.media.demux.hls;

import com.crystalgraphics.storage.web.CgByteSource;
import org.junit.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

public class CgHlsStoreTest {

    private final Map<String, AtomicInteger> fetches = new ConcurrentHashMap<>();
    private final CgHlsSource source = new CgHlsSource("https://host/list.m3u8", url -> {
        fetches.computeIfAbsent(url.substring(url.lastIndexOf('/') + 1), k -> new AtomicInteger()).incrementAndGet();
        return CgByteSource.of(url.getBytes());
    });

    private CgHlsStore.Want want(String name) {
        return new CgHlsStore.Want(source, name, 0, -1, 1 << 20);
    }

    private byte[] get(CgHlsStore store, String name) throws IOException {
        return store.get(want(name), opened -> { }, () -> false);
    }

    @Test
    public void aSegmentIsFetchedOnce() throws IOException {
        CgHlsStore store = new CgHlsStore(null);
        byte[] first = get(store, "a.ts");
        assertArrayEquals(first, get(store, "a.ts"));
        assertEquals(1, fetches.get("a.ts").get());
        store.close();
    }

    @Test
    public void whatComesNextIsFetchedAhead() throws Exception {
        CgHlsStore store = new CgHlsStore(null);
        store.ahead("video", List.of(want("b.ts"), want("c.ts")));
        for (int i = 0; i < 500 && !(store.has(want("b.ts")) && store.has(want("c.ts"))); i++) Thread.sleep(10);
        get(store, "c.ts");
        assertEquals(1, fetches.get("b.ts").get());
        assertEquals(1, fetches.get("c.ts").get());
        store.close();
    }
}
