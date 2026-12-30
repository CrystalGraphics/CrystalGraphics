package com.crystalgraphics.media;

import com.crystalgraphics.media.audio.device.CgAudioDevice;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.LockSupport;

/** The one thread that decodes sound and moves every player's state on. */
final class CgMediaThread {

    private static final Logger LOGGER = LogManager.getLogger("CgMedia");
    private static final List<CgMediaPlayer> PLAYERS = new CopyOnWriteArrayList<>();
    private static Thread thread;
    private static CgMediaSink sink;

    private CgMediaThread() {
    }

    static synchronized CgMediaSink sink() {
        if (sink == null) {
            CgAudioDevice device = CgAudioDevice.shared();
            sink = device == null ? new CgMediaSink.Silent(System::nanoTime) : new CgMediaSink.Device(device);
        }
        return sink;
    }

    static synchronized void add(CgMediaPlayer player) {
        PLAYERS.add(player);
        if (thread == null) {
            thread = new Thread(CgMediaThread::run, "crystalgraphics-media");
            thread.setDaemon(true);
            thread.start();
        }
        LockSupport.unpark(thread);
    }

    static void wake() {
        Thread running = thread;
        if (running != null) LockSupport.unpark(running);
    }

    private static void run() {
        while (true) {
            boolean busy = false, active = false;
            CgMediaSink output = sink();
            output.tick();
            for (CgMediaPlayer player : PLAYERS) {
                try {
                    busy |= player.decodeStep();
                    player.update();
                    active |= player.active();
                    if (player.disposed()) PLAYERS.remove(player);
                } catch (RuntimeException e) {
                    LOGGER.error("A media player failed", e);
                    player.fail(CgMediaError.Code.DECODE, e.toString());
                }
            }
            // A command wakes it, so idle players cost little
            if (!busy) LockSupport.parkNanos(active ? 5_000_000L : 100_000_000L);
        }
    }
}
