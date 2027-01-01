package com.crystalgraphics.media;

import com.crystalgraphics.platform.CgService;

import javax.annotation.Nullable;

/**
 * Who draws over the film on a watch party's screens: a UI library provides it, to put its subtitles there. With none,
 * a screen shows the plain film.
 *
 * <pre>{@code
 * CgPlatform.provide(CgScreenPictures.SERVICE, player -> new MyPicture(player));
 * }</pre>
 */
public interface CgScreenPictures {

    CgService<CgScreenPictures> SERVICE = CgService.of("crystalgraphics:screen_pictures", player -> null);

    /** A picture of {@code player} for one screen, which closes it; null for the plain film. Render thread. */
    @Nullable
    CgMediaScreen.Picture open(CgMediaPlayer player);
}
