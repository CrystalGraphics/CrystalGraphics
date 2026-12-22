package com.crystalgraphics.svg;
import javax.annotation.Nullable;

/**
 * What a host hears of a document: nodes arriving and leaving, values written on them, and a picture that is out of date.
 * A host that stands an element up for each node ({@code host(...)}) does it in {@link #attached}.
 *
 * <pre>{@code
 * document.listener(new SvgListener() {
 *     public void attached(SvgNode node) { node.host(new MyElement(node)); }
 *     public void repaint() { view.invalidate(); }
 * });
 * }</pre>
 *
 * <ul>
 *   <li>Every method does nothing by default.</li>
 *   <li>It is called on the thread that changed the tree.</li>
 * </ul>
 */
public interface SvgListener {

    SvgListener NONE = new SvgListener() {
    };

    /** {@code node} and its parent are in the document; its children follow, each with this call. */
    default void attached(SvgNode node) {
    }

    /** {@code node} leaves the document. */
    default void detached(SvgNode node) {
    }

    /** A presentation attribute of {@code node} was written. */
    default void declared(SvgNode node, String property, String css) {
    }

    /** {@code declarations}, CSS text that was {@code node}'s {@code style} ({@code inline}) or its attributes, are taken back. */
    default void undeclared(SvgNode node, String declarations, boolean inline) {
    }

    /** {@code node}'s {@code style} attribute changed. */
    default void inlineDeclared(SvgNode node, String declarations) {
    }

    default void idChanged(SvgNode node) {
    }

    default void classesChanged(SvgNode node) {
    }

    /** A {@code <style>}'s sheet was changed or switched. */
    default void sheetChanged(SvgNode node) {
    }

    /** A {@code use} names something else. */
    default void referenceChanged(SvgNode node) {
    }

    default void langChanged(SvgNode node) {
    }

    /** The document points at another node, or none: {@link SvgDocument#target}. */
    default void targetChanged(@Nullable SvgNode from, @Nullable SvgNode to) {
    }

    /** An animation node joined the document: a host starts the clock that runs it. */
    default void animationAdded() {
    }

    /** The picture changed. */
    default void repaint() {
    }
}
