package com.crystalgraphics.media;

/**
 * An audio or text track of a media file, or one added to a player.
 *
 * @param stream   the file's stream index, -1 for a track that was added
 * @param codec    FFmpeg's name for it, such as {@code aac} or {@code subrip}; empty where it was added
 * @param language as the file tags it, such as {@code eng} or {@code en}; empty where it does not
 * @param label    its title, empty where it has none
 */
public record CgMediaTrack(int stream, Kind kind, String codec, String language, String label, boolean isDefault) {

    public enum Kind { VIDEO, AUDIO, TEXT }
}
