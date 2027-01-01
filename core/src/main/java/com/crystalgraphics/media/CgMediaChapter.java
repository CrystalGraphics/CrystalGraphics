package com.crystalgraphics.media;

/**
 * One chapter of a file, from {@link CgMediaPlayer#chapters()}.
 *
 * <pre>{@code
 * for (CgMediaChapter chapter : player.chapters()) {
 *     menu.item(chapter.title(), () -> player.seek(chapter.start()));
 * }
 * }</pre>
 *
 * @param start seconds
 * @param end   seconds
 * @param title empty where the file names none
 */
public record CgMediaChapter(double start, double end, String title) {
}
