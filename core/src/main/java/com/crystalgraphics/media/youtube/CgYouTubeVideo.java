package com.crystalgraphics.media.youtube;

import java.util.List;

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
 * @param channel who uploaded it, as YouTube names them; empty where it did not say
 * @param avatar the channel's picture, or empty where the page did not show one
 * @param live   whether it is being broadcast now
 * @param captions the subtitles YouTube has, the spoken language's first; read one with {@link CgYouTube#captions}
 */
public record CgYouTubeVideo(String stream, String file, String title, String channel, String avatar,
                             boolean live, List<Caption> captions) {

    /** One language's WebVTT: the uploader's, or what YouTube heard being said. */
    public record Caption(String url, String language, String label) {
    }

    /** The address to try first. */
    public String best() {
        return stream.isEmpty() ? file : stream;
    }
}
