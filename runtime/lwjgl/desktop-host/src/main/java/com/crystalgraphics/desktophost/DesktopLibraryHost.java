package com.crystalgraphics.desktophost;

import com.crystalgraphics.desktop.DesktopAlert;
import com.crystalgraphics.desktop.DesktopClipboard;
import com.crystalgraphics.desktop.DesktopDrag;
import com.crystalgraphics.desktop.DesktopFileDialog;
import com.crystalgraphics.desktop.DesktopIcons;
import com.crystalgraphics.desktop.DesktopMediaControls;
import com.crystalgraphics.platform.CgDesktopLibrary;
import com.crystalgraphics.platform.CgFileDialog;
import com.crystalgraphics.platform.CgFileIcons;
import com.crystalgraphics.platform.CgMediaControls;
import com.crystalgraphics.platform.CgPlatform;
import com.crystalgraphics.platform.CgSystemSounds;
import com.crystalgraphics.platform.input.CgClipboard;
import com.crystalgraphics.platform.input.CgDragDrop;
import com.crystalgraphics.platform.input.CgModifiers;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;

/**
 * The adapter between the engine and the Natives {@code desktop} library: answers {@link CgClipboard} with
 * {@link DesktopClipboard}, {@link CgDragDrop} with {@link DesktopDrag}, {@link CgFileIcons} with {@link DesktopIcons},
 * {@link CgSystemSounds} with {@link DesktopAlert} and {@link CgMediaControls} with {@link DesktopMediaControls}.
 *
 * <p>Nothing calls it by name. It is listed as a {@link CgDesktopLibrary} service, so putting this module on a
 * classpath is what turns it on:</p>
 *
 * <pre>{@code
 * CgDesktopLibrary.installIfPresent(nativeWindow, nativeDisplay);   // finds this class, where the module is there
 * }</pre>
 *
 * <ul>
 *   <li>Where the library doesn't load, or {@code -Dcrystal.desktop=false} is set, it installs nothing and the
 *       toolkit's clipboard stays.</li>
 *   <li>It only translates: no clipboard or drag behaviour belongs here.</li>
 * </ul>
 */
public final class DesktopLibraryHost implements CgDesktopLibrary {

    @Override
    public void install(LongSupplier nativeWindow, LongSupplier nativeDisplay) {
        if (!DesktopClipboard.isAvailable()) return;
        CgPlatform.provide(CgClipboard.HOST, new Clipboard());
        CgPlatform.provide(CgDragDrop.HOST, new Drops(nativeWindow, nativeDisplay));
        CgPlatform.provide(CgFileIcons.HOST, new Icons());
        CgPlatform.provide(CgSystemSounds.HOST, new Sounds());
        if (DesktopMediaControls.isAvailable()) CgPlatform.provide(CgMediaControls.HOST, new Media(nativeWindow));
        if (DesktopFileDialog.isAvailable()) CgPlatform.provide(CgFileDialog.HOST, new Dialogs(nativeWindow));
    }

    private static final class Sounds implements CgSystemSounds.Host {
        @Override
        public void alert() {
            DesktopAlert.play();
        }

        @Override
        public boolean pin(boolean pinned) {
            return DesktopAlert.pin(pinned);
        }
    }

    private static final class Dialogs implements CgFileDialog.Host {

        private final LongSupplier window;

        Dialogs(LongSupplier window) {
            this.window = window;
        }

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public CompletableFuture<List<String>> show(CgFileDialog asked) {
            final DesktopFileDialog dialog = new DesktopFileDialog(asked.title(), asked.start(), asked.picksFolders(),
                    asked.picksMany(), asked.filters());
            CompletableFuture<List<String>> answer = new CompletableFuture<>();
            // Read here, on the caller's thread, which is the window's
            final long owner = window.getAsLong();
            Thread showing = new Thread(() -> {
                try {
                    answer.complete(dialog.show(owner));
                } catch (Throwable failed) {
                    answer.completeExceptionally(failed);
                }
            }, "crystal-file-dialog");
            showing.setDaemon(true);
            showing.start();
            answer.whenComplete((paths, failed) -> {
                if (answer.isCancelled()) dialog.close();
            });
            return answer;
        }
    }

    private static final class Media implements CgMediaControls.Host {

        private final LongSupplier window;

        Media(LongSupplier window) {
            this.window = window;
        }

        @Override
        public void show(CgMediaControls.Showing showing) {
            long now = window.getAsLong();
            if (now == 0) return;
            DesktopMediaControls.show(now, showing.title(), showing.artist(), showing.playing(), showing.position(),
                    showing.duration());
        }

