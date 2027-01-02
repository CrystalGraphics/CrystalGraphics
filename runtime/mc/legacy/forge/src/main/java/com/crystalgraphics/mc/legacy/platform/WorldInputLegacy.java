package com.crystalgraphics.mc.legacy.platform;

import com.crystalgraphics.platform.input.CgInputStage;
import com.crystalgraphics.platform.input.CgKeyCodes;
import com.crystalgraphics.platform.input.CgMouseCodes;
import com.crystalgraphics.platform.input.CgSystemInput;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.InputEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiIngameMenu;
import net.minecraftforge.client.event.MouseEvent;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * {@code CgInputStage.WORLD} on Forge 1.8-1.12.2: the mouse and keys while the player plays. A button or the wheel a listener takes
 * never reaches the game. A key cannot be held back here; Escape a listener takes has its pause menu closed again.
 */
public final class WorldInputLegacy {

    private static final float WHEEL_NOTCH = -1f / 120f;

    @SubscribeEvent
    public void onMouse(MouseEvent event) {
        if (!CgInputStage.WORLD.listening() || Minecraft.getMinecraft().currentScreen != null) return;
        int button = Mouse.getEventButton();
        float wheel = Mouse.getEventDWheel() * WHEEL_NOTCH;
        boolean taken = false;
        if (wheel != 0f) {
            taken = CgInputStage.WORLD.scrolled(new CgSystemInput.Mouse.Event(0, 0, 0, 0,
                    CgMouseCodes.NONE, false, wheel, -1L));
        } else if (button != -1) {
            taken = CgInputStage.WORLD.mouseButton(new CgSystemInput.Mouse.Event(0, 0, 0, 0,
                    button, Mouse.getEventButtonState(), 0f, System.currentTimeMillis()));
        }
        if (taken) event.setCanceled(true);
    }

    @SubscribeEvent
    public void onKey(InputEvent.KeyInputEvent event) {
        if (!CgInputStage.WORLD.listening()) return;
        Minecraft mc = Minecraft.getMinecraft();
        int key = Keyboard.getEventKey();
        // Escape has opened the pause menu by now
        boolean paused = key == CgKeyCodes.KEY_ESCAPE && mc.currentScreen instanceof GuiIngameMenu;
        if (mc.currentScreen != null && !paused) return;
        boolean taken = CgInputStage.WORLD.key(new CgSystemInput.Keyboard.Event((char) 0, key,
                Keyboard.getEventKeyState(), false, System.currentTimeMillis()));
        if (taken && paused) mc.displayGuiScreen(null);
    }
}
