package com.crystalgraphics.input;

import com.crystalgraphics.platform.input.CgKeyCodes;
import com.crystalgraphics.platform.input.CgMouseCodes;
import com.crystalgraphics.platform.input.CgSystemInput;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class CgInputRouterTest {

    /* A rectangle that logs what reaches it, with at most one surface inside it at an offset */
    private final class Box implements CgInputSurface {
        final String name;
        float width = 100, height = 100, childX, childY;
        Box child;
        boolean uses = true, world, blocks;

        Box(String name) {
            this.name = name;
        }

        @Override
        public void pick(float x, float y, CgPick out) {
            if (x < 0 || y < 0 || x >= width || y >= height) return;
            if (blocks) out.block();
            else if (child != null && x >= childX && y >= childY && x < childX + child.width && y < childY + child.height) {
                float atX = childX, atY = childY;
                out.child(child, new CgSurfaceMapping() {
                    @Override
                    public boolean in(float px, float py, float[] to) {
                        to[0] = px - atX;
                        to[1] = py - atY;
                        return true;
                    }

                    @Override
                    public boolean out(float px, float py, float[] to) {
                        to[0] = px + atX;
                        to[1] = py + atY;
                        return true;
                    }
                });
            } else out.here();
        }

        @Override
        public void pointer(CgSystemInput.Mouse.Event e, CgPointerSource source) {
            String what = e.wheelDelta() != 0f ? "wheel" : e.button() < 0 ? "move" : e.state() ? "press" : "release";
            log.add(name + " " + what + " " + e.x() + "," + e.y());
        }

        @Override
        public void pointerLeft(CgPointerSource source) {
            log.add(name + " left");
        }

        @Override
        public void cancel(CgPointerSource source) {
            log.add(name + " cancel");
        }

        @Override
        public void childPressed() {
            log.add(name + " child pressed");
        }

        @Override
        public boolean key(CgSystemInput.Keyboard.Event key) {
            log.add(name + " key " + (key.key() == CgKeyCodes.KEY_NONE ? "'" + key.character() + "'"
                    : key.key() + (key.pressed() ? " down" : " up")));
            return uses;
        }

        @Override
        public void focus(boolean held) {
            log.add(name + (held ? " focused" : " blurred"));
        }

        @Override
        public boolean textInputArea(float[] out) {
            out[0] = 5;
            out[1] = 6;
            out[2] = 1;
            out[3] = 10;
            return true;
        }

        @Override
        public boolean aimable() {
            return world;
        }
    }

    private final List<String> log = new ArrayList<>();
    private CgInputRouter router;
    private Box screen, app;

    @Before
    public void setUp() {
        router = new CgInputRouter();
        screen = new Box("screen");
        app = new Box("app");
        screen.width = screen.height = 500;
        screen.child = app;
        screen.childX = 100;
        screen.childY = 200;
        router.layer(0, screen);
    }

    private boolean move(int x, int y) {
        return router.pointer(CgPointerSource.MOUSE, new CgSystemInput.Mouse.Event(x, y, 0, 0, CgMouseCodes.NONE, false, 0, 0));
    }

    private boolean button(int x, int y, boolean down) {
        return router.pointer(CgPointerSource.MOUSE,
                new CgSystemInput.Mouse.Event(x, y, 0, 0, CgMouseCodes.LEFT_BUTTON, down, 0, 0));
    }

    private boolean key(int code, boolean down) {
        return router.key(new CgSystemInput.Keyboard.Event((char) 0, code, down, false, 0));
    }

    private boolean type(char c) {
        return router.key(new CgSystemInput.Keyboard.Event(c, CgKeyCodes.KEY_NONE, true, false, 0));
    }

    @Test
    public void aSurfaceInsideReceivesItsOwnPixels() {
        assertTrue(button(110, 220, true));
        assertTrue(log.contains("app press 10,20"));
        assertTrue(log.contains("screen child pressed"));
        assertSame(app, router.focused());
    }

    @Test
    public void aHeldPressKeepsItsSurfaceOutsideIt() {
        button(110, 220, true);
        log.clear();
        move(10, 10);
        button(10, 10, false);
        assertEquals("app move -90,-190", log.get(0));
        assertEquals("app release -90,-190", log.get(1));
        // And only then is it told the pointer left
        assertTrue(log.contains("app left"));
    }

    @Test
    public void movingIntoAnInnerSurfaceHoversWhatHoldsIt() {
        move(10, 10);
        log.clear();
        move(110, 220);
        assertEquals(List.of("screen move 110,220", "app move 10,20"), log);
        log.clear();
        move(10, 10);
        assertEquals(List.of("app left", "screen move 10,10"), log);
    }

    @Test
    public void somethingElseInFrontLetsNothingBehindHaveThePoint() {
        Box world = new Box("world");
        world.world = true;
        router.layer(100, world);
        screen.blocks = true;
        screen.child = null;
        assertFalse(button(10, 10, true));
        assertTrue(log.isEmpty());
        // A press that reached nothing keeps the moves after it from reaching anything
        screen.blocks = false;
        screen.width = screen.height = 5;
        assertFalse(move(10, 10));
        button(10, 10, false);
        assertTrue(move(10, 10));
        assertTrue(log.contains("world move 10,10"));
    }

    @Test
    public void theCrosshairReachesOnlyTheWorldAndNeverTakesTheKeyboard() {
        Box world = new Box("world");
        world.world = true;
        router.layer(100, world);
        router.pointer(CgPointerSource.CROSSHAIR,
                new CgSystemInput.Mouse.Event(50, 50, 0, 0, CgMouseCodes.LEFT_BUTTON, true, 0, 0));
        assertEquals(List.of("world press 50,50"), log);
        assertNull(router.focused());
    }

    @Test
    public void aKeysReleaseAndCharacterFollowItsPress() {
        button(110, 220, true);
        button(110, 220, false);
        assertTrue(key(65, true));
        router.focus(screen);
        log.clear();
        key(65, false);
        assertEquals(List.of("app key 65 up"), log);
    }

    @Test
    public void aShortcutTakesTheCharacterAndReleaseWithIt() {
        button(110, 220, true);
        router.shortcut(event -> event.key() == CgKeyCodes.KEY_G);
        log.clear();
        assertTrue(key(CgKeyCodes.KEY_G, true));
        assertTrue(type('g'));
        assertTrue(key(CgKeyCodes.KEY_G, false));
        assertTrue(log.isEmpty());
    }

    @Test
    public void aKeyNotUsedGoesToWhatHoldsTheSurface() {
        button(110, 220, true);
        app.uses = false;
        log.clear();
        assertTrue(key(65, true));
        assertEquals(List.of("app key 65 down", "screen key 65 down"), log);
        screen.uses = false;
        assertFalse(key(66, true));
    }

    @Test
    public void aKeyFoundUnusedLateGoesOutwardThenBackToTheHost() {
        List<CgSystemInput.Keyboard.Event> back = new ArrayList<>();
        router.onUnclaimed(back::add);
        button(110, 220, true);
        screen.uses = false;
        router.unused(app, new CgSystemInput.Keyboard.Event((char) 0, 65, true, false, 0));
        assertEquals(1, back.size());
    }

    @Test
    public void aSurfaceRemovedMidPressIsCancelledNotReleased() {
        button(110, 220, true);
        log.clear();
        router.removed(app);
        assertTrue(log.contains("app cancel"));
        assertFalse(log.stream().anyMatch(line -> line.contains("release")));
        assertSame(screen, router.focused());
    }

    @Test
    public void losingTheWindowCancelsWhatIsHeld() {
        button(110, 220, true);
        log.clear();
        router.cancelAll();
        assertTrue(log.contains("app cancel"));
        assertNull(router.focused());
    }

    @Test
    public void aWheelStaysWithTheSurfaceItBeganOnUntilThePointerMoves() {
        router.pointer(CgPointerSource.MOUSE, new CgSystemInput.Mouse.Event(110, 220, 0, 0, -1, false, 1, 0));
        screen.childX = 400;
        log.clear();
        router.pointer(CgPointerSource.MOUSE, new CgSystemInput.Mouse.Event(110, 220, 0, 0, -1, false, 1, 0));
        assertEquals("app wheel", log.get(0).substring(0, 9));
    }

    @Test
    public void theCaretIsMappedOutToTheWindow() {
        button(110, 220, true);
        float[] area = new float[4];
        assertTrue(router.textInputArea(area));
        assertEquals(105, area[0], 0.01);
        assertEquals(206, area[1], 0.01);
        assertEquals(10, area[3], 0.01);
    }
}
