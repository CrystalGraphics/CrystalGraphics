package com.crystalgraphics.platform.service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;


import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.platform.CgService;
import com.crystalgraphics.platform.input.CgSystemInput;

/**
 * A screen of the engine's in front of the host's game: what a UI drawn at the {@code SCREEN} render stage puts up to
 * take the player's attention. The host treats it as a screen of its own -- the cursor free, the player still, input
 * through {@code CgInputStage.SCREEN}, the {@code SCREEN} stage drawn over it each frame, Escape its owner's rather
 * than the pause menu's -- and it draws nothing itself and pauses the game only where its owner says
 * ({@link Owner#pausesGame}).
 *
 * <pre>{@code
 * final class Menu implements CgScreens.Owner {
 *     public void shown()  { layout(); }                  // up, and again on every resize
 *     public void hidden() { save(); }                    // down: closed, or another screen took its place
 * }
 * Menu menu = new Menu();
 * CgScreens.open(menu);
 * CgRenderStage.SCREEN.register(CgRenderStage.VIEWPORT_WIDGETS, frame -> {
 *     if (CgScreens.isOpen(menu)) menu.draw(frame.canvas());
 * });
 * }</pre>
 *
 * <p>An owner that plays itself off first takes Escape and closes once it has:</p>
 *
 * <pre>{@code
 * public void escape() { animateOut(() -> CgScreens.close(this)); }
 * }</pre>
 *
 * <ul>
 *   <li>Client and render thread. Without a host (a server, a test) nothing opens and nothing is open.</li>
 *   <li>{@link #close} lands at the host's next tick, never inside the frame being drawn: {@link Owner#hidden} follows
 *       it there.</li>
 *   <li>A key the {@code SCREEN} input stage took and its listener left goes back through {@link #giveBack}.</li>
 * </ul>
 */
public final class CgScreens {

    /** What has a screen up, and hears it come and go. */
    public interface Owner {

        /** Its screen is up: once opened, and again whenever the host lays its screens out (a resize). */
        default void shown() {
        }

        /** Its screen is down: closed, or replaced by another screen. */
        default void hidden() {
        }

        /** Escape, which no listener of the {@code SCREEN} input stage took: closes it unless overridden. */
        default void escape() {
            close(this);
        }

        /** Whether the game's HUD is hidden while it is up, where the host draws its HUD over screens (1.21.6 to 26.0). */
        default boolean hidesHud() {
            return false;
        }

        /**
         * Whether a single-player game stops while it is up, as the host's own container screens stop it. A paused
         * integrated server pumps no connection, so a screen of a server's UI leaves it false.
         */
        default boolean pausesGame() {
            return false;
        }

        /**
         * Where text is being typed, in device pixels from the top left, into {@code out} as x, y, width, height: where an
         * input method opens its candidate list, on a host that asks (26.3's SDL). False while nothing is.
         */
        default boolean textInputArea(float[] out) {
            return false;
        }

        /**
         * Where its container panel is, in the game's GUI units, into {@code out} as x, y, width, height: what a host
         * container screen reports as its own ({@code leftPos}, {@code topPos}, the image size), so a mod reading vanilla's
         * geometry finds ours. False while it has none laid out.
         */
        default boolean panel(float[] out) {
            return false;
        }

        /**
         * Whether something of this screen's is at ({@code x}, {@code y}) in window pixels, so a panel in the world
         * behind it is left alone. All of it, unless the screen says which parts of it are empty.
         */
        default boolean covers(float x, float y) {
            return true;
        }

        /** The menu slot under its pointer, as a host container screen's hovered slot; -1 for none. */
        default int hoveredSlot() {
            return -1;
        }

        /**
         * Where each menu slot is drawn, x, y per slot in the game's GUI units from the panel's corner, NaN for one it
         * does not place: what the host writes into the game's slots, so a mod finding slots by position finds ours.
         * Null to leave every slot where its menu put it, as for a vanilla menu, whose slots a screen matches already.
         */
        default float[] slotPlaces() {
            return null;
        }
    }

