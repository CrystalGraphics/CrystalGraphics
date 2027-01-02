package com.crystalgraphics.world.placement;

import com.crystalgraphics.collision.CgCollisionWorld;
import com.crystalgraphics.job.reply.CgReply;
import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.platform.input.CgInput;
import com.crystalgraphics.platform.input.CgInputStage;
import com.crystalgraphics.platform.input.CgKeyCodes;
import com.crystalgraphics.platform.input.CgSystemInput;
import com.crystalgraphics.platform.world.CgEntityQuery;
import com.crystalgraphics.platform.world.CgWorldQuery;
import com.crystalgraphics.world.placement.client.CgPlacementControls;
import com.crystalgraphics.world.placement.session.CgPlaced;
import com.crystalgraphics.world.placement.session.CgPlacementSession;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/* Open air: everything floats, and may be placed */
public class CgPlacementControlsTest {

    private final CgCollisionWorld world = CgCollisionWorld.of(CgWorldQuery.NONE, CgEntityQuery.NONE);
    private int placed;

    private final CgPlacementSession session = CgPlacementSession.pick(CgPlacementRules.of(2)).width(4)
            .target(at -> {
                placed++;
                return CgReply.of(new CgPlaced() {
                    @Override public void move(CgPlacement to) { }
                    @Override public void remove() { }
                });
            }).start();

    private final CgPlacementControls controls = CgPlacementControls.attach(session);

    private static final Set<Integer> DOWN = new HashSet<>();

    @Before
    public void mouse() {
        DOWN.clear();
        CgPlatform.provide(CgInput.HOST, (CgInput.Host) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {CgInput.Host.class}, (proxy, method, args) -> method.getName().equals("isMouseDown")
                        ? (Object) DOWN.contains((Integer) args[0]) : method.invoke(CgInput.Host.NONE, args)));
    }

    @After
    public void detach() {
        controls.close();
        CgPlatform.provide(CgInput.HOST, CgInput.Host.NONE);
    }

    private void frame() {
        session.update(0.016f, world, 0, 1.62, 0, 0, 0);
        controls.update();
    }

    private static boolean button(int button, boolean down) {
        if (down) DOWN.add(button);
        else DOWN.remove(button);
        return CgInputStage.WORLD.mouseButton(new CgSystemInput.Mouse.Event(0, 0, 0, 0, button, down, 0, 0));
    }

    private static boolean scroll(int steps) {
        return CgInputStage.WORLD.scrolled(new CgSystemInput.Mouse.Event(0, 0, 0, 0, -1, false, steps, 0));
    }

    private static boolean key(int key, boolean down) {
        return CgInputStage.WORLD.key(new CgSystemInput.Keyboard.Event((char) 0, key, down, false, 0));
    }

    @Test
    public void aClickPlacesAndKeepsItsReleaseFromTheGame() {
        frame();
        assertTrue(button(0, true));
        assertEquals(1, placed);
        frame();
        assertFalse("still listening for the release", controls.closed());
        assertTrue(button(0, false));
        assertTrue(controls.closed());
        assertFalse("the next click is the game's", button(0, true));
    }

    @Test
    public void scrollSizesAndAltScrollPushesAway() {
        frame();
        double z = session.solution().placement().z();
        assertTrue(scroll(1));
        frame();
        assertEquals(4 * 1.08, session.solution().placement().width(), 1e-4);
        assertTrue("Alt never reaches the desktop's key", key(CgKeyCodes.KEY_LMENU, true));
        assertTrue(scroll(2));
        frame();
        // A notch is a notch, however far the wheel says it went
        assertEquals(z + 0.5, session.solution().placement().z(), 1e-6);
    }

    @Test
    public void escapeAndRightClickPutItAway() {
        frame();
        assertTrue(key(CgKeyCodes.KEY_ESCAPE, true));
        assertEquals(CgPlacementSession.State.CANCELLED, session.state());
        assertEquals(0, placed);
        controls.update();
        assertTrue(controls.closed());
    }

    @Test
    public void aReleaseAScreenTookStillLetsGo() {
        frame();
        assertTrue(button(1, true));
        controls.update();
        assertFalse("the button is still down", controls.closed());
        DOWN.clear();   // released over the screen that opened, which hears it instead
        controls.update();
        assertTrue(controls.closed());
    }

    @Test
    public void movementKeysAreNeverTaken() {
        frame();
        for (int key : new int[] {CgKeyCodes.KEY_W, CgKeyCodes.KEY_A, CgKeyCodes.KEY_S, CgKeyCodes.KEY_D,
                CgKeyCodes.KEY_SPACE, CgKeyCodes.KEY_LSHIFT, CgKeyCodes.KEY_LCONTROL}) {
            assertFalse(key(key, true));
        }
    }
}
