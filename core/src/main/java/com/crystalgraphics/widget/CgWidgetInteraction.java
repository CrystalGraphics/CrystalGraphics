package com.crystalgraphics.widget;

import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.collision.hit.CgHit;
import com.crystalgraphics.platform.input.CgInputListener;
import com.crystalgraphics.platform.input.CgInputStage;
import com.crystalgraphics.platform.input.CgKeyCodes;
import com.crystalgraphics.platform.input.CgMouseCodes;
import com.crystalgraphics.platform.input.CgSystemInput;
import com.crystalgraphics.world.placement.CgPlacement;
import com.crystalgraphics.world.placement.client.CgEye;
import com.crystalgraphics.world.placement.client.CgPlacing;
import com.crystalgraphics.world.placement.solve.CgPlacements;
import com.crystalgraphics.platform.service.CgScreens;
import com.crystalgraphics.render.host.CgHostFrame;
import com.crystalgraphics.render.host.CgStageHost;
import com.crystalgraphics.render.stage.CgRenderStage;
import org.joml.Matrix4f;
import org.joml.Vector2i;
import org.joml.Vector3d;
import org.joml.Vector3f;

import com.crystalgraphics.api.font.CgSystemFonts;
import com.crystalgraphics.api.font.CgSystemFontFace;
import com.crystalgraphics.api.font.CgGenericFamily;
import com.crystalgraphics.api.font.CgFontStyle;
import com.crystalgraphics.api.text.CgText;
import com.crystalgraphics.render.stage.CgStageFrame;
import javax.annotation.Nullable;

/*
 * The pointer and keyboard on panels in the world, Unreal's UWidgetInteractionComponent with two sources. With the
 * mouse held by the game, the crosshair; with it free, on any screen, the mouse cast into the world, wherever that
 * screen has nothing of its own under it. The first panel the ray meets gets the pointer, a solid block before it stops
 * the ray, and a press keeps the pointer on its panel until released. The keyboard is a panel's after a click on it,
 * until a click elsewhere.
 */
final class CgWidgetInteraction implements CgInputListener {

    private static final CgWidgetInteraction POINTER = new CgWidgetInteraction();
    private static boolean listening;
    /* Frees the mouse for the panel the crosshair is on; not yet a binding a player can change */
    private static final int FREE_MOUSE = CgKeyCodes.KEY_G;
    private static final ScreenPointer SCREEN = new ScreenPointer();

    private static final int PROMPT_PX = 14;

    private final CgHit hit = new CgHit();
    @Nullable
    private CgText prompt;
    private float promptWidth;
    @Nullable
    private CgWidgetComponent under, held;
    private int x, y;

    private CgWidgetInteraction() {
    }

    /* Whether the pointer is on {@code panel}, or it has the keyboard */
    static boolean on(CgWidgetComponent panel) {
        return POINTER.under == panel || SCREEN.typing == panel;
    }

    static void listen() {
        if (listening) return;
        listening = true;
        // After a hold's controls, which take the click that places
        CgInputStage.WORLD.register(100, POINTER);
        // Ahead of every screen's router: it takes only what that screen has nothing under
        CgInputStage.SCREEN.register(-1000, SCREEN);
        CgRenderStage.HUD.register(CgRenderStage.SCREEN_WIDGETS, POINTER::prompt);
    }

    /* Under the crosshair while it is on a panel: that it can be used, and how to free the mouse for it */
    private void prompt(CgStageFrame frame) {
        if (under == null || CgScreens.anyOpen()) return;
        if (prompt == null) {
            CgSystemFonts fonts = CgSystemFonts.get();
            CgSystemFontFace face = fonts.generic(CgGenericFamily.SANS_SERIF, CgFontStyle.REGULAR);
            if (face == null) return;
            prompt = CgText.of("[G] use the mouse").font(fonts.load(face, CgFontStyle.REGULAR, PROMPT_PX));
            promptWidth = prompt.measure().totalWidth();
        }
        float x = Math.round((frame.width() - promptWidth) / 2f), y = Math.round(frame.height() / 2f) + PROMPT_PX * 2;
        frame.canvas().text(prompt, x + 1, y + 1, 0xC0000000);
        frame.canvas().text(prompt, x, y, 0xFFFFFFFF);
    }

    /* Once a frame, before the panels draw: where the pointer is now */
    static void frame(CgCamera camera) {
        if (!listening) return;
        SCREEN.see(camera);
        if (SCREEN.typing != null && SCREEN.typing.state() == CgWidgetComponent.State.RELEASED) SCREEN.typing = null;
        if (!CgScreens.anyOpen()) {
            SCREEN.grabbed();
            POINTER.aim(CgEye.of(camera));
        } else {
            // A panel or the camera may have moved under a still mouse
            SCREEN.refollow();
        }
    }

