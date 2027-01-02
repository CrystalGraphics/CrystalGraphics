package com.crystalgraphics.mc.modern.fabric;

import com.crystalgraphics.mc.modern.platform.InputCallbacksModern;
import com.crystalgraphics.mc.modern.platform.ScreenInputModern;
import com.crystalgraphics.mc.modern.platform.Windows;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;

/**
 * The screen's input on Fabric, fired on {@code CgInputStage.SCREEN} through {@link ScreenInputModern}. Fabric API has
 * no character event and no input event outside a screen, so this chains the window's own callbacks at
 * {@code CLIENT_STARTED}; not forwarding to the previous callback is the cancellation.
 *
 * <p>Characters go on {@code glfwSetCharModsCallback}, not {@code glfwSetCharCallback}: Minecraft installs its handler on
 * the mods variant and GLFW fires both for one keystroke, so hooking the plain one sits beside Minecraft's handler and
 * declining to forward suppresses nothing.</p>
 *
 * <p>From 26.3 the same chain is SDL's event filter: returning false drops an event before Minecraft polls it. Keys
 * arrive as scancodes, buttons count from 1 and characters are {@code SDL_EVENT_TEXT_INPUT}, sent only while text input
 * is started. A filter can run for an event pushed from another thread; it acts only on the render thread's.</p>
 *
 * <p>A held key's repeats go as presses, as Forge's and NeoForge's screen events deliver them.</p>
 */
final class ScreenInputFabric {

    private ScreenInputFabric() {}

    static void register() {
        ClientLifecycleEvents.CLIENT_STARTED.register(client ->
                InputCallbacksModern.chain(Windows.handle(client), ScreenInputModern.SINK));
    }
}
