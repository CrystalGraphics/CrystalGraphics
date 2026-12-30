package com.crystalgraphics.media;

/**
 * One quality a stream is offered in, for a menu.
 *
 * <pre>{@code
 * List<CgMediaQuality> offered = player.qualities();    // empty for a file: there is nothing to choose
 * player.quality(offered.size() - 1);                    // the best, kept
 * player.quality(-1);                                    // back to Auto
 * String label = offered.get(player.playingQuality()).height() + "p";
 * }</pre>
 *
 * @param width     0 where the stream does not say, as {@code height}
 * @param bandwidth the stream's declared peak, in bits a second
 */
public record CgMediaQuality(int width, int height, long bandwidth) {
}
