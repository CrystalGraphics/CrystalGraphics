package com.crystalgraphics.storage.web;

import com.crystalgraphics.storage.download.CgDownloads;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * URLs that failed, answered as failed without a request until their backoff passes: a second, doubling to ten
 * minutes; ten minutes at once for {@code 404} and {@code 410}. An unknown host or no route marks the network offline
 * for thirty seconds, unless something else has just been fetched, which says the network is fine.
 */
final class CgWebFailures {

    private static final Logger LOG = LogManager.getLogger("CrystalGraphics");

    static final long FIRST_MILLIS = 1000, LONGEST_MILLIS = 600_000, OFFLINE_MILLIS = 30_000;

    private final LongSupplier clock;
    private final Map<String, Failure> failures = new HashMap<>();
    private long offlineUntil;
    private long reachedAt = Long.MIN_VALUE / 2;

    private record Failure(long until, long delay, String why) {
    }

    CgWebFailures(LongSupplier clock) {
        this.clock = clock;
    }

    /** Why {@code url} is not to be asked for now, or null to ask. */
    @Nullable
    synchronized String blocked(CgWebUrl url) {
        long now = clock.getAsLong();
        Failure failure = failures.get(url.toString());
        if (failure != null && now < failure.until) return failure.why;
        if (now < offlineUntil && !url.host().equals("localhost") && !url.host().equals("127.0.0.1")) {
            return "the network seems to be offline";
        }
        return null;
    }

    synchronized void succeeded(CgWebUrl url) {
        failures.remove(url.toString());
        reachedAt = clock.getAsLong();
        offlineUntil = 0;
    }

    /** Remembers the failure, logs it, and answers it in words. */
    synchronized String failed(CgWebUrl url, Exception failure) {
        long now = clock.getAsLong();
        String why = CgDownloads.describe(failure);
        int status = failure instanceof CgWebException web ? web.status() : 0;
        Failure before = failures.get(url.toString());
        long delay = status == 404 || status == 410 ? LONGEST_MILLIS
                : before == null ? FIRST_MILLIS : Math.min(LONGEST_MILLIS, before.delay * 2);
        if (failures.size() >= 1000) failures.values().removeIf(each -> now >= each.until);
        failures.put(url.toString(), new Failure(now + delay, delay, why));
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if ((cause instanceof UnknownHostException || cause instanceof NoRouteToHostException)
                    && now - reachedAt >= OFFLINE_MILLIS) {
                offlineUntil = now + OFFLINE_MILLIS;
            }
        }
        LOG.warn("Web: {} not fetched, asked again in {} s at the earliest: {}", url, delay / 1000, why);
        return why;
    }
}
