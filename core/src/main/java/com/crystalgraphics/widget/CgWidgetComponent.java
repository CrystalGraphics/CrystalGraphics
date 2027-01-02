package com.crystalgraphics.widget;

import com.crystalgraphics.world.placement.client.CgEye;
import com.crystalgraphics.world.placement.client.CgCarried;
import java.util.Objects;

import com.crystalgraphics.render.precache.CgPipelineList;
import com.crystalgraphics.world.placement.CgPlacement;
import com.crystalgraphics.platform.world.CgLevels;

import javax.annotation.Nullable;

import com.crystalgraphics.sequence.CgSequencePlayer;
import com.crystalgraphics.sequence.definition.CgSequenceDefinition;
import com.crystalgraphics.world.CgAttachment;

/**
 * UMG's {@code UWidgetComponent}, in its two spaces. In screen space, a widget that follows a point in the world, drawn
 * over the HUD at that point: made by its {@link CgWorldWidgetLayer}, which places, orders and draws it. In world space,
 * {@link #world a panel standing there}, showing a {@link CgWidgetContent}, hidden by what is in front of it.
 *
 * <pre>{@code
 * CgWidgetComponent panel = CgWidgetComponent.world(content, placement).pixels(1280).backdrop(true);
 * panel.at(elsewhere);
 * panel.remove();
 * }</pre>
 *
 * <pre>{@code
 * CgWidgetComponent pop = NUMBERS.add(POP.loaded(), CgEntityAttachments.of(targetId));
 * pop.widget().text(NUMBER, "1,250").style(NUMBER, gold);   // set up before it shows
 * pop.play(NORMAL_TEXT.loaded());                            // starts with it; it is released when this ends
 * }</pre>
 *
 * <pre>{@code
 * CgWidgetComponent plate = PLATES.add(NAME_PLATE.loaded(), CgEntityAttachments.of(mobId, CgEntityAttachments.HEAD))
 *         .pivot(0.5f, 1f);                                   // its bottom middle on the point
 * plate.widget().text("Txt_Name", name);
 * // ... it plays nothing, so it stays until:
 * plate.remove();
 * }</pre>
 *
 * <ul>
 *   <li>Its {@link #widget()} is pooled: set it up when it is added, and never keep it past {@link #remove()} or its
 *       sequence's end.</li>
 *   <li>It is drawn from the frame after its layer starts it, never before its sequence's first frame is evaluated, so
 *       it never shows the designer's values for a frame (Unreal evaluates a widget animation's first frame at play).</li>
 *   <li>Where its attachment is gone it stays where it was last seen; one gone before it was ever placed is not drawn.
 *       Behind the camera it is skipped for the frame.</li>
 *   <li>Render thread.</li>
 * </ul>
 */
public final class CgWidgetComponent {

    /** Where it stands in its layer. */
    public enum State {
        /** Added, waiting for its layer's next tick or for a place under its layer's cap. */
        QUEUED,
        /** Started: drawn each frame its point is in view. */
        LIVE,
        /** Released: its widget is back in the pool. */
        RELEASED
    }

    /* The screen space's: null for one in the world, which has a content and a placement instead */
    @Nullable
    final CgWorldWidgetLayer layer;
    @Nullable
    final CgUserWidget widget;
    @Nullable
    final CgAttachment attachment;
    @Nullable
    final CgWidgetContent content;
    @Nullable
    CgPlacement placement;
    int pixels = 1024;
    boolean backdrop, hidden;
    boolean pictureOnly;
    float radius;
    private final CgCarried carried = new CgCarried();
    double reach;
    /* The level it stands in: gone with it */
    @Nullable
    Object world;
    @Nullable
    final CgWorldWidgets.Drawn drawn;
    float drawWidth;
    float drawHeight;
    float pivotX = 0.5f;
    float pivotY = 0.5f;
    @Nullable
    private CgSequenceDefinition sequence;
    @Nullable
    private CgSequencePlayer player;
    State state = State.QUEUED;