    /** Makes the owner of a screen for a menu as the server opens it; null leaves the game's screen. Client thread. */
    public interface MenuScreen {
        Owner open(String menuType);

        /** The same, told what else a client knows as a menu opens: its title and slot count. By default the type alone. */
        default Owner open(String menuType, String title, int slots) {
            return open(menuType);
        }
    }

    /** What a host answers: its screen of the engine's, one class per era, {@code Screens<Era>}. */
    public interface Host {

        /** Puts {@code owner}'s screen up in front, replacing any other; nothing if it is up already. */
        void open(Owner owner);

        /** Takes {@code owner}'s screen down at the next tick, if it is in front. */
        void close(Owner owner);

        /** The owner of the screen in front when it is the engine's; null for the host's own or none. */
        Owner front();

        /** Whether any screen is in front, the host's or the engine's. */
        boolean anyFront();

        /** Delivers {@code key} again through the window's input, as though no listener had seen it. */
        void giveBack(CgSystemInput.Keyboard.Event key);

        /** {@link Owner#covers} for the host's own screen in front. */
        default boolean covers(float x, float y) {
            return true;
        }

        /** Delivers a wheel of {@code notches} (positive down) again through the window's input, where the pointer is. */
        default void giveBackWheel(float notches) {
        }

        /** Closes whatever screen is in front, the host's own included. */
        void closeFront();

        /** Puts the game's chat screen up: one of the host's own, in front of an engine screen. */
        void openChat();

        /** Puts the game's inventory screen up, as its inventory key does. */
        void openInventory();

        Host NONE = new Host() {
            @Override public void open(Owner owner) { }
            @Override public void close(Owner owner) { }
            @Override public Owner front() { return null; }
            @Override public boolean anyFront() { return false; }
            @Override public void giveBack(CgSystemInput.Keyboard.Event key) { }
            @Override public void closeFront() { }
            @Override public void openChat() { }
            @Override public void openInventory() { }
        };
    }

    /** The slot a host fills, on a client. */
    public static final CgService<Host> HOST = CgService.of("crystalgraphics:screens", Host.NONE);

    private static final Map<String, MenuScreen> MENU_SCREENS = new ConcurrentHashMap<>();
    private static final List<MenuScreen> ANY_MENU = new CopyOnWriteArrayList<>();

    private CgScreens() {
    }

    private static Host host() {
        return CgPlatform.get(HOST);
    }

    /**
     * Shows the engine's screen instead of the game's whenever the server opens a menu of {@code menuType}: the host
     * opens its own container screen over that menu (vanilla's slots, so its gestures and every mod reading its slots
     * work) and {@code screen}'s owner draws it. Null removes it.
     *
     * <pre>{@code
     * CgScreens.replaceMenu("minecraft:furnace", type -> new FurnaceUi().owner());
     * }</pre>
     *
     * <ul>
     *   <li>{@code menuType} is vanilla's id, {@code minecraft:generic_9x3}; legacy and 1.7.10 have no menu types and keep
     *       their own screens.</li>
     *   <li>The owner's slots must sit where the menu's are: {@link Owner#panel} places the host's.</li>
     * </ul>
     */
    public static void replaceMenu(String menuType, MenuScreen screen) {
        if (screen == null) MENU_SCREENS.remove(menuType);
        else MENU_SCREENS.put(menuType, screen);
    }

    /**
     * Asks {@code screen} of every menu that opens with no screen registered for its type, in the order these were
     * given: the first owner answered shows it; all answering null leaves the game's screen. For a choice by more than
     * the type.
     *
     * <pre>{@code
     * CgScreens.replaceMenus(new CgScreens.MenuScreen() {
     *     public Owner open(String type) { return null; }
     *     public Owner open(String type, String title, int slots) {
     *         return title.startsWith("Ender") ? new EnderUi().owner() : null;
     *     }
     * });
     * }</pre>
     */
    public static void replaceMenus(MenuScreen screen) {
        ANY_MENU.add(screen);
    }

