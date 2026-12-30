package com.crystalgraphics.platform;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The operating system's own open dialog, for picking files or a folder on this computer.
 *
 * <pre>{@code
 * CgFileDialog.files().title("Add pictures").filter("Pictures", "*.png;*.jpg").show()
 *         .thenAccept(paths -> renderThread.execute(() -> add(paths)));   // empty when cancelled
 * }</pre>
 *
 * <p>One file, or a folder, starting somewhere:</p>
 *
 * <pre>{@code
 * CgFileDialog.file().in(lastFolder).show();
 * CgFileDialog.folder().title("Choose where to save").show();
 * }</pre>
 *
 * <ul>
 *   <li>The answer arrives on the dialog's own thread: hand it to yours before touching anything.</li>
 *   <li>Cancelling the future closes the dialog.</li>
 *   <li>It picks files or folders, never both, and filters mean nothing for a folder.</li>
 *   <li>macOS has no list of types to pick from: every filter's files are allowed at once.</li>
 *   <li>Where {@link #isAvailable()} is false it answers empty at once: no desktop library, or a Linux session with no
 *       XDG portal.</li>
 * </ul>
 */
public final class CgFileDialog {

    /** What a desktop library answers. */
    public interface Host {

        boolean isAvailable();

        CompletableFuture<List<String>> show(CgFileDialog dialog);

        Host NONE = new Host() {
            @Override public boolean isAvailable() { return false; }
            @Override public CompletableFuture<List<String>> show(CgFileDialog dialog) {
                return CompletableFuture.completedFuture(Collections.<String>emptyList());
            }
        };
    }

    public static final CgService<Host> HOST = CgService.of("crystalgraphics:file-dialog", Host.NONE);

    private final boolean folders;
    private final boolean many;
    private final List<String> filters = new ArrayList<>();
    private String title;
    private String start;

    private CgFileDialog(boolean folders, boolean many) {
        this.folders = folders;
        this.many = many;
    }

    public static CgFileDialog file() {
        return new CgFileDialog(false, false);
    }

    public static CgFileDialog files() {
        return new CgFileDialog(false, true);
    }

    public static CgFileDialog folder() {
        return new CgFileDialog(true, false);
    }

    public static boolean isAvailable() {
        return CgPlatform.get(HOST).isAvailable();
    }

    /** In place of the system's own title. */
    public CgFileDialog title(String title) {
        this.title = title;
        return this;
    }

    /** The folder it opens in. */
    public CgFileDialog in(String path) {
        this.start = path;
        return this;
    }

    /** A choice in the type list, the first being shown: {@code filter("Pictures", "*.png;*.jpg")}. */
    public CgFileDialog filter(String name, String patterns) {
        filters.add(name);
        filters.add(patterns);
        return this;
    }

    public CompletableFuture<List<String>> show() {
        return CgPlatform.get(HOST).show(this);
    }

    public boolean picksFolders() {
        return folders;
    }

    public boolean picksMany() {
        return many;
    }

    /** Null for the system's own. */
    public String title() {
        return title;
    }

    /** Null for wherever the system likes. */
    public String start() {
        return start;
    }

    /** Each filter's name and then its patterns. */
    public String[] filters() {
        return filters.toArray(new String[0]);
    }
}
