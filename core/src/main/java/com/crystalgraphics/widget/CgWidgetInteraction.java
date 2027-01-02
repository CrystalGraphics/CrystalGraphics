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

import javax.annotation.Nullable;

/*
 * Using a panel (the right button on it) focuses it: a see-through screen opens and the mouse and keyboard are the
 * panel's until Escape or a click off it. Unreal's mouse interaction source.
 *
 * The crosshair as a pointer on panels in the world: Unreal's UWidgetInteractionComponent with its centre-screen source.
 * The first panel the ray meets gets the pointer, a solid block before it stops the ray, and a press keeps the pointer
 * on its panel until released.
 */
final class CgWidgetInteraction implements CgInputListener {

    private static final CgWidgetInteraction POINTER = new CgWidgetInteraction();
    private static boolean listening;
    /* Frees the mouse for the panel the crosshair is on; not yet a binding a player can change */
    private static final int FREE_MOUSE = CgKeyCodes.KEY_G;
    private static final Focus FOCUS = new Focus();

    private final CgHit hit = new CgHit();
    @Nullable
    private CgWidgetComponent under, held;
    private int x, y;

    private CgWidgetInteraction() {
    }

    /* Whether the pointer is on {@code panel}, by the crosshair or by focus */
    static boolean on(CgWidgetComponent panel) {
        return POINTER.under == panel || FOCUS.panel == panel;
    }

    static void listen() {
        if (listening) return;
        listening = true;
        // After a hold's controls, which take the click that places
        CgInputStage.WORLD.register(100, POINTER);
        // Ahead of every other screen's router, and deaf unless focus is ours
        CgInputStage.SCREEN.register(-1000, FOCUS);
    }

    /* Once a frame, before the panels draw: where the crosshair is now */
    static void frame(CgCamera camera) {
        if (!listening) return;
        if (FOCUS.panel == null) {
            POINTER.aim(CgEye.of(camera));
        } else if (FOCUS.panel.state() == CgWidgetComponent.State.RELEASED) {
            CgScreens.close(FOCUS);
        } else {
            FOCUS.see(camera);
        }
    }

    private void aim(CgEye eye) {
        double yaw = Math.toRadians(eye.yaw()), pitch = Math.toRadians(eye.pitch());
        point(eye.x(), eye.y(), eye.z(), Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch),
                Math.cos(yaw) * Math.cos(pitch), null);
    }

    /* Moves the pointer along a ray: onto {@code only} alone, or the nearest panel that reaches */
    private void point(double ox, double oy, double oz, double dx, double dy, double dz,
                       @Nullable CgWidgetComponent only) {
        CgWidgetComponent struck = null;
        double nearest = Double.MAX_VALUE;
        if (held != null && (only == null || only == held)) {
            // A held button keeps its panel wherever the ray goes: a drag off its edge is a drag on its plane
            struck = held;
            nearest = plane(held.placement, ox, oy, oz, dx, dy, dz);
            if (nearest < 0) return;
        } else for (CgWidgetComponent panel : CgWorldWidgets.all()) {
            if (CgWorldWidgets.allHidden || panel.hidden || !(panel.reach > 0) || held != null && panel != held
                    || only != null && panel != only) continue;
            double far = CgPlacements.strikes(panel.placement, ox, oy, oz, dx, dy, dz);
            if (far >= 0 && far < nearest && (only != null || far <= panel.reach)) {
                struck = panel;
                nearest = far;
            }
        }
        if (struck != null && held == null && only == null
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
        FOCUS.panel = under;
        FOCUS.pressed = 0;
        FOCUS.see = false;
        CgScreens.open(FOCUS);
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

    /* The focus screen: the mouse casts the ray, and everything typed is the panel's */
    private static final class Focus implements CgScreens.Owner, CgInputListener {

        @Nullable
        private CgWidgetComponent panel;
        private final Matrix4f toWorld = new Matrix4f();
        private double eyeX, eyeY, eyeZ;
        /* The eye in the space toWorld answers in, which the camera's own matrices decide */
        private final Vector3f from = new Vector3f();
        private int width, height;
        /* Buttons pressed since it opened: the press that opened it is not the panel's, nor its release */
        private int pressed;
        private boolean see;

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

        /* The pointer to where the mouse is; false off the panel */
        private boolean follow(CgSystemInput.Mouse.Event event) {
            if (panel == null || !see) return false;
            float nx = 2f * event.x() / width - 1, ny = 1 - 2f * event.y() / height;
            // Two depths inside every convention's range; the ray leaves the eye's side
            Vector3f near = toWorld.transformProject(new Vector3f(nx, ny, 0.3f));
            Vector3f far = toWorld.transformProject(new Vector3f(nx, ny, 0.7f));
            if (near.distanceSquared(from) > far.distanceSquared(from)) {
                Vector3f swap = near;
                near = far;
                far = swap;
            }
            far.sub(near).normalize();
            POINTER.point(eyeX + near.x, eyeY + near.y, eyeZ + near.z, far.x, far.y, far.z, panel);
            return POINTER.under == panel;
        }

        @Override
        public boolean wants() {
            return panel != null && CgScreens.isOpen(this);
        }

        @Override
        public boolean mouseMoved(CgSystemInput.Mouse.Event event) {
            // The stage asks every listener, wanted or not
            if (!wants()) return false;
            follow(event);
            return true;
        }

        @Override
        public boolean mouseButton(CgSystemInput.Mouse.Event event) {
            if (!wants()) return false;
            boolean on = follow(event);
            int bit = 1 << Math.max(0, event.button());
            if (event.state()) {
                if (!on && pressed == 0) {
                    CgScreens.close(this);
                    return true;
                }
                pressed |= bit;
                POINTER.held = panel;
            } else {
                if ((pressed & bit) == 0) return true;
                pressed &= ~bit;
                if (pressed == 0) POINTER.held = null;
            }
            POINTER.send(panel, POINTER.x, POINTER.y, event.button(), event.state(), 0);
            return true;
        }

        @Override
        public boolean scrolled(CgSystemInput.Mouse.Event event) {
            if (!wants()) return false;
            if (follow(event)) {
                POINTER.send(panel, POINTER.x, POINTER.y, CgMouseCodes.NONE, false, event.wheelDelta());
            }
            return true;
        }

        @Override
        public boolean key(CgSystemInput.Keyboard.Event event) {
            // Escape is the screen's: the host closes it
            if (!wants()) return false;
            boolean used = panel.content.key(event);
            // Escape is the panel's while it uses it, to close a menu of its own; after that it leaves the panel
            return used || event.key() != CgKeyCodes.KEY_ESCAPE;
        }

        @Override
        public boolean character(CgSystemInput.Keyboard.Event event) {
            if (!wants()) return false;
            panel.content.key(event);
            return true;
        }

        @Override
        public boolean composition(String text, int caret) {
            return wants() && panel.content.composition(text, caret);
        }

        @Override
        public void hidden() {
            panel = null;
            POINTER.held = null;
        }
    }
}
