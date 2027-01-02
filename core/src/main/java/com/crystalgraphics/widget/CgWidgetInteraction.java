package com.crystalgraphics.widget;

import com.crystalgraphics.camera.CgCamera;
import com.crystalgraphics.collision.hit.CgHit;
import com.crystalgraphics.platform.input.CgInputListener;
import com.crystalgraphics.platform.input.CgInputStage;
import com.crystalgraphics.platform.input.CgMouseCodes;
import com.crystalgraphics.platform.input.CgSystemInput;
import com.crystalgraphics.world.placement.CgPlacement;
import com.crystalgraphics.world.placement.client.CgEye;
import com.crystalgraphics.world.placement.client.CgPlacing;
import com.crystalgraphics.world.placement.solve.CgPlacements;
import org.joml.Vector3d;

import javax.annotation.Nullable;

/*
 * The crosshair as a pointer on panels in the world: Unreal's UWidgetInteractionComponent with its centre-screen source.
 * The first panel the ray meets gets the pointer, a solid block before it stops the ray, and a press keeps the pointer
 * on its panel until released.
 */
final class CgWidgetInteraction implements CgInputListener {

    private static final CgWidgetInteraction POINTER = new CgWidgetInteraction();
    private static boolean listening;

    private final CgHit hit = new CgHit();
    @Nullable
    private CgWidgetComponent under, held;
    private int x, y;

    private CgWidgetInteraction() {
    }

    static void listen() {
        if (listening) return;
        listening = true;
        // After a hold's controls, which take the click that places
        CgInputStage.WORLD.register(100, POINTER);
    }

    /* Once a frame, before the panels draw: where the crosshair is now */
    static void frame(CgCamera camera) {
        if (listening) POINTER.aim(CgEye.of(camera));
    }

    private void aim(CgEye eye) {
        double yaw = Math.toRadians(eye.yaw()), pitch = Math.toRadians(eye.pitch());
        double dx = Math.sin(yaw) * Math.cos(pitch), dy = -Math.sin(pitch), dz = Math.cos(yaw) * Math.cos(pitch);
        CgWidgetComponent struck = null;
        double nearest = Double.MAX_VALUE;
        for (CgWidgetComponent panel : CgWorldWidgets.all()) {
            if (panel.hidden || !(panel.reach > 0) || held != null && panel != held) continue;
            double far = CgPlacements.strikes(panel.placement, eye.x(), eye.y(), eye.z(), dx, dy, dz);
            if (far >= 0 && far < nearest && far <= panel.reach) {
                struck = panel;
                nearest = far;
            }
        }
        if (struck != null && held == null
                && CgPlacing.world().ray().at(eye.x(), eye.y(), eye.z()).along(dx, dy, dz, nearest - 0.05)
                .blocksOnly().first(hit)) {
            struck = null;
        }
        if (under != null && under != struck) send(under, -1, -1, CgMouseCodes.NONE, false, 0);
        under = struck;
        if (struck == null) return;
        CgPlacement at = struck.placement;
        Vector3d from = at.point(-0.5, 0.5, new Vector3d());
        Vector3d across = at.point(0.5, 0.5, new Vector3d()).sub(from), down = at.point(-0.5, -0.5, new Vector3d()).sub(from);
        Vector3d on = new Vector3d(eye.x() + dx * nearest, eye.y() + dy * nearest, eye.z() + dz * nearest).sub(from);
        int wide = struck.pixels, tall = Math.max(1, Math.round(wide * at.height() / at.width()));
        x = (int) Math.round(on.dot(across) / across.lengthSquared() * wide);
        y = (int) Math.round(on.dot(down) / down.lengthSquared() * tall);
        send(struck, x, y, CgMouseCodes.NONE, false, 0);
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
}
