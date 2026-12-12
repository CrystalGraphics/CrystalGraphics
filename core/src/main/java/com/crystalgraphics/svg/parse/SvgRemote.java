package com.crystalgraphics.svg.parse;

import com.crystalgraphics.svg.SvgPicture;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import javax.annotation.Nullable;

import com.crystalgraphics.job.CgJob;
import com.crystalgraphics.job.CgJobLane;
import com.crystalgraphics.storage.web.CgDataUrl;
import com.crystalgraphics.storage.web.CgWeb;
import com.crystalgraphics.storage.web.CgWebResource;
import com.crystalgraphics.storage.web.CgWebUrl;

/** The pictures of {@code http(s)} and {@code data:} URLs, one an address for the run, fetched and read on workers. */
public final class SvgRemote {

    private static final Logger LOGGER = Logger.getLogger(SvgPicture.class.getName());

    // Threads: any
    private static final Map<String, SvgRemote> ALL = new ConcurrentHashMap<>();

    @Nullable
    private volatile SvgPicture picture;
    private volatile boolean done;

    /** Whether {@code path} is a URL this fetches: {@code http}, {@code https} or {@code data:}. */
    public static boolean is(String path) {
        return CgWebUrl.is(path) || CgDataUrl.is(path);
    }

    /** The picture, asked for at the first call; null while it is on its way and where it failed. */
    @Nullable
    public static SvgPicture of(String url) {
        SvgRemote known = ALL.get(url);
        if (known == null) {
            known = new SvgRemote();
            SvgRemote raced = ALL.putIfAbsent(url, known);
            if (raced != null) return raced.picture;
            known.start(url);
        }
        return known.picture;
    }

    /** Whether it is on its way. */
    public static boolean loading(String url) {
        SvgRemote known = ALL.get(url);
        return known == null || !known.done;
    }

    private void start(String url) {
        int hash = url.indexOf('#');
        // A data: URL drops its own fragment; a web one is not sent
        String address = hash < 0 || CgDataUrl.is(url) ? url : url.substring(0, hash);
        // From a worker, so its news needs no job loop on the asking thread, and parsing runs there
        CgJob.executor(CgJobLane.BACKGROUND).execute(() -> {
            try {
                CgWebResource resource = CgWeb.fetch(address).start();
                resource.whenReady(bytes -> CgJob.executor(CgJobLane.BACKGROUND).execute(() -> {
                    read(url, hash < 0 ? null : url.substring(hash + 1), bytes);
                    resource.release();
                })).onFailure(why -> {
                    if (done) return;                    // a newer version that failed changes nothing
                    failed(url, why);
                    resource.release();
                });
            } catch (RuntimeException unfetchable) {
                failed(url, unfetchable.getMessage());
            }
        });
    }

    private void read(String url, @Nullable String id, byte[] bytes) {
        if (done) return;
        try {
            picture = SvgPicture.untrusted(new String(bytes, StandardCharsets.UTF_8), shortened(url), id);
            done = true;
        } catch (Exception | StackOverflowError refused) {
            failed(url, String.valueOf(refused.getMessage()));
        }
    }

    private void failed(String url, String why) {
        done = true;
        LOGGER.warning("SVG " + shortened(url) + " is not drawn: " + why);
    }

    private static String shortened(String url) {
        return url.length() <= 120 ? url : url.substring(0, 120) + "...";
    }
}
