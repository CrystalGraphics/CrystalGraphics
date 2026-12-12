package com.crystalgraphics.svg;


/**
 * {@code <mask>}: what an element shows through, by the {@code mask-type} of what is drawn inside it: its luminance
 * (white shows, black hides) or its alpha. Named by {@code mask: url(#id)} on a shape or a group.
 *
 * <pre>{@code
 * SvgMask fade = new SvgMask().setId("fade");
 * fade.append(cls(SvgShape.rect(0, 0, 100, 100), "ramp"));      // .ramp { fill: url(#whiteToBlack) }
 * defs.append(fade);
 * // .picture { mask: url(#fade); }
 * }</pre>
 *
 * <ul>
 *   <li>The content is in the user space of the masked element. {@code maskUnits}, {@code maskContentUnits} and the
 *       mask's own {@code x}, {@code y}, {@code width} and {@code height} are not read: it covers the whole
 *       {@code svg}.</li>
 *   <li>The tag is {@code mask}: a type selector {@code mask} chooses it.</li>
 * </ul>
 */
public final class SvgMask extends SvgNode {

    public static final String NAME = "mask";

    public SvgMask() {
        super(NAME);
    }
}
