package com.crystalgraphics.mc.modern.platform;

import com.crystalgraphics.platform.input.CgInput;
import com.crystalgraphics.platform.input.CgInputStage;
import com.crystalgraphics.platform.input.CgMouseCodes;
import com.crystalgraphics.platform.input.CgSystemInput;
import net.minecraft.client.Minecraft;

/*
 * CgInputStage.WORLD on every modern loader: the window's input while the player plays, before Minecraft hears it.
 * Chained on the first time something listens, so a game with no listener is untouched.
 */
final class WorldInputModern implements InputCallbacksModern.Sink {

    private static boolean chained;

    private WorldInputModern() {}

    /* Once a frame, render thread */
    static void frame() {
        if (chained || !CgInputStage.WORLD.listening()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;
        chained = true;
        InputCallbacksModern.chain(Windows.handle(mc), new WorldInputModern());
    }

    private static boolean playing() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.level != null && CgMinecraftClient.screen(mc) == null && CgInputStage.WORLD.listening();
    }

    @Override
    public boolean mouseButton(int hostButton, boolean pressed) {
        return playing() && CgInputStage.WORLD.mouseButton(new CgSystemInput.Mouse.Event(0, 0, 0, 0,
                CgInput.mouseButton(hostButton), pressed, 0f, System.currentTimeMillis()));
    }

    @Override
    public boolean key(int hostKey, boolean pressed) {
        return playing() && CgInputStage.WORLD.key(new CgSystemInput.Keyboard.Event((char) 0, CgInput.key(hostKey),
                pressed, false, System.currentTimeMillis()));
    }

    @Override
    public boolean character(int codepoint) {
        return false;
    }

    @Override
    public boolean scrolled(double delta) {
        return playing() && CgInputStage.WORLD.scrolled(new CgSystemInput.Mouse.Event(0, 0, 0, 0,
                CgMouseCodes.NONE, false, (float) -delta, -1L));
    }
}
