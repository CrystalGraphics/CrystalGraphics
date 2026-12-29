package com.crystalgraphics.media.image.codec;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * The threads the native decoders decode on, shared, so that many pictures playing do not each take the machine.
 *
 * <pre>{@code
 * int threads = CgDecodeThreads.take();   // at least 1
 * ...
 * CgDecodeThreads.give(threads);          // once, when the reader closes
 * }</pre>
 */
public final class CgDecodeThreads {

    private static final int CORES = Runtime.getRuntime().availableProcessors();
    /** The most one picture decodes on: past this a frame gets little faster. */
    private static final int MOST = Math.max(1, Math.min(4, CORES / 2));
    private static final AtomicInteger HELD = new AtomicInteger();

    private CgDecodeThreads() {
    }

    public static int take() {
        int threads = Math.max(1, Math.min(MOST, CORES - HELD.get()));
        HELD.addAndGet(threads);
        return threads;
    }

    public static void give(int threads) {
        HELD.addAndGet(-threads);
    }
}
