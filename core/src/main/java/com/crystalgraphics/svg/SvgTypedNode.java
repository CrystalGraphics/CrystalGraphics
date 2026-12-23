package com.crystalgraphics.svg;

import javax.annotation.Nullable;

/**
 * An {@link SvgNode} whose setters give back its own kind, so a chain goes on with what that kind has:
 *
 * <pre>{@code
 * SvgShape bar = SvgShape.rect(10, 20, 12, 80).id("monday").addClass("bar").width(14);
 * SvgUse node = new SvgUse("node").addClass("done").at(40, 40);
 * }</pre>
 *
 * @param <S> the kind itself: {@code final class SvgShape extends SvgTypedNode<SvgShape>}
 */
@SuppressWarnings("unchecked")
public abstract class SvgTypedNode<S extends SvgTypedNode<S>> extends SvgNode {

    protected SvgTypedNode(String tag) {
        super(tag);
    }

    @Override
    public S id(String id) {
        return (S) super.id(id);
    }

    @Override
    public S addClass(String name) {
        return (S) super.addClass(name);
    }

    @Override
    public S removeClass(String name) {
        return (S) super.removeClass(name);
    }

    @Override
    public S classes(String value) {
        return (S) super.classes(value);
    }

    @Override
    public S append(SvgNode child) {
        return (S) super.append(child);
    }

    @Override
    public S remove(SvgNode child) {
        return (S) super.remove(child);
    }

    @Override
    public S lang(String tag) {
        return (S) super.lang(tag);
    }

    @Override
    public S tabIndex(@Nullable Integer index) {
        return (S) super.tabIndex(index);
    }

    @Override
    public S inlineStyle(String declarations) {
        return (S) super.inlineStyle(declarations);
    }

    @Override
    public S transform(String list) {
        return (S) super.transform(list);
    }

    @Override
    public S moveTo(float x, float y) {
        return (S) super.moveTo(x, y);
    }

    @Override
    public S turn(float degrees) {
        return (S) super.turn(degrees);
    }

    @Override
    public S resize(float times) {
        return (S) super.resize(times);
    }
}
