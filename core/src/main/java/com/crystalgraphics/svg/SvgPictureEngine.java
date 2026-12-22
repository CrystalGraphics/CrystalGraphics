package com.crystalgraphics.svg;

import javax.annotation.Nullable;

import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.platform.CgService;

/**
 * What draws an SVG <i>file</i> that needs more than the basic style source: a UI engine's full CSS, its animations and
 * SMIL. A plain icon never asks. Without one, such a file is drawn with what the basic source reads, and says so once.
 *
 * <pre>{@code
 * CgPlatform.provide(SvgPictureEngine.SERVICE, picture -> new MyRunningPicture(picture.styled(mySource)));
 *
 * SvgPictureEngine.Live live = picture.live();                 // null for a file that needs none
 * if (live != null) paint(live.frame(width, height));
 * }</pre>
 *
 * <ul>
 *   <li>{@link #open} and {@link Live#frame} are called where the picture is painted, never where it is parsed.</li>
 *   <li>One {@code Live} serves every place a cached picture is drawn, so what one UI draws of it shares a clock, as the
 *       images of a page do. {@link Live#frame} may be asked on several threads at once, one for each UI that paints it.</li>
 * </ul>
 */
public interface SvgPictureEngine {

    /** No engine: every file is what the basic source makes of it. */
    SvgPictureEngine NONE = picture -> null;

    /** The slot a UI engine fills. */
    CgService<SvgPictureEngine> SERVICE = CgService.of("crystalgraphics:svg_picture_engine", NONE);

    /** Whether an engine fills the slot. */
    static boolean present() {
        return CgPlatform.get(SERVICE) != NONE;
    }

    /** A running view of {@code picture}, or null where this cannot give one. */
    @Nullable
    Live open(SvgPicture picture);

    /** A picture as it is now. */
    interface Live {

        /**
         * The document brought up to this moment and styled for a picture drawn {@code width} by {@code height}: what
         * {@code @media} and percentages are measured against.
         */
        SvgDocument frame(float width, float height);

        /** Releases what it holds: the picture is being dropped. */
        default void close() {
        }
    }
}
