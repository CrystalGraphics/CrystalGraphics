package com.crystalgraphics.media.youtube;

/**
 * Where a YouTube video plays from, as {@link CgYouTube#look} answers it. The addresses expire after some hours and work
 * only from the machine that asked.
 *
 * <pre>{@code
 * video.src(found.stream().isEmpty() ? found.file() : found.stream());
 * }</pre>
 *
 * @param stream an HLS master playlist with every quality, or empty where YouTube gave none
 * @param file   one MP4 with picture and sound, about 360p, or empty: what to play where {@code stream} fails
 * @param title  the video's title
 * @param live   whether it is being broadcast now
 */
public record CgYouTubeVideo(String stream, String file, String title, boolean live) {

    /** The address to try first. */
    public String best() {
        return stream.isEmpty() ? file : stream;
    }
}