    /** Its point in the world, absolute; whether it was ever placed. */
    final double[] point = new double[3];
    boolean located;
    /** Where it is on screen this frame, in canvas pixels, its distance from the eye squared, its laid-out size. */
    float screenX;
    float screenY;
    double depth;
    float width;
    float height;

    CgWidgetComponent(CgWorldWidgetLayer layer, CgUserWidget widget, CgAttachment attachment) {
        this.layer = layer;
        this.widget = widget;
        this.attachment = Objects.requireNonNull(attachment, "attachment");
        this.content = null;
        this.drawn = null;
    }

    private CgWidgetComponent(CgWidgetContent content, CgPlacement placement) {
        this.layer = null;
        this.widget = null;
        this.attachment = null;
        this.content = Objects.requireNonNull(content, "content");
        this.placement = Objects.requireNonNull(placement, "placement");
        this.drawn = new CgWorldWidgets.Drawn();
        this.state = State.LIVE;
    }

    /** One in world space: {@code content} on a panel standing at {@code placement}, until removed. Render thread. */
    public static CgWidgetComponent world(CgWidgetContent content, CgPlacement placement) {
        CgWidgetComponent made = new CgWidgetComponent(content, placement);
        made.world = CgLevels.clientLevel();
        content.placed(placement);
        CgWorldWidgets.add(made);
        return made;
    }

    /** World space: moves the panel. */
    public CgWidgetComponent at(CgPlacement to) {
        requireWorld();
        carried.reset();
        stand(Objects.requireNonNull(to, "placement"));
        return this;
    }

    /**
     * World space: floats beside the viewer from now on, keeping where it is relative to them; or stays where it is.
     *
     * <pre>{@code
     * panel.following(true);
     * }</pre>
     */
    public CgWidgetComponent following(boolean follows) {
        requireWorld();
        carried.following(follows);
        return this;
    }

    public boolean following() {
        return carried.following();
    }

    /** World space: held small at the lower right of the view, or put back where it stood. */
    public CgWidgetComponent inHand(boolean held) {
        requireWorld();
        if (held) carried.hold(placement);
        else if (carried.held()) stand(carried.putBack(placement));
        return this;
    }

    public boolean inHand() {
        return carried.held();
    }

    /* Moved on by its following or its holding, each frame of the main view */
    void carry(CgEye eye) {
        CgPlacement now = carried.frame(placement, eye);
        if (now != placement) stand(now);
    }

    private void stand(CgPlacement at) {
        placement = at;
        content.placed(at);
    }

    /** World space: where the panel stands. */
    public CgPlacement placement() {
        requireWorld();
        return placement;
    }

    /** The width its picture was drawn at last, which a pointer's place on it counts in. */
    int drawnWidth() {
        return drawn.width > 0 ? drawn.width : pixels;
    }

    /**
     * World space: its picture's width in pixels, 1024 unless set; its height follows the panel's shape. Up close it is
     * drawn at two, four or more times this, up to 4096, so its content paints as many pixels as the screen shows.
     */
    public CgWidgetComponent pixels(int width) {
        requireWorld();
        if (width < 1) throw new IllegalArgumentException("a picture has a width, not " + width);
        pixels = width;
        return this;
    }

    /**
     * World space: rounds its corners by {@code shareOfWidth} of its width, 0 (square) unless set, so what its picture
     * holds past a rounded window, its backdrop included, is not shown.
     *
     * <pre>{@code
     * panel.radius(12f / cssWidth);      // a 12px corner of a page laid out at cssWidth
     * }</pre>
     */
    public CgWidgetComponent radius(float shareOfWidth) {
        requireWorld();
        radius = Math.max(0f, shareOfWidth);
        return this;
    }

    /**
     * World space: shows it as a picture, never drawn straight onto its plane; {@code false} goes back. May change at any
     * time. The two ways and what each is for: {@link CgWidgetContent}.
     *
     * <pre>{@code
     * CgWidgetComponent.world(content, placement).pixels(1024).asPicture(true);
     * }</pre>
     *
     * <p>{@code -Dcrystalgraphics.world.direct=false} does this to every panel.</p>
     */
    public CgWidgetComponent asPicture(boolean picture) {
        requireWorld();
        pictureOnly = picture;
        return this;
    }

