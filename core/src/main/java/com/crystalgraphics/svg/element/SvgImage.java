package com.crystalgraphics.svg.element;

import java.util.Set;
import java.util.Locale;
import com.crystalgraphics.svg.style.SvgStyle;
import com.crystalgraphics.svg.SvgTypedNode;
import com.crystalgraphics.media.image.CgImages;
import com.crystalgraphics.media.image.CgImage;
import com.crystalgraphics.storage.web.CgDataUrl;
import com.crystalgraphics.svg.SvgPicture;
import com.crystalgraphics.svg.SvgNode;

/**
 * {@code <image>}: a picture drawn in a rectangle of the {@code svg}, fitted by {@code preserveAspectRatio}.
 *
 * <pre>{@code
 * svg.append(new SvgImage("mymod:textures/ui/badge.png").at(10, 10, 40, 40));
 * }</pre>
 *
 * <ul>
 *   <li>The tag is {@code svg|image}: {@code image} alone is the UI's own element.</li>
 *   <li>{@code href} is a resource id ({@code mymod:textures/x.png}, or an {@code .svg}) or a {@code data:} address; a web
 *       address is not drawn.</li>
 *   <li>It draws nothing until the picture has loaded. Where {@code width} and {@code height} are both 0, it takes
 *       the picture's own size; where one is, the other follows the picture's shape.</li>
 *   <li>An SVG with no {@code viewBox} and no size of its own has the image's rectangle as its window.</li>
 *   <li>Its own {@code opacity}, {@code transform}, {@code clip-path} and {@code filter} apply as for a shape.</li>
 * </ul>
 */
public final class SvgImage extends SvgTypedNode<SvgImage> {

    public static final String NAME = "image";

    private String href;
    private float x, y, width, height;
    private String aspect = "xMidYMid meet";

    /** An {@code <image>} of the file at {@code href}. */
    public SvgImage(String href) {
        super(NAME);
        this.href = href == null ? "" : href;
    }

    /** The rectangle it is fitted into; a zero size takes the picture's own. */
    public SvgImage at(float x, float y, float width, float height) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        repaint();
        return this;
    }

    /** The file it draws. */
    public SvgImage href(String href) {
        this.href = href == null ? "" : href;
        repaint();
        return this;
    }

    /** {@code preserveAspectRatio}: {@code none}, or an alignment and {@code meet} or {@code slice}. */
    public SvgImage preserveAspectRatio(String value) {
        aspect = value == null || value.isBlank() ? "xMidYMid meet" : value.trim();
        repaint();
        return this;
    }

    /** The file it draws. */
    public String href() {
        return href;
    }

    /** What it loads for {@link #href()}: {@link SvgDocument#pictureHref}. */
    public String source() {
        return document() == null ? href() : document().pictureHref(href());
    }

    /** The left edge of its rectangle. */
    public float x() {
        return x;
    }

    /** The top edge. */
    public float y() {
        return y;
    }

    /** The width in a view {@code vw} wide: a percentage is of it, else {@link #width()}. */
    public float width(SvgStyle style, float vw) {
        SvgStyle.Size s = style.width();
        if (s.kind() == SvgStyle.Size.Kind.PERCENT) return s.resolve(vw);
        return ownSize("width") ? 0f : width;
    }

    /** The height in a view {@code vh} high, as {@link #width(SvgStyle, float)}. */
    public float height(SvgStyle style, float vh) {
        SvgStyle.Size s = style.height();
        if (s.kind() == SvgStyle.Size.Kind.PERCENT) return s.resolve(vh);
        return ownSize("height") ? 0f : height;
    }

    /** Whether {@code style="width: auto"}, or a content keyword, asks for the picture's own over the attribute. */
    private boolean ownSize(String side) {
        String written = writtenOwn(side);
        return written != null && OWN_SIZE.contains(written.trim().toLowerCase(Locale.ROOT));
    }

    private static final Set<String> OWN_SIZE = Set.of("auto", "min-content", "max-content", "fit-content");

    /** The width, or 0 for the picture's. */
    public float width() {
        return width;
    }

    /** The height, or 0 for the picture's. */
    public float height() {
        return height;
    }

    /**
     * The rectangle's size as it is drawn, {@code {width, height}}, in a view {@code vw} by {@code vh}: what painting,
     * clicking and measuring all use. A side not given comes from the picture, and stays 0 until it has loaded.
     *
     * <pre>{@code
     * float[] size = image.size(image.svgStyle(), 100, 100);
     * boolean inside = x <= image.x() + size[0] && y <= image.y() + size[1];
     * }</pre>
     */
    public float[] size(SvgStyle style, float vw, float vh) {
        float w = width(style, vw), h = height(style, vh);
        if (w > 0f && h > 0f || href.isEmpty()) return new float[] {w, h};
        if (href.startsWith("#")) {
            float[] box = document() == null ? null : document().viewBox();
            return new float[] {w > 0f ? w : box == null ? vw : box[2], h > 0f ? h : box == null ? vh : box[3]};
        }
        String source = source();
        if (!CgDataUrl.is(source) && source.contains("://")) return new float[] {w, h};
        if (SvgPicture.named(source)) {
            SvgPicture picture = SvgPicture.of(source);
            if (picture != null) {
                boolean windowed = picture.document().viewBox() == null && !picture.sized();
                return size(w, h, picture.width(), picture.height(), picture.naturalWidth(), picture.naturalHeight(),
                        windowed);
            }
            if (SvgPicture.loading(source)) return new float[] {w, h};
        }
        CgImage picture = CgImages.of(source);
        if (!picture.ready()) return new float[] {w, h};
        return size(w, h, picture.width(), picture.height(), picture.width(), picture.height(), false);
    }

    /**
     * {@link #size(SvgStyle, float, float)} once the picture is in hand: {@code w} and {@code h} as given, the picture's
     * size {@code iw} by {@code ih}, its natural size {@code nw} by {@code nh}. One side given, the other keeps the
     * picture's shape. {@code windowed} is an SVG with no {@code viewBox} and no size, which has no shape to keep.
     */
    public static float[] size(float w, float h, float iw, float ih, float nw, float nh, boolean windowed) {
        if (!(iw > 0f) || !(ih > 0f)) return new float[] {w, h};
        if (!(w > 0f)) w = h > 0f && !windowed ? h * iw / ih : nw;
        if (!(h > 0f)) h = !windowed ? w * ih / iw : nh;
        return new float[] {w, h};
    }

    /** The {@code preserveAspectRatio} as written. */
    public String aspect() {
        return aspect;
    }

    /**
     * Decodes the picture now, on this thread, so the next draw shows it: {@code decode()}. Nothing for a web address.
     *
     * <pre>{@code
     * image.decode();
     * }</pre>
     */
    public SvgImage decode() {
        // An SVG file is read as it is drawn
        String source = source();
        if (!source.isEmpty() && !source.contains("://") && !SvgPicture.named(source)) CgImages.of(source).loadNow(1 << 24);
        return this;
    }
}