    /**
     * The owner of the screen to show instead of the game's for a menu opening: the one registered for its type, else
     * the first {@link #replaceMenus} one answering. Null for the game's own. Hosts, client thread.
     */
    public static Owner menuOwner(String menuType, String title, int slots) {
        MenuScreen screen = MENU_SCREENS.get(menuType);
        if (screen != null) return screen.open(menuType, title, slots);
        for (MenuScreen any : ANY_MENU) {
            Owner owner = any.open(menuType, title, slots);
            if (owner != null) return owner;
        }
        return null;
    }

    /** Puts {@code owner}'s screen up in front of whatever is there; nothing if it is up already. */
    public static void open(Owner owner) {
        host().open(owner);
    }

    /** Takes {@code owner}'s screen down at the host's next tick; nothing if it is not in front. */
    public static void close(Owner owner) {
        host().close(owner);
    }

    /** Whether {@code owner}'s screen is the one in front. */
    public static boolean isOpen(Owner owner) {
        return host().front() == owner;
    }

    /** {@link Owner#covers} for whatever screen is in front. */
    public static boolean covers(float x, float y) {
        Owner front = host().front();
        return front != null ? front.covers(x, y) : host().covers(x, y);
    }

    /** Whether any screen is in front, the host's own or the engine's. */
    public static boolean anyOpen() {
        return host().anyFront();
    }

    /**
     * Gives the screen in front a key a {@code SCREEN} input listener took and then left: a listener answering a frame
     * late (a UI on its own thread) takes every key and returns those it did not want. From 1.13 the key goes back
     * through the window's own input, so the game, the loader's screen events and every mod see it as though no listener
     * had: a recipe viewer's R and U work over an engine screen as over the game's. The engine's screen gives an Escape
     * press to its owner ({@link Owner#escape}).
     *
     * <pre>{@code
     * for (CgSystemInput.Keyboard.Event key; (key = ui.pollUnhandledKey()) != null; ) CgScreens.giveBack(key);
     * }</pre>
     *
     * <ul>
     *   <li>A key carries a key code or a character, never both; each reaches the matching handler.</li>
     *   <li>Releases reach only a host whose screens take them (from 1.8): 1.7.10's screens hear presses alone.</li>
     *   <li>Below 1.13 (LWJGL 2, polled input, nothing to re-enter) the key is typed into the screen in front, past the
     *       loader's events.</li>
     * </ul>
     */
    public static void giveBack(CgSystemInput.Keyboard.Event key) {
        host().giveBack(key);
    }

    /**
     * {@link #giveBack} for the wheel: a turn the {@code SCREEN} stage took and its listener left (no scroller moved, no
     * shortcut fired) goes back through the window's own scroll input, so a mod scrolling over a screen's slots (Mouse
     * Tweaks) sees it as over the game's. Nothing where the host has no input to re-enter (below 1.13).
     *
     * <pre>{@code
     * for (float notches; !Float.isNaN(notches = ui.pollUnhandledWheel()); ) CgScreens.giveBackWheel(notches);
     * }</pre>
     */
    public static void giveBackWheel(float notches) {
        host().giveBackWheel(notches);
    }

    /** Closes whatever screen is in front, the host's own included: the pause menu an unfocused window keeps opening. */
    public static void closeFront() {
        host().closeFront();
    }

    /** Puts the game's chat screen up, one of its own: what an engine screen does under a screen it does not own. */
    public static void openChat() {
        host().openChat();
    }

    /**
     * Puts the game's inventory screen up, as its inventory key does: in creative, the creative screen. For an
     * unattended run comparing an engine screen with the game's own.
     */
    public static void openInventory() {
        host().openInventory();
    }
}
