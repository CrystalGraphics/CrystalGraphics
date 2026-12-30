package com.crystalgraphics.media;

/** What a {@link CgMediaPlayer} says happened, under the HTML media element's names. */
public enum CgMediaEvent {
    /** Duration, size and title are known. */
    LOADEDMETADATA,
    DURATIONCHANGE,
    /** The first sound or picture is decoded. */
    LOADEDDATA,
    /** Enough to play for a moment. */
    CANPLAY,
    /** Enough to play without stopping, unless the network falls behind. */
    CANPLAYTHROUGH,
    PLAY,
    PAUSE,
    /** Sound and pictures are moving. */
    PLAYING,
    /** Stopped for want of data; {@link #PLAYING} follows once there is enough. */
    WAITING,
    SEEKING,
    SEEKED,
    /** About four times a second while playing, and after a pause or a seek. */
    TIMEUPDATE,
    ENDED,
    VOLUMECHANGE,
    RATECHANGE,
    /** {@link CgMediaPlayer#activeCues()} changed. */
    CUECHANGE,
    /** It cannot go on; {@link CgMediaPlayer#error()} says why. */
    ERROR
}