    /** World space: hands its content what is behind it, for glass and blends. */
    public CgWidgetComponent backdrop(boolean wanted) {
        requireWorld();
        backdrop = wanted;
        return this;
    }

    /** World space: whether it is drawn; it is kept either way. */
    public CgWidgetComponent visible(boolean shown) {
        requireWorld();
        hidden = !shown;
        return this;
    }

    /**
     * World space: lets the crosshair hover, click and scroll it from within {@code blocks}, with no screen open, unless
     * something solid is in the way.
     */
    public CgWidgetComponent interactive(double blocks) {
        requireWorld();
        reach = blocks;
        CgWidgetInteraction.listen();
        return this;
    }

    private void requireWorld() {
        if (content == null) throw new IllegalStateException("this component is in screen space");
    }

    /**
     * World space: the CPU time a frame's panels may take to redraw, 3 ms unless set (also
     * {@code -Dcrystalgraphics.widget.worldBudgetMs}). Over it, and past eight panels in view, the furthest show the
     * picture they last drew.
     */
    public static void worldBudget(double millis) {
        CgWorldWidgets.budgetNanos = (long) (millis * 1_000_000);
    }

    /** World space: a viewer's switch, every panel out of sight and out of the crosshair's reach. Render thread. */
    public static void hideWorld(boolean hidden) {
        CgWorldWidgets.allHidden = hidden;
    }

    /** Engine side, the world's precache: what panels in the world draw with. */
    public static void precache(CgPipelineList list) {
        CgWorldWidgets.precache(list);
    }

    /** Its widget, at its designer's values when added. */
    public CgUserWidget widget() {
        if (widget == null) throw new IllegalStateException("a component in the world shows a content, not a widget");
        return widget;
    }

    /**
     * Its size in widget units: UMG's {@code DrawSize}. Zero, the default, draws it at its desired size, as
     * {@code bDrawAtDesiredSize}.
     */
    public CgWidgetComponent drawSize(float width, float height) {
        this.drawWidth = width;
        this.drawHeight = height;
        return this;
    }

    /** The point of its box on its attachment's point, a share of its size: UMG's {@code Pivot}, (0.5, 0.5) unless set. */
    public CgWidgetComponent pivot(float x, float y) {
        this.pivotX = x;
        this.pivotY = y;
        return this;
    }

    /**
     * Plays {@code definition} on its widget when it starts ({@link CgUserWidget#playAnimation}); when it ends, the
     * component is released. Before it starts only.
     *
     * @throws IllegalStateException once it has started
     */
    public CgWidgetComponent play(CgSequenceDefinition definition) {
        if (state != State.QUEUED) throw new IllegalStateException("a component's sequence is set before it starts");
        this.sequence = Objects.requireNonNull(definition, "definition");
        return this;
    }

    /** Its sequence's player once it has started; null before, or where it plays none. */
    @Nullable
    public CgSequencePlayer player() {
        return player;
    }

    public State state() {
        return state;
    }

    /** Releases it now: dropped from the queue, or taken off the screen. Nothing once released. */
    public void remove() {
        if (layer != null) {
            layer.release(this);
        } else if (state != State.RELEASED) {
            state = State.RELEASED;
            CgWorldWidgets.remove(this);
            drawn.release();
            content.close();
        }
    }

    /** Starts it: its layer's tick. */
    void start() {
        state = State.LIVE;
        if (sequence != null) player = widget.playAnimation(sequence);
    }

    /** Whether its sequence has played out: never for one that plays none. */
    boolean finished() {
        return player != null && (player.finished() || player.stopped());
    }

    /** As it is released: its pool's reset stops what its widget plays, putting back what that wrote. */
    void stop() {
        state = State.RELEASED;
        player = null;
    }
}