    private void aim(CgEye eye) {
        double yaw = Math.toRadians(eye.yaw()), pitch = Math.toRadians(eye.pitch());
        point(eye.x(), eye.y(), eye.z(), Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch),
                Math.cos(yaw) * Math.cos(pitch));
    }

    /* Moves the pointer along a ray, onto the nearest panel that reaches */
    private void point(double ox, double oy, double oz, double dx, double dy, double dz) {
        CgWidgetComponent struck = null;
        double nearest = Double.MAX_VALUE;
        if (held != null) {
            // A held button keeps its panel wherever the ray goes: a drag off its edge is a drag on its plane
            struck = held;
            nearest = plane(held.placement, ox, oy, oz, dx, dy, dz);
            if (nearest < 0) return;
        } else for (CgWidgetComponent panel : CgWorldWidgets.all()) {
            if (CgWorldWidgets.allHidden || panel.hidden || !(panel.reach > 0)) continue;
            double far = CgPlacements.strikes(panel.placement, ox, oy, oz, dx, dy, dz);
            if (far >= 0 && far < nearest && far <= panel.reach) {
                struck = panel;
                nearest = far;
            }
        }
        if (struck != null && held == null
                && CgPlacing.world().ray().at(ox, oy, oz).along(dx, dy, dz, nearest - 0.05)
                .blocksOnly().first(hit)) {
            struck = null;
        }
        if (under != null && under != struck) send(under, -1, -1, CgMouseCodes.NONE, false, 0);
        under = struck;
        if (struck == null) return;
        CgPlacement at = struck.placement;
        Vector3d from = at.point(-0.5, 0.5, new Vector3d());
        Vector3d across = at.point(0.5, 0.5, new Vector3d()).sub(from), down = at.point(-0.5, -0.5, new Vector3d()).sub(from);
        Vector3d on = new Vector3d(ox + dx * nearest, oy + dy * nearest, oz + dz * nearest).sub(from);
        int wide = struck.drawnWidth(), tall = Math.max(1, Math.round(wide * at.height() / at.width()));
        x = (int) Math.round(on.dot(across) / across.lengthSquared() * wide);
        y = (int) Math.round(on.dot(down) / down.lengthSquared() * tall);
        send(struck, x, y, CgMouseCodes.NONE, false, 0);
    }

    /* Takes the pointer off its panel */
    private void leave() {
        if (under != null) send(under, -1, -1, CgMouseCodes.NONE, false, 0);
        under = null;
    }

    /* How far along the ray its plane is; negative where the ray runs along it or away */
    private static double plane(CgPlacement at, double ox, double oy, double oz, double dx, double dy, double dz) {
        Vector3d from = at.point(-0.5, 0.5, new Vector3d());
        Vector3d normal = at.point(0.5, 0.5, new Vector3d()).sub(from)
                .cross(at.point(-0.5, -0.5, new Vector3d()).sub(from));
        double facing = normal.dot(dx, dy, dz);
        return Math.abs(facing) < 1e-9 ? -1 : normal.dot(from.x - ox, from.y - oy, from.z - oz) / facing;
    }

    /* The pointer's place on {@code panel} in its drawn pixels into {@code out}; false where it is not on it */
    static boolean pointer(CgWidgetComponent panel, Vector2i out) {
        if (POINTER.under != panel) return false;
        out.set(POINTER.x, POINTER.y);
        return true;
    }

    @Override
    public boolean key(CgSystemInput.Keyboard.Event event) {
        if (event.key() != FREE_MOUSE || !event.pressed() || under == null) return false;
        SCREEN.typing = under;
        CgScreens.open(FreeMouse.INSTANCE);
        return true;
    }

    private boolean send(CgWidgetComponent panel, int px, int py, int button, boolean pressed, float wheel) {
        return panel.content.mouse(new CgSystemInput.Mouse.Event(px, py, 0, 0, button, pressed, wheel,
                System.currentTimeMillis()));
    }

    @Override
    public boolean mouseButton(CgSystemInput.Mouse.Event event) {
        CgWidgetComponent on = held != null ? held : under;
        if (on == null || on.state() == CgWidgetComponent.State.RELEASED) {
            held = null;
            return false;
        }
        held = event.state() ? on : null;
        send(on, x, y, event.button(), event.state(), 0);
        // The click is the panel's: the game neither breaks nor places
        return true;
    }

    @Override
    public boolean scrolled(CgSystemInput.Mouse.Event event) {
        if (under == null) return false;
        send(under, x, y, CgMouseCodes.NONE, false, event.wheelDelta());
        return true;
    }

    /* The screen G opens to free the mouse: nothing is on it, and Escape or a click off a panel closes it */
    private static final class FreeMouse implements CgScreens.Owner {

        private static final FreeMouse INSTANCE = new FreeMouse();

        @Override
        public boolean covers(float x, float y) {
            return false;
        }
    }

    /* The free mouse, on whatever screen is open */
    private static final class ScreenPointer implements CgInputListener {

        private final Matrix4f toWorld = new Matrix4f();
        private double eyeX, eyeY, eyeZ;
        /* The eye in the space toWorld answers in, which the camera's own matrices decide */
        private final Vector3f from = new Vector3f();
        private int width, height;
        private boolean see;
        /* Where the mouse was last; -1 before it has moved on a screen */
        private int atX = -1, atY = -1;
        /* Buttons held that a panel took the press of, and that the screen did, a bit each */
        private int onPanel, onScreen;
        @Nullable
        private CgWidgetComponent typing;

        private void see(CgCamera camera) {
            toWorld.set(camera.projection()).mul(camera.view()).invert();
            eyeX = camera.x();
            eyeY = camera.y();
            eyeZ = camera.z();
            CgEye eye = CgEye.of(camera);
            from.set((float) (eye.x() - eyeX), (float) (eye.y() - eyeY), (float) (eye.z() - eyeZ));
            CgHostFrame frame = CgStageHost.frame(CgRenderStage.HUD);
            width = frame.width();
            height = frame.height();
            see = true;
        }

        /* The mouse is the game's again */
        private void grabbed() {
            if (atX < 0) return;
            atX = atY = -1;
            typing = null;
            if (onPanel != 0) POINTER.held = null;
            onPanel = onScreen = 0;
        }

        private void refollow() {
            if (atX >= 0) follow(atX, atY);
        }

        /* The pointer to where the mouse is; false where no panel is under it, or the screen is in front */
        private boolean follow(int x, int y) {
            if (!see || POINTER.held == null && (onScreen != 0 || CgScreens.covers(x, y))) {
                POINTER.leave();
                return false;
            }
            float nx = 2f * x / width - 1, ny = 1 - 2f * y / height;
            // Two depths inside every convention's range; the ray leaves the eye's side
            Vector3f near = toWorld.transformProject(new Vector3f(nx, ny, 0.3f));
            Vector3f far = toWorld.transformProject(new Vector3f(nx, ny, 0.7f));
            if (near.distanceSquared(from) > far.distanceSquared(from)) {
                Vector3f swap = near;
                near = far;
                far = swap;
            }
            far.sub(near).normalize();
            POINTER.point(eyeX + near.x, eyeY + near.y, eyeZ + near.z, far.x, far.y, far.z);
            return POINTER.under != null;
        }

        /* A host drains its screen's input only while something wants it */
        @Override
        public boolean wants() {
            return !CgWorldWidgets.all().isEmpty();
        }

        @Override
        public boolean mouseMoved(CgSystemInput.Mouse.Event event) {
            atX = event.x();
            atY = event.y();
            follow(atX, atY);
            // The screen still hears it, so what it was over hears the mouse leave
            return false;
        }

        @Override
        public boolean mouseButton(CgSystemInput.Mouse.Event event) {
            atX = event.x();
            atY = event.y();
            int bit = 1 << Math.max(0, event.button());
            if (event.state()) {
                if (!follow(atX, atY)) {
                    onScreen |= bit;
                    typing = null;
                    if (!CgScreens.isOpen(FreeMouse.INSTANCE)) return false;
                    CgScreens.close(FreeMouse.INSTANCE);
                    return true;
                }
                onPanel |= bit;
                POINTER.held = typing = POINTER.under;
                POINTER.send(POINTER.held, POINTER.x, POINTER.y, event.button(), true, 0);
                return true;
            }
            if ((onPanel & bit) == 0) {
                onScreen &= ~bit;
                return false;
            }
            follow(atX, atY);
            CgWidgetComponent panel = POINTER.held;
            onPanel &= ~bit;
            if (onPanel == 0) POINTER.held = null;
            if (panel != null) POINTER.send(panel, POINTER.x, POINTER.y, event.button(), false, 0);
            return true;
        }

        @Override
        public boolean scrolled(CgSystemInput.Mouse.Event event) {
            if (!follow(event.x(), event.y())) return false;
            POINTER.send(POINTER.under, POINTER.x, POINTER.y, CgMouseCodes.NONE, false, event.wheelDelta());
            return true;
        }

        @Override
        public boolean key(CgSystemInput.Keyboard.Event event) {
            if (typing == null) return false;
            if (typing.content.key(event)) return true;
            if (event.key() != CgKeyCodes.KEY_ESCAPE) return false;
            // Escape the panel has no use for leaves it, one step before closing the screen; the free mouse is only
            // for the panel, so there it closes at once
            if (!event.pressed() || CgScreens.isOpen(FreeMouse.INSTANCE)) return false;
            typing = null;
            return true;
        }

        @Override
        public boolean character(CgSystemInput.Keyboard.Event event) {
            return typing != null && typing.content.key(event);
        }

        @Override
        public boolean composition(String text, int caret) {
            return typing != null && typing.content.composition(text, caret);
        }
    }
}
