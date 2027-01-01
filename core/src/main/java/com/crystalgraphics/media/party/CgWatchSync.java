package com.crystalgraphics.media.party;

/**
 * Keeps one player by a shared clock, as Jellyfin and Syncplay do: a little faster or slower while it is a little out, a
 * seek when it is far out. Tighter than either: viewers stand beside each other and hear one film twice.
 *
 * <pre>{@code
 * CgWatchSync sync = new CgWatchSync();
 * CgWatchSync.Correction c = sync.correct(expected - player.currentTime(), speed);
 * if (c.seek()) player.seek(expected);
 * else player.playbackRate(c.rate());
 * }</pre>
 */
final class CgWatchSync {

    /* Seconds out: past SEEK it jumps; past START it changes speed, until within SETTLE */
    static final double SEEK = 1.0, START = 0.04, SETTLE = 0.02;
    /* Unnoticed by ear with the pitch kept */
    static final double NUDGE = 0.05;

    record Correction(boolean seek, double rate) {
    }

    private int nudging;

    /** {@code drift} is where it should be less where it is, in seconds; {@code speed} the shared one. */
    Correction correct(double drift, double speed) {
        if (Math.abs(drift) > SEEK) {
            nudging = 0;
            return new Correction(true, speed);
        }
        if (Math.abs(drift) > START) nudging = drift > 0 ? 1 : -1;
        else if (Math.abs(drift) < SETTLE || nudging != 0 && Math.signum(drift) != nudging) nudging = 0;
        return new Correction(false, speed * (1 + nudging * NUDGE));
    }

    void reset() {
        nudging = 0;
    }
}
