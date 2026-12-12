package com.crystalgraphics.svg.style;

import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.SvgLog;
import com.crystalgraphics.svg.SvgNode;
import com.crystalgraphics.svg.anim.SvgAnimatedProperty;
import javax.annotation.Nullable;

/**
 * Where a document gets its styles: the cascade of a UI engine, or the basic reader of presentation attributes.
 *
 * <pre>{@code
 * SvgStyle style = document.source().styleOf(circle);
 * float r = style.r(100f);
 * }</pre>
 */
public interface SvgStyleSource {

    /** The resolved style of {@code node}. */
    SvgStyle styleOf(SvgNode node);

    /** Called once a document is parsed: a source that cannot give everything says so here, once. */
    default void loaded(SvgDocument document) {
    }

    /** A feature of {@code document} this source cannot give; the default logs it. */
    default void skipped(SvgDocument document, String what) {
        SvgLog.warn("svg: {}", what);
    }

    /** The property SMIL animates by {@code cssName}, or null where this source has none. */
    @Nullable
    SvgAnimatedProperty animated(String cssName);
}
