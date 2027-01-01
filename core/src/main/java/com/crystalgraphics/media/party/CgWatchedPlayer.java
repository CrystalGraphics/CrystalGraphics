package com.crystalgraphics.media.party;

import com.crystalgraphics.media.CgMediaPlayer;

import javax.annotation.Nullable;

/**
 * What a watch party drives: a {@link CgMediaPlayer}, or whatever stands in for one.
 *
 * <pre>{@code
 * CgWatchParties.playersFrom((ref, url) -> CgWatchedPlayer.of(CgMedia.openPublic(url)));
 * }</pre>
 */
public interface CgWatchedPlayer {

    double currentTime();

    /** Seconds; NaN or negative until it is known. */
    double duration();

    boolean paused();

    boolean ended();

    /** Loaded, and neither seeking nor waiting for more: only then is its time worth correcting. */
    boolean steady();

    /** Why it cannot play, or null while it can. */
    @Nullable
    default String failure() {
        return null;
    }

    void play();

    void pause();

    void seek(double seconds);

    void speed(double times);

    void release();

    /** The player behind it, for a screen to show; null for a stand-in. */
    @Nullable
    default CgMediaPlayer media() {
        return null;
    }

    static CgWatchedPlayer of(CgMediaPlayer player) {
        return new CgWatchedPlayer() {
            @Override
            public double currentTime() {
                return player.currentTime();
            }

            @Override
            public double duration() {
                return player.duration();
            }

            @Override
            public boolean paused() {
                return player.paused();
            }

            @Override
            public boolean ended() {
                return player.ended();
            }

            @Override
            public boolean steady() {
                return !player.seeking() && player.readyState().ordinal() >= CgMediaPlayer.ReadyState.HAVE_FUTURE_DATA.ordinal();
            }

            @Override
            public String failure() {
                return player.error() == null ? null : player.error().message();
            }

            @Override
            public void play() {
                player.play();
            }

            @Override
            public void pause() {
                player.pause();
            }

            @Override
            public void seek(double seconds) {
                player.seek(seconds);
            }

            @Override
            public void speed(double times) {
                player.playbackRate(times);
            }

            @Override
            public void release() {
                player.release();
            }

            @Override
            public CgMediaPlayer media() {
                return player;
            }
        };
    }
}