        @Override
        public void artwork(byte[] image) {
            long now = window.getAsLong();
            if (now != 0) DesktopMediaControls.artwork(now, image);
        }

        @Override
        public void clear() {
            DesktopMediaControls.clear();
        }

        @Override
        public void keepAwake(CgMediaControls.Wake wake) {
            // The two libraries' levels are in the same order
            DesktopMediaControls.keepAwake(wake.ordinal());
        }

        @Override
        public CgMediaControls.Press poll() {
            DesktopMediaControls.Press press = DesktopMediaControls.poll();
            // The two libraries' button constants are the same numbers
            return press == null ? null : new CgMediaControls.Press(press.button, press.position);
        }
    }

    private static final class Icons implements CgFileIcons.Host {
        @Override
        public CgFileIcons.Picture forExtension(String extension, int size) {
            return picture(DesktopIcons.forExtension(extension, size));
        }

        @Override
        public CgFileIcons.Picture forFile(String path, int size) {
            return picture(DesktopIcons.forFile(path, size));
        }

        private static CgFileIcons.Picture picture(DesktopIcons.Picture from) {
            if (from == null) return null;
            return from.svg != null ? new CgFileIcons.Picture(from.width, from.svg)
                    : new CgFileIcons.Picture(from.width, from.height, from.rgba);
        }
    }

    private static final class Clipboard implements CgClipboard.Host {
        @Override
        public String get() {
            byte[] text = DesktopClipboard.read(CgClipboard.TEXT);
            return text == null ? "" : new String(text, StandardCharsets.UTF_8);
        }

        @Override
        public void set(String text) {
            DesktopClipboard.write(Collections.singletonMap(CgClipboard.TEXT, text.getBytes(StandardCharsets.UTF_8)));
        }

        @Override
        public List<String> formats() {
            return DesktopClipboard.formats();
        }

        @Override
        public byte[] read(String format) {
            return DesktopClipboard.read(format);
        }

        @Override
        public void write(Map<String, byte[]> forms) {
            DesktopClipboard.write(forms);
        }

        @Override
        public long sequence() {
            return DesktopClipboard.sequence();
        }
    }

    private static final class Drops implements CgDragDrop.Host {
        private final LongSupplier window, display;
        private long watched;

        private Drops(LongSupplier window, LongSupplier display) {
            this.window = window;
            this.display = display;
        }

        @Override
        public void watch(CgDragDrop.Target target) {
            if (watched != 0) DesktopDrag.unwatch(watched);
            watched = 0;
            long now = window.getAsLong();
            if (target != null && now != 0 && DesktopDrag.watch(now, display.getAsLong(), new Adapter(target))) watched = now;
        }

        @Override
        public void pump() {
            if (watched != 0) DesktopDrag.pump();
        }

        @Override
        public int start(Map<String, byte[]> forms, int allowed, Runnable during) {
            return DesktopDrag.start(forms, allowed, during);
        }
    }

    /** The two libraries' effect constants are the same numbers. */
    private static final class Adapter implements DesktopDrag.Target {
        private final CgDragDrop.Target target;

        private Adapter(CgDragDrop.Target target) {
            this.target = target;
        }

        @Override
        public int over(DesktopDrag.Incoming drag) {
            return target.over(new Incoming(drag));
        }

        @Override
        public int drop(DesktopDrag.Incoming drag) {
            return target.drop(new Incoming(drag));
        }

        @Override
        public void leave() {
            target.leave();
        }
    }

    private static final class Incoming implements CgDragDrop.Incoming {
        private final DesktopDrag.Incoming from;

        private Incoming(DesktopDrag.Incoming from) {
            this.from = from;
        }

        @Override
        public List<String> formats() {
            return from.formats();
        }

        @Override
        public byte[] read(String format) {
            return from.read(format);
        }

        @Override
        public float x() {
            return from.x();
        }

        @Override
        public float y() {
            return from.y();
        }

        @Override
        public int modifiers() {
            int keys = from.keys(), held = CgModifiers.NONE;
            if ((keys & DesktopDrag.SHIFT) != 0) held |= CgModifiers.SHIFT;
            if ((keys & DesktopDrag.CONTROL) != 0) held |= CgModifiers.CTRL;
            if ((keys & DesktopDrag.ALT) != 0) held |= CgModifiers.ALT;
            return held;
        }
    }
}
